package com.nuvio.tv.core.backup

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class RestoreBinding(val owner: String, val profiles: Map<Int, String>)
internal data class RestoreChange(val before: BackupEntry, val after: BackupEntry)

internal sealed interface RestoreRecord {
    data class Pending(val binding: RestoreBinding, val changes: List<RestoreChange>) : RestoreRecord
    enum class Finished : RestoreRecord { CONFIRMED, ROLLED_BACK }
}

/** The storage adapter must durably replace the record or throw. An uncertain confirmation is recovered at startup. */
internal class OnlineRestoreJournal(
    private val load: suspend () -> RestoreRecord?,
    private val persist: suspend (RestoreRecord) -> Unit,
    private val verifyBinding: suspend (RestoreBinding) -> Unit,
    private val replace: suspend (desired: BackupEntry, expected: BackupEntry) -> Unit
) {
    suspend fun apply(record: RestoreRecord.Pending, current: () -> Unit) {
        check(load() !is RestoreRecord.Pending)
        verifyBinding(record.binding)
        current()
        persist(record)
        try {
            for ((before, after) in record.changes) {
                currentCoroutineContext().ensureActive()
                current()
                verifyBinding(record.binding)
                replace(after, before)
            }
            currentCoroutineContext().ensureActive()
            current()
            verifyBinding(record.binding)
        } catch (failure: Exception) {
            try {
                // Finish only the durable undo under the existing owner/slot checks.
                withContext(NonCancellable) { recover() }
            } catch (_: Exception) {
                throw OnlineBackupRollbackFailed()
            }
            throw failure
        }
        persist(RestoreRecord.Finished.CONFIRMED)
    }

    suspend fun recover(): Boolean {
        val record = load() as? RestoreRecord.Pending ?: return false
        verifyBinding(record.binding)
        for ((before, after) in record.changes.asReversed()) {
            verifyBinding(record.binding)
            replace(before, after)
        }
        verifyBinding(record.binding)
        persist(RestoreRecord.Finished.ROLLED_BACK)
        return true
    }
}

/** A pending undo stores two snapshots, with possible nested base64 for file entries.
 * Keep the original authenticated format and allow its bounded expansion.
 */
internal object RestoreJournalCapacity {
    const val MAX_SEALED_BYTES = 3L * PortableBackupEnvelope.MAX_ONLINE_BYTES
    const val LEGACY_FILE_BYTES = 32L * 1024 * 1024

    // 12-byte IV (16 base64 characters), separator, and 16-byte GCM tag.
    fun sealedBytes(plainBytes: Long): Long {
        if (plainBytes < 0 || plainBytes > MAX_SEALED_BYTES) throw OnlineBackupTooLarge()
        return 17L + 4L * ((plainBytes + 18L) / 3L)
    }

    fun requireFits(plainBytes: Long) {
        if (sealedBytes(plainBytes) > MAX_SEALED_BYTES) throw OnlineBackupTooLarge()
    }

    // Conservative pre-write guard; not a promise that the runtime will have this memory.
    fun requireWorkingMemory(plainBytes: Long, availableBytes: Long) {
        if (plainBytes >= 8L * 1024 * 1024 &&
            availableBytes < plainBytes * 6 + 16L * 1024 * 1024) throw OnlineBackupTooLarge()
    }
}

internal object RestoreRecordCodec {
    fun encode(record: RestoreRecord): String = buildJsonObject {
        put("version", 1)
        when (record) {
            is RestoreRecord.Finished -> put("state", record.name)
            is RestoreRecord.Pending -> {
                put("state", "pending")
                put("owner", record.binding.owner)
                put("profiles", buildJsonObject {
                    record.binding.profiles.forEach { (slot, id) -> put(slot.toString(), id) }
                })
                put("before", BackupFormat.encodeEntries(record.changes.map(RestoreChange::before)))
                put("after", BackupFormat.encodeEntries(record.changes.map(RestoreChange::after)))
            }
        }
    }.toString()

    fun decode(text: String): RestoreRecord {
        val root = Json.parseToJsonElement(text) as JsonObject
        val state = (root.getValue("state") as JsonPrimitive).content
        val record = if (state == "pending") {
            val owner = (root.getValue("owner") as JsonPrimitive).content
            val profiles = (root.getValue("profiles") as JsonObject).map { (slot, id) ->
                slot.toInt() to (id as JsonPrimitive).content
            }.toMap()
            require(owner.isNotBlank() && profiles.isNotEmpty() && profiles.keys.all { it > 0 } &&
                profiles.values.none(String::isBlank) && profiles.values.toSet().size == profiles.size)
            val before = BackupFormat.decodeEntries(root["before"])
            val after = BackupFormat.decodeEntries(root["after"])
            require(before.size == after.size && after.isNotEmpty())
            val changes = before.zip(after) { old, new ->
                require(old.copy(values = new.values, text = new.text) == new && new.values.keys.containsAll(old.values.keys))
                RestoreChange(old, new)
            }
            RestoreRecord.Pending(RestoreBinding(owner, profiles), changes)
        } else RestoreRecord.Finished.valueOf(state)
        require(Json.parseToJsonElement(encode(record)) == root)
        return record
    }
}
