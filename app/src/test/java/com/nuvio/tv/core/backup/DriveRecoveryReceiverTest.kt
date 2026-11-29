package com.nuvio.tv.core.backup

import com.nuvio.tv.data.local.CINEMA_SETTINGS_STORE
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriveRecoveryReceiverTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `fresh receiver discovers previews and explicitly restores portable data exactly once`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val target = newTarget()
        val receiver = lab.receiver(target)
        assertNull(receiver.discover())
        assertEquals(DriveRecoveryResult.NO_SNAPSHOT, receiver.receiveLatest(LAB_PIN))
        val revision = lab.publisher.publish(null, LAB_PIN)
        assertEquals(revision, receiver.discover())
        assertEquals(DriveRecoveryPreview(100, "publisher-fixture", listOf("Synthetic A", "Synthetic B")), receiver.preview(revision, LAB_PIN))
        recoveryFails<DriveRecoveryConflict> { receiver.receiveLatest(LAB_PIN) }
        assertEquals(0, target.writes)
        assertEquals(DriveRecoveryResult.APPLIED, receiver.restoreInitial(revision, LAB_PIN))
        val installed = target.image
        assertEquals(setOf("profile-a", "profile-b"), installed.keys)
        assertEquals(mapOf("quality" to BackupValue.Text("MAXIMUM")), installed.getValue("profile-a").stores.getValue(CINEMA_SETTINGS_STORE))
        assertTrue("watch_progress_map" in installed.getValue("profile-a").stores.getValue(BackupHistory.PROGRESS_RECENT))
        assertTrue("watched_items" in installed.getValue("profile-a").stores.getValue(BackupHistory.WATCHED))
        assertEquals(emptyMap<String, BackupValue>(), installed.getValue("profile-b").stores.getValue(CINEMA_SETTINGS_STORE))
        assertEquals("receiver-hardware-fixture", target.hardware)
        val writes = target.writes
        assertEquals(DriveRecoveryResult.ALREADY_APPLIED, receiver.restoreInitial(revision, LAB_PIN))
        assertEquals(DriveRecoveryResult.ALREADY_APPLIED, receiver.receiveLatest(LAB_PIN))
        assertEquals(writes, target.writes)
        assertEquals(1, lab.drive.writes)
    }

    @Test
    fun `receiver credential cannot stage confirm or publish on the manual or retry path`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val receipt = lab.receiverConsent
        val revision = "0".repeat(64)
        recoveryFails<IllegalArgumentException> { lab.drive.create(receipt, null, revision, "fixture") }
        recoveryFails<IllegalArgumentException> { lab.drive.confirm(receipt, null, revision) }
        repeat(2) {
            recoveryFails<IllegalArgumentException> { lab.publisher(lab.access(receipt)).publish(null, LAB_PIN) }
        }
        assertEquals(0, lab.drive.writes)
        assertEquals(0, lab.captures)
    }

    @Test
    fun `wrong PIN digest schema scope and incomplete manifests leave the destination untouched`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val target = newTarget()
        val originalId = lab.publisher.publish(null, LAB_PIN)
        val envelope = lab.drive.read(lab.receiverConsent, originalId)
        val payload = PortableBackupEnvelope.openRecovery(envelope, LAB_PIN)
        recoveryFails<WrongBackupPinException> { lab.receiver(target).restoreInitial(originalId, "531602947285") }
        val corrupt = JSONObject(envelope).also {
            val data = it.getString("data")
            it.put("data", (if (data.first() == 'A') 'B' else 'A') + data.drop(1))
        }.toString()
        val digestMismatch = lab.receiver(target, fixedRevision(originalId, corrupt))
        recoveryFails<IllegalArgumentException> { digestMismatch.restoreInitial(originalId, LAB_PIN) }
        val corruptId = recoveryDigest(corrupt)
        recoveryFails<WrongBackupPinException> { lab.receiver(target, fixedRevision(corruptId, corrupt)).restoreInitial(corruptId, LAB_PIN) }

        val pendingStore = """{"kind":"profile_store","store":"watch_state_pending_mutations","profile":2}"""
        assertTrue(payload.contains(pendingStore))
        val malformed = listOf(
            payload.replace("\"version\":1", "\"version\":2"),
            payload.replace(lab.receiverConsent.namespace, "0".repeat(64)),
            payload.replace("publisher-fixture", "foreign-publisher"),
            payload.replace("\"profile-a\"", "\"outside-scope\""),
            payload.replace(",$pendingStore", ""),
            payload.replace("\"MAXIMUM\"", "\"INVALID\""),
            payload.replace("\"quality\"", "\"allow_remux\""),
            payload.replace("position\\\":1200", "headers\\\":{\\\"Authorization\\\":\\\"fixture\\\"},\\\"position\\\":1200"),
            payload.replace("1200", "-10")
        )
        for (invalid in malformed) {
            assertFalse(payload == invalid)
            val file = PortableBackupEnvelope.sealRecovery(invalid, LAB_PIN)
            val id = recoveryDigest(file)
            recoveryFails<IllegalArgumentException> { lab.receiver(target, fixedRevision(id, file)).restoreInitial(id, LAB_PIN) }
        }
        assertEquals(emptyMap<String, DriveRecoveryProfile>(), target.image)
        assertEquals(0, target.writes)
        assertNull(target.pending())
        assertNull(target.applied())
    }

    @Test
    fun `head change during apply rolls back without publishing a local checkpoint`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val target = newTarget()
        val revision = lab.publisher.publish(null, LAB_PIN)
        var heads = 0
        val movingHead = object : DriveRecoveryReader by lab.drive {
            override suspend fun head(consent: DriveRecoveryConsent): String =
                if (heads++ == 0) revision else recoveryDigest("another head")
        }
        recoveryFails<DriveRecoveryConflict> { lab.receiver(target, movingHead).restoreInitial(revision, LAB_PIN) }
        assertTrue(target.writes > 0)
        assertTrue(target.image.isEmpty())
        assertNull(target.pending())
        assertNull(target.applied())
    }

    @Test
    fun `successor applies only changed portable stores and respects local edits and skipped heads`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val target = newTarget()
        val receiver = lab.receiver(target)
        val first = lab.publisher.publish(null, LAB_PIN)
        receiver.restoreInitial(first, LAB_PIN)
        val before = target.writes
        lab.replaceStore(BackupHistory.LIBRARY, emptyMap())
        val second = lab.publisher.publish(first, LAB_PIN)
        assertEquals(DriveRecoveryResult.APPLIED, receiver.receiveLatest(LAB_PIN))
        assertEquals(before + 1, target.writes)
        assertEquals(emptyMap<String, BackupValue>(), target.image.getValue("profile-a").stores.getValue(BackupHistory.LIBRARY))

        target.writeLocalName("profile-a", "Edited at receiver")
        lab.replaceStore(CINEMA_SETTINGS_STORE, mapOf("quality" to BackupValue.Text("BALANCED")))
        val third = lab.publisher.publish(second, LAB_PIN)
        recoveryFails<DriveRecoveryConflict> { receiver.receiveLatest(LAB_PIN) }
        assertEquals("Edited at receiver", target.image.getValue("profile-a").name)
        target.writeLocalName("profile-a", "Synthetic A")
        lab.replaceStore(CINEMA_SETTINGS_STORE, mapOf("quality" to BackupValue.Text("ECONOMY")))
        lab.publisher.publish(third, LAB_PIN)
        recoveryFails<DriveRecoveryConflict> { receiver.receiveLatest(LAB_PIN) }
        recoveryFails<DriveRecoveryConflict> { receiver.restoreInitial(third, LAB_PIN) }
        assertEquals(second, target.applied()?.revision)
        assertEquals(before + 1, target.writes)
    }

    @Test
    fun `first restore protects existing portable profiles and preserves data outside the scope`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val target = newTarget()
        val first = lab.publisher.publish(null, LAB_PIN)
        target.writeLocalName("profile-a", "Existing local name")
        target.writeLocalName("foreign", "Other local profile")
        recoveryFails<DriveRecoveryConflict> { lab.receiver(target).restoreInitial(first, LAB_PIN) }
        assertEquals(0, target.writes)
        target.writeLocalName("profile-a", null)
        lab.receiver(target).restoreInitial(first, LAB_PIN)
        assertEquals("Other local profile", target.image.getValue("foreign").name)
        assertEquals("receiver-hardware-fixture", target.hardware)
    }

    @Test
    fun `ordinary write failure rolls back and the confirmed revision can be retried`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val target = newTarget()
        val receiver = lab.receiver(target)
        val revision = lab.publisher.publish(null, LAB_PIN)
        target.failAt = setOf(3)
        recoveryFails<IOException> { receiver.restoreInitial(revision, LAB_PIN) }
        assertEquals(emptyMap<String, DriveRecoveryProfile>(), target.image)
        assertNull(target.applied())
        assertNull(target.pending())
        assertEquals(DriveRecoveryResult.APPLIED, receiver.restoreInitial(revision, LAB_PIN))
    }

    @Test
    fun `interrupted update rolls back from disk after restart even if the first recovery fails`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val target = newTarget()
        val first = lab.publisher.publish(null, LAB_PIN)
        lab.receiver(target).restoreInitial(first, LAB_PIN)
        val old = target.image
        lab.replaceStore(BackupHistory.PENDING, emptyMap())
        val second = lab.publisher.publish(first, LAB_PIN)
        target.crashAt = target.writes + 1
        recoveryFails<SyntheticCrash> { lab.receiver(target).receiveLatest(LAB_PIN) }
        assertTrue(target.image != old)
        assertEquals(first, target.applied()?.revision)
        assertTrue(target.pending() != null)

        val firstRestart = RecoveryDisk(target.path)
        firstRestart.failAt = setOf(1)
        recoveryFails<DriveRecoveryConflict> { lab.receiver(firstRestart).receiveLatest(LAB_PIN) }
        recoveryFails<IOException> { lab.receiver(firstRestart).recoverInterrupted() }
        assertTrue(firstRestart.pending() != null)
        val restarted = RecoveryDisk(target.path)
        val offline = DriveRecoveryReceiver(lab.access(null), fixedRevision("", ""), restarted)
        assertTrue(offline.recoverInterrupted())
        assertFalse(offline.recoverInterrupted())
        assertEquals(old, restarted.image)
        assertEquals(first, restarted.applied()?.revision)
        assertEquals("receiver-hardware-fixture", restarted.hardware)
        assertEquals(DriveRecoveryResult.APPLIED, lab.receiver(restarted).receiveLatest(LAB_PIN))
        assertEquals(second, restarted.applied()?.revision)
        assertNull(restarted.pending())
    }

    private fun newTarget() = RecoveryDisk(folder.root.toPath().resolve("state.json"))

    private fun DriveRecoveryLab.receiver(target: RecoveryDisk, reader: DriveRecoveryReader = drive) =
        DriveRecoveryReceiver(access(receiverConsent), reader, target)

    private fun DriveRecoveryLab.replaceStore(store: String, values: Map<String, BackupValue>) {
        val profile = image.getValue("profile-a")
        image = image + ("profile-a" to profile.copy(stores = profile.stores + (store to values)))
    }

    private fun fixedRevision(id: String, envelope: String) = object : DriveRecoveryReader {
        override suspend fun head(consent: DriveRecoveryConsent) = id
        override suspend fun read(consent: DriveRecoveryConsent, revision: String) = envelope
    }
}

private class SyntheticCrash : Error("synthetic interruption after disk write")

/** File-backed fixture with independent instances after simulated process death. Only synthetic data reaches disk. */
private class RecoveryDisk(val path: Path) : DriveRecoveryTarget, DriveRecoveryTransaction {
    private val mutex = Mutex()
    var writes = 0
        private set
    var failAt = emptySet<Int>()
    var crashAt: Int? = null

    init {
        if (!Files.exists(path)) persist(buildJsonObject {
            put("hardware", "receiver-hardware-fixture")
            put("image", DriveRecoverySnapshots.encodeImage(emptyMap()))
        })
    }

    val image get() = DriveRecoverySnapshots.decodeImage(state().getValue("image").jsonObject)
    val hardware get() = state().text("hardware")

    override suspend fun <T> exclusive(action: suspend DriveRecoveryTransaction.() -> T): T = mutex.withLock { action(this) }
    override suspend fun read(scope: DriveRecoveryLocalScope) = image.filterKeys { it in scope.profiles }

    override suspend fun applied(): DriveRecoveryApplied? = state()["applied"]?.jsonObject?.let {
        DriveRecoveryApplied(it.text("namespace"), it.text("revision"), it.text("fingerprint"))
    }

    override suspend fun pending(): DriveRecoveryUndo? = state()["undo"]?.jsonObject?.let {
        val scope = DriveRecoveryLocalScope(it.text("namespace"), (it.getValue("profiles") as JsonArray)
            .map { profile -> profile.jsonPrimitive.content }.toSet())
        DriveRecoveryUndo(scope, DriveRecoverySnapshots.decodeImage(it.getValue("before").jsonObject))
    }

    override suspend fun prepare(undo: DriveRecoveryUndo) {
        check(pending() == null)
        put("undo", buildJsonObject {
            put("namespace", undo.scope.namespace)
            put("profiles", JsonArray(undo.scope.profiles.sorted().map(::JsonPrimitive)))
            put("before", DriveRecoverySnapshots.encodeImage(undo.before))
        })
    }

    override suspend fun writeProfile(scope: DriveRecoveryLocalScope, profile: String, name: String?) {
        checkWrite(scope, profile)
        writeLocalName(profile, name)
        injectFailure()
    }

    override suspend fun writeStore(scope: DriveRecoveryLocalScope, profile: String, store: String, values: Map<String, BackupValue>?) {
        checkWrite(scope, profile)
        val current = image
        val old = current.getValue(profile)
        val stores = if (values == null) old.stores - store else old.stores + (store to values)
        put("image", DriveRecoverySnapshots.encodeImage(current + (profile to old.copy(stores = stores))))
        injectFailure()
    }

    override suspend fun commit(applied: DriveRecoveryApplied) {
        check(pending()?.scope?.namespace == applied.namespace)
        val checkpoint = buildJsonObject {
            put("namespace", applied.namespace)
            put("revision", applied.revision)
            put("fingerprint", applied.fingerprint)
        }
        persist(JsonObject(state() - "undo" + ("applied" to checkpoint)))
    }

    override suspend fun clearPending() = persist(JsonObject(state() - "undo"))

    fun writeLocalName(profile: String, name: String?) {
        val current = image
        val updated = if (name == null) current - profile else current +
            (profile to DriveRecoveryProfile(name, current[profile]?.stores.orEmpty()))
        put("image", DriveRecoverySnapshots.encodeImage(updated))
    }

    private suspend fun checkWrite(scope: DriveRecoveryLocalScope, profile: String) {
        check(pending()?.scope == scope && profile in scope.profiles)
    }

    private fun injectFailure() {
        writes++
        if (writes == crashAt) throw SyntheticCrash()
        if (writes in failAt) throw IOException("synthetic disk failure")
    }

    private fun state() = Json.parseToJsonElement(path.toFile().readText(Charsets.UTF_8)).jsonObject
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun put(key: String, value: JsonObject) = persist(JsonObject(state() + (key to value)))

    private fun persist(value: JsonObject) {
        val temporary = path.resolveSibling("state.part")
        temporary.toFile().outputStream().use { stream ->
            stream.write(value.toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        Files.move(temporary, path, ATOMIC_MOVE, REPLACE_EXISTING)
    }
}
