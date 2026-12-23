package com.nuvio.tv.core.backup

import com.nuvio.tv.data.local.CINEMA_SETTINGS_STORE
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DriveRecoveryPublisherTest {
    @Test
    fun `two devices discover the same immutable snapshot without restored slots`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        assertNull(lab.drive.head(lab.receiverConsent))
        val first = lab.publisher.publish(null, LAB_PIN)
        val envelope = lab.drive.read(lab.receiverConsent, first)
        assertFalse(envelope.contains("Synthetic"))
        assertFalse(envelope.contains(LAB_PIN))
        assertNull(PortableBackupEnvelope.inspect(envelope))
        assertEquals(first, lab.drive.head(lab.receiverConsent))
        val snapshot = DriveRecoverySnapshots.open(envelope, first, lab.receiverConsent, LAB_PIN)
        assertEquals(lab.receiverConsent.profiles, snapshot.image.keys)
        val stores = snapshot.image.getValue("profile-a").stores
        assertEquals(setOf("quality"), stores.getValue(CINEMA_SETTINGS_STORE).keys)
        assertEquals(setOf("tt0000001"), (stores.getValue(BackupHistory.PENDING).getValue("progress_deletes") as BackupValue.Texts).value)
        assertFalse(stores.getValue(BackupHistory.LIBRARY).toString().contains("fixture.invalid"))
        assertEquals(first, lab.publisher.publish(first, LAB_PIN))
        lab.image = lab.image + ("profile-a" to lab.image.getValue("profile-a").copy(name = "Synthetic changed"))
        val second = lab.publisher.publish(first, LAB_PIN)
        assertEquals(first, DriveRecoverySnapshots.open(lab.drive.read(lab.receiverConsent, second), second, lab.receiverConsent, LAB_PIN).parent)
        assertEquals(envelope, lab.drive.read(lab.receiverConsent, first))
        assertEquals(2, lab.drive.writes)
    }

    @Test
    fun `owner Google device role and valid recovery consent are required before capture`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val consent = lab.publisherConsent
        for (changed in listOf(null,
            consent.copy(expiresAtMs = 100), consent.copy(purpose = "oauth-refresh"),
            consent.copy(role = DriveRecoveryRole.RECEIVER), consent.copy(publisherDevice = "other"),
            consent.copy(identity = consent.identity.copy(actor = "delegated")))) {
            val access = lab.access(changed, changed?.identity)
            recoveryFails<IllegalArgumentException> { lab.publisher(access).publish(null, LAB_PIN) }
        }
        for (changed in listOf(consent.identity.copy(googleAccount = "other"), consent.identity.copy(device = "other"),
            consent.identity.copy(oauthClient = "other"), consent.identity.copy(oauthScope = "broader"))) {
            recoveryFails<IllegalArgumentException> { lab.publisher(lab.access(consent, changed)).publish(null, LAB_PIN) }
        }
        val receiverOnPublisher = consent.copy(role = DriveRecoveryRole.RECEIVER)
        recoveryFails<IllegalArgumentException> { lab.access(receiverOnPublisher).authorize(DriveRecoveryRole.RECEIVER) }
        assertEquals(0, lab.captures)
        assertEquals(0, lab.drive.writes)
    }

    @Test
    fun `partial extra and unread stores do not replace the last valid revision`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val first = lab.publisher.publish(null, LAB_PIN)
        val original = lab.image
        val profile = original.getValue("profile-a")
        lab.image = original + ("profile-a" to profile.copy(stores = profile.stores - BackupHistory.PENDING))
        recoveryFails<IllegalArgumentException> { lab.publisher.publish(first, LAB_PIN) }
        lab.image = original + ("foreign-profile" to profile)
        recoveryFails<IllegalArgumentException> { lab.publisher.publish(first, LAB_PIN) }
        lab.image = original.mapValues { (_, profileData) -> profileData.copy(stores = profileData.stores.mapValues { emptyMap() }) }
        recoveryFails<IllegalArgumentException> { lab.publisher.publish(first, LAB_PIN) }
        lab.sourceFails = true
        recoveryFails<IOException> { lab.publisher.publish(first, LAB_PIN) }
        assertEquals(first, lab.drive.head(lab.receiverConsent))
        assertEquals(1, lab.drive.writes)
    }

    @Test
    fun `competing publication and unverified transport response fail`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val first = lab.publisher.publish(null, LAB_PIN)
        recoveryFails<IllegalStateException> { lab.publisher.publish(null, LAB_PIN) }
        lab.image = lab.image + ("profile-a" to lab.image.getValue("profile-a").copy(name = "Synthetic changed"))
        lab.drive.failCreate = true
        recoveryFails<IOException> { lab.publisher.publish(first, LAB_PIN) }
        assertEquals(first, lab.drive.head(lab.receiverConsent))
        lab.drive.failCreate = false
        lab.drive.failReadback = true
        recoveryFails<IOException> { lab.publisher.publish(first, LAB_PIN) }
        assertEquals(first, lab.drive.head(lab.receiverConsent))
        assertEquals(2, lab.drive.writes)
    }

    @Test
    fun `only one competing candidate can become the confirmed head`() = runBlocking<Unit> {
        val lab = DriveRecoveryLab()
        val consent = lab.publisherConsent
        val image = DriveRecoverySnapshots.capture({ _, _ -> lab.image }, consent)
        val snapshot = DriveRecoverySnapshot(consent.namespace, consent.publisherDevice, null, 100, image)
        val first = DriveRecoverySnapshots.seal(snapshot, consent, LAB_PIN)
        val second = DriveRecoverySnapshots.seal(snapshot.copy(createdAtMs = 101), consent, LAB_PIN)
        val firstId = recoveryDigest(first)
        val secondId = recoveryDigest(second)
        lab.drive.create(consent, null, firstId, first)
        lab.drive.create(consent, null, secondId, second)
        assertNull(lab.drive.head(lab.receiverConsent))
        lab.drive.confirm(consent, null, firstId)
        recoveryFails<IllegalStateException> { lab.drive.confirm(consent, null, secondId) }
        recoveryFails<IllegalArgumentException> { lab.drive.read(lab.receiverConsent, secondId) }
        assertEquals(firstId, lab.drive.head(lab.receiverConsent))
    }
}

internal const val LAB_PIN = "531602947284"

internal class DriveRecoveryLab {
    val publisherConsent = consent(DriveRecoveryRole.PUBLISHER, "publisher-fixture")
    val receiverConsent = consent(DriveRecoveryRole.RECEIVER, "receiver-fixture")
    val drive = RecoveryDriveFake(setOf(publisherConsent, receiverConsent))
    private val emptyStores = (BackupHistory.stores + CINEMA_SETTINGS_STORE).associateWith { emptyMap<String, BackupValue>() }
    var image: DriveRecoveryImage = linkedMapOf(
        "profile-b" to DriveRecoveryProfile("Synthetic B", emptyStores),
        "profile-a" to DriveRecoveryProfile("Synthetic A", emptyStores + mapOf(
            BackupHistory.LIBRARY to mapOf("library_items" to BackupValue.Texts(setOf(
                """{"id":"tt0000001","type":"movie","addonBaseUrl":"https://fixture.invalid/path"}"""
            ))),
            BackupHistory.PROGRESS_RECENT to mapOf("watch_progress_map" to BackupValue.Text(
                """{"tt0000002":{"contentId":"tt0000002","contentType":"movie","position":1200,"duration":2400,"lastWatched":75}}"""
            )),
            BackupHistory.WATCHED to mapOf("watched_items" to BackupValue.Texts(setOf(
                """{"contentId":"tt0000003","contentType":"movie","watchedAt":75}"""
            ))),
            BackupHistory.PENDING to mapOf("progress_deletes" to BackupValue.Texts(setOf("tt0000001"))),
            CINEMA_SETTINGS_STORE to mapOf("quality" to BackupValue.Text("MAXIMUM"), "allow_remux" to BackupValue.Flag(true))
        ))
    )
    var captures = 0
    var sourceFails = false

    fun access(consent: DriveRecoveryConsent?, identity: DriveRecoveryIdentity? = consent?.identity) =
        DriveRecoveryAccess("A".repeat(43), { identity }, { consent }, { 100 })

    val publisher get() = publisher(access(publisherConsent))

    fun publisher(access: DriveRecoveryAccess) = DriveRecoveryPublisher(access, drive, { profiles, stores ->
        captures++
        assertEquals(publisherConsent.profiles, profiles)
        assertEquals(emptyStores.keys, stores)
        if (sourceFails) throw IOException("synthetic source failure")
        image
    }, { 100 })

    private fun consent(role: DriveRecoveryRole, device: String) = DriveRecoveryConsent(
        DRIVE_RECOVERY_PURPOSE, DriveRecoveryIdentity("owner-fixture", "owner-fixture", "google-permission-id-fixture",
            "oauth-fixture", DRIVE_RECOVERY_OAUTH_SCOPE, device), setOf("profile-a", "profile-b"), role, "publisher-fixture", 101
    )
}

internal class RecoveryDriveFake(private val authorized: Set<DriveRecoveryConsent>) : DriveRecoveryWriter {
    private val namespaces = mutableMapOf<String, LinkedHashMap<String, String>>()
    private val heads = mutableMapOf<String, String>()
    private val confirmed = mutableSetOf<String>()
    var writes = 0
        private set
    var failCreate = false
    var failReadback = false
    private var unreadable: String? = null

    override suspend fun head(consent: DriveRecoveryConsent): String? = synchronized(this) {
        require(consent in authorized)
        heads[consent.namespace]
    }

    override suspend fun read(consent: DriveRecoveryConsent, revision: String): String = synchronized(this) {
        require(consent in authorized)
        require(consent.role == DriveRecoveryRole.PUBLISHER || revision in confirmed)
        if (revision == unreadable) throw IOException("synthetic readback failure")
        checkNotNull(namespaces[consent.namespace]?.get(revision))
    }

    override suspend fun create(consent: DriveRecoveryConsent, expectedHead: String?, revision: String, envelope: String) {
        synchronized(this) {
            require(consent in authorized && consent.role == DriveRecoveryRole.PUBLISHER)
            val revisions = namespaces.getOrPut(consent.namespace, ::linkedMapOf)
            check(heads[consent.namespace] == expectedHead && revision !in revisions)
            if (failCreate) throw IOException("synthetic network failure")
            revisions[revision] = envelope
            if (failReadback) unreadable = revision
            writes++
        }
    }

    override suspend fun confirm(consent: DriveRecoveryConsent, expectedHead: String?, revision: String) {
        synchronized(this) {
            require(consent in authorized && consent.role == DriveRecoveryRole.PUBLISHER)
            check(heads[consent.namespace] == expectedHead && namespaces[consent.namespace]?.containsKey(revision) == true)
            check(revision !in confirmed)
            confirmed += revision
            heads[consent.namespace] = revision
        }
    }
}

internal inline fun <reified T : Throwable> recoveryFails(block: () -> Unit) {
    try {
        block()
    } catch (failure: Throwable) {
        if (failure is T) return
        throw failure
    }
    throw AssertionError("Expected ${T::class.java.simpleName}")
}
