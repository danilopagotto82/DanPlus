package com.nuvio.tv.core.backup

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OnlineRestoreJournalTest {
    private val binding = RestoreBinding("fixture-owner", mapOf(1 to "stable-a", 2 to "stable-b"))
    private val changes = listOf(
        change(BackupStoreKind.PREFS, "app_locale", null, "locale_tag", BackupValue.Text("pt-BR"), BackupValue.Text("en")),
        change(BackupStoreKind.PROFILE_STORE, "layout_settings", 2, "home_catalog_order_keys", null, BackupValue.Text("[]")),
        RestoreChange(
            BackupEntry(BackupStoreKind.PROTECTED, "danplus_seekr_key", 0, text = "original-ciphertext"),
            BackupEntry(BackupStoreKind.PROTECTED, "danplus_seekr_key", 0, text = "new-ciphertext")
        ),
        RestoreChange(
            BackupEntry(BackupStoreKind.FILE, "scout_taste", 2, text = "b2xkAA=="),
            BackupEntry(BackupStoreKind.FILE, "scout_taste", 2, text = "W10=")
        )
    )
    private val pending = RestoreRecord.Pending(binding, changes)

    @Test fun processLossAfterPreferencesAndAfterDataStoreRecoversFromDisk() = withFixture { storage ->
        for (cut in 1..changes.size) {
            storage.reset()
            assertThrows(InterruptedProcess::class.java) {
                runBlocking { storage.engine(interruptAfter = cut).apply(pending) {} }
            }
            val restarted = Storage(storage.dir)
            assertEquals(pending, restarted.read())
            runBlocking { restarted.engine().recover(); restarted.engine().recover() }
            assertEquals(changes.map(RestoreChange::before), restarted.values())
            assertEquals(RestoreRecord.Finished.ROLLED_BACK, restarted.read())
        }
    }

    @Test fun failedUndoAndWrongOwnerOrSlotKeepTheJournalForRecovery() = withFixture { storage ->
        storage.reset()
        assertThrows(OnlineBackupRollbackFailed::class.java) {
            runBlocking {
                storage.engine(failUndo = true).apply(pending) {
                    if (storage.values().first() == changes.first().after) throw IOException()
                }
            }
        }
        assertEquals(pending, storage.read())
        val partial = storage.values()
        for (changed in listOf(binding.copy(owner = "other"), binding.copy(profiles = mapOf(1 to "stable-b", 2 to "stable-a")))) {
            assertThrows(IllegalStateException::class.java) {
                runBlocking { storage.engine(active = changed).recover() }
            }
            assertEquals(partial, storage.values())
            assertEquals(pending, storage.read())
        }
        runBlocking { storage.engine().recover() }
        assertEquals(changes.map(RestoreChange::before), storage.values())
    }

    @Test fun finalizationKeepsConfirmedAndRollsBackUnconfirmedWrites() = withFixture { storage ->
        storage.reset()
        assertThrows(InterruptedProcess::class.java) {
            runBlocking { storage.engine(interruptAfter = changes.size).apply(pending) {} }
        }
        assertEquals(changes.map(RestoreChange::after), storage.values())
        runBlocking { storage.engine().recover(); storage.engine().apply(pending) {} }
        val restarted = Storage(storage.dir)
        runBlocking { restarted.engine().recover() }
        assertEquals(RestoreRecord.Finished.CONFIRMED, restarted.read())
        assertEquals(changes.map(RestoreChange::after), restarted.values())
    }

    @Test fun accountSwitchDuringRestoreRollsBackWhileTheDiskStillBelongsToOriginalAccount() = withFixture { storage ->
        storage.reset()
        assertThrows(IOException::class.java) {
            runBlocking {
                storage.engine().apply(pending) {
                    if (storage.values().first() == changes.first().after) throw IOException()
                }
            }
        }
        assertEquals(RestoreRecord.Finished.ROLLED_BACK, storage.read())
        assertEquals(changes.map(RestoreChange::before), storage.values())
    }

    @Test fun journalAllowsTwoNearLimitFileSnapshotsWithoutRemovingTheBound() {
        val length = (PortableBackupEnvelope.MAX_ONLINE_BYTES - 8192)
        val old = BackupEntry(BackupStoreKind.FILE, "scout_taste", 2, text = "A".repeat(length))
        val new = old.copy(text = "B".repeat(length))
        val record = RestoreRecord.Pending(binding, listOf(RestoreChange(old, new)))
        val encoded = RestoreRecordCodec.encode(record)
        val bytes = encoded.toByteArray(Charsets.UTF_8).size.toLong()
        org.junit.Assert.assertTrue(RestoreJournalCapacity.sealedBytes(bytes) > 32L * 1024 * 1024)
        RestoreJournalCapacity.requireFits(bytes)
        org.junit.Assert.assertTrue(RestoreRecordCodec.decode(encoded) == record)
        assertThrows(OnlineBackupTooLarge::class.java) {
            RestoreJournalCapacity.requireFits(RestoreJournalCapacity.MAX_SEALED_BYTES)
        }
        assertThrows(OnlineBackupTooLarge::class.java) {
            RestoreJournalCapacity.requireWorkingMemory(bytes, 64L * 1024 * 1024)
        }
        RestoreJournalCapacity.requireWorkingMemory(bytes, 256L * 1024 * 1024)
    }

    @Test fun bindingChangeBetweenWritesStopsBeforeNextMutationAndRetainsUndo() = runBlocking {
        var record: RestoreRecord? = null
        var active = binding
        val writes = mutableListOf<BackupEntry>()
        val journal = OnlineRestoreJournal({ record }, { record = it }, { check(it == active) },
            { desired, _ ->
                writes += desired
                if (writes.size == 1) active = binding.copy(owner = "other")
            })
        assertThrows(OnlineBackupRollbackFailed::class.java) {
            runBlocking { journal.apply(pending) {} }
        }
        assertEquals(listOf(changes.first().after), writes)
        assertEquals(pending, record)
        active = binding
        journal.recover()
        assertEquals(changes.asReversed().map { it.before }, writes.drop(1))
        assertEquals(RestoreRecord.Finished.ROLLED_BACK, record)
    }

    @Test fun bindingChangeDuringUndoStopsRemainingWritesAndCannotConfirmRollback() = runBlocking {
        var record: RestoreRecord? = pending
        var active = binding
        val writes = mutableListOf<BackupEntry>()
        val journal = OnlineRestoreJournal({ record }, { record = it }, { check(it == active) },
            { desired, _ ->
                writes += desired
                if (writes.size == 1) active = binding.copy(profiles = mapOf(1 to "replacement", 2 to "stable-b"))
            })
        assertThrows(IllegalStateException::class.java) {
            runBlocking { journal.recover() }
        }
        assertEquals(listOf(changes.last().before), writes)
        assertEquals(pending, record)
        active = binding
        journal.recover()
        assertEquals(changes.asReversed().map { it.before }, writes.drop(1))
        assertEquals(RestoreRecord.Finished.ROLLED_BACK, record)
    }

    @Test fun cancellationAfterWriteStillCompletesDurableUndo() = runBlocking {
        var record: RestoreRecord? = null
        val live = changes.map { it.before }.toMutableList()
        var cancelled = false
        val journal = OnlineRestoreJournal({ record }, { record = it }, { check(it == binding) },
            { desired, expected ->
                val index = changes.indexOfFirst { it.before.store == desired.store }
                check(live[index] == desired || live[index] == expected)
                live[index] = desired
                if (!cancelled && desired == changes.first().after) {
                    cancelled = true
                    currentCoroutineContext().cancel()
                }
                yield()
            })
        val job = launch(start = CoroutineStart.UNDISPATCHED) { journal.apply(pending) {} }
        job.join()
        assertEquals(true, cancelled)
        assertEquals(true, job.isCancelled)
        assertEquals(changes.map { it.before }, live)
        assertEquals(RestoreRecord.Finished.ROLLED_BACK, record)
    }

    private fun withFixture(test: (Storage) -> Unit) {
        val dir = Files.createTempDirectory("online-restore-")
        try {
            test(Storage(dir))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private inner class Storage(val dir: Path) {
        private val journal = dir.resolve("journal")

        fun reset() {
            Files.deleteIfExists(journal)
            for ((index, change) in changes.withIndex()) writeValue(index, change.before)
        }

        fun read() = if (Files.exists(journal)) RestoreRecordCodec.decode(journal.toFile().readText(Charsets.UTF_8)) else null

        fun values() = changes.indices.map { index ->
            BackupFormat.decodeEntries(kotlinx.serialization.json.Json.parseToJsonElement(
                dir.resolve("value-$index").toFile().readText(Charsets.UTF_8)
            )).single()
        }

        fun engine(interruptAfter: Int? = null, failUndo: Boolean = false, active: RestoreBinding = binding): OnlineRestoreJournal {
            var count = 0
            return OnlineRestoreJournal(::read, { atomicWrite(journal, RestoreRecordCodec.encode(it)) },
                { check(it == active) },
                { desired, expected ->
                    val index = changes.indexOfFirst { it.before.store == desired.store }
                    val live = values()[index]
                    check(live == desired || live == expected)
                    if (live != desired) {
                        if (failUndo && desired == changes[index].before) throw IOException()
                        writeValue(index, desired)
                        if (++count == interruptAfter) throw InterruptedProcess()
                    }
                })
        }

        private fun writeValue(index: Int, value: BackupEntry) =
            atomicWrite(dir.resolve("value-$index"), BackupFormat.encodeEntries(listOf(value)).toString())

        private fun atomicWrite(file: Path, text: String) {
            val temp = Files.createTempFile(dir, "record", ".part")
            temp.toFile().writeText(text, Charsets.UTF_8)
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private class InterruptedProcess : Error()

    private fun change(kind: BackupStoreKind, store: String, slot: Int?, key: String, old: BackupValue?, new: BackupValue) =
        RestoreChange(BackupEntry(kind, store, slot, old?.let { mapOf(key to it) }.orEmpty()),
            BackupEntry(kind, store, slot, mapOf(key to new)))
}
