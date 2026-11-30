package com.nuvio.tv.updater

import android.content.Context
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import com.nuvio.tv.updater.model.AppUpdate
import io.mockk.*
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateReservationRecoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = mockk<Context>()
    private val pm = mockk<PackageManager>()
    private val installer = mockk<PackageInstaller>()
    private val prefs = mockk<UpdatePreferences>()
    private val tracked = MutableStateFlow<DownloadedUpdate?>(null)
    private val update = AppUpdate("3.0.1", "3.0.1", "", null, "pending.apk",
        "https://example.invalid/pending.apk", 3L, 99999L)
    private lateinit var root: File
    private lateinit var store: UpdateDownloadStore
    private var sessions: List<PackageInstaller.SessionInfo> = emptyList()

    @Before fun setup() {
        root = temp.newFolder("files")
        every { context.filesDir } returns root
        every { context.packageManager } returns pm
        every { pm.packageInstaller } returns installer
        every { installer.mySessions } answers { sessions }
        every { prefs.downloadedUpdate } returns tracked
        coEvery { prefs.setDownloadedUpdate(any(), any(), any()) } coAnswers {
            val tag = firstArg<String?>()
            val path = secondArg<String?>()
            tracked.value = if (tag == null || path == null) null else DownloadedUpdate(tag, path, thirdArg<Long?>())
        }
        mockkObject(ApkInstaller)
        every { ApkInstaller.validateUpdate(any(), any(), any(), any()) } just Runs
        ManualInstallFeedback.set(ManualInstallPhase.IDLE)
        store = UpdateDownloadStore(context, prefs, mockk<ApkDownloader>())
    }

    @After fun cleanup() {
        ManualInstallFeedback.set(ManualInstallPhase.IDLE)
        unmockkObject(ApkInstaller)
    }

    private fun saved(name: String = "pending.apk"): File {
        val dir = File(root, "updates").apply { mkdirs() }
        val file = File(dir, name).apply { writeBytes(byteArrayOf(1, 2, 3)) }
        // Deliberately persist a different spelling of the same canonical path.
        tracked.value = DownloadedUpdate(update.tag, File(dir, "./$name").absolutePath, update.versionCode)
        return file
    }

    @Test fun canonicalAliasAndStaleUiPathDoNotBlockSameRelease() = runBlocking {
        val original = saved()
        assertEquals(original.canonicalFile, store.downloadedFileFor(update))
        var submitted: File? = null
        store.submitTrackedInstall(update.tag, update.versionCode, 3L, null, false) { submitted = it }
        assertEquals("install-pending.apk", submitted?.name)
        assertTrue(submitted!!.isFile)
        assertFalse(original.exists())
        assertEquals(submitted!!.absolutePath, tracked.value?.apkPath)
        assertEquals(submitted!!.canonicalFile, store.downloadedFileFor(update))
    }

    @Test fun interruptedReservationCanBeDiscardedWhenIdle() = runBlocking {
        val file = saved("install-pending.apk")
        assertEquals(3L, store.discardReady(update.tag, update.versionCode))
        assertFalse(file.exists())
        assertNull(tracked.value)
    }

    @Test fun busySessionProtectsReservedApk() = runBlocking {
        val file = saved("install-pending.apk")
        sessions = listOf(mockk<PackageInstaller.SessionInfo>())
        assertNull(store.discardReady(update.tag, update.versionCode))
        assertTrue(file.isFile)
        assertTrue(runCatching {
            store.submitTrackedInstall(update.tag, update.versionCode, null, null, false) { fail("Submitted while busy") }
        }.isFailure)
        Unit
    }

    @Test fun anotherReleaseCannotBeInstalledOrDiscarded() = runBlocking {
        val file = saved()
        assertNull(store.discardReady(update.tag, 99998L))
        assertTrue(runCatching {
            store.submitTrackedInstall(update.tag, 99998L, null, null, false) { fail("Wrong version") }
        }.isFailure)
        assertTrue(file.isFile)
    }

    @Test fun missingApkIsNotReadyAndMetadataCanBeCleared() = runBlocking {
        val file = saved()
        assertTrue(file.delete())
        assertNull(store.downloadedFileFor(update))
        assertTrue(runCatching {
            store.submitTrackedInstall(update.tag, update.versionCode, null, null, false) { fail("Missing APK") }
        }.isFailure)
        assertEquals(0L, store.discardReady(update.tag, update.versionCode))
        assertNull(tracked.value)
    }

    @Test fun corruptedDigestCannotBeHandedToInstaller() = runBlocking {
        val file = saved()
        val badDigest = "sha256:" + "0".repeat(64)
        assertNull(store.downloadedFileFor(update.copy(assetDigest = badDigest)))
        assertTrue(runCatching {
            store.submitTrackedInstall(update.tag, update.versionCode, 3L, badDigest, false) { fail("Bad digest") }
        }.isFailure)
        assertTrue(file.isFile)
    }

    @Test fun failedHandoffCanBeRetriedWithoutRenamingAgain() = runBlocking {
        saved()
        assertTrue(runCatching {
            store.submitTrackedInstall(update.tag, update.versionCode, 3L, null, false) { error("Interrupted") }
        }.isFailure)
        val pending = File(tracked.value!!.apkPath)
        assertTrue(pending.name.startsWith("install-"))
        var next: File? = null
        store.submitTrackedInstall(update.tag, update.versionCode, 3L, null, false) { next = it }
        assertEquals(pending.canonicalFile, next?.canonicalFile)
    }

    @Test fun discardCannotRaceInstallerSubmission() = runBlocking {
        saved()
        val entered = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
        val handoff = async {
            store.submitTrackedInstall(update.tag, update.versionCode, 3L, null, false) {
                entered.complete(Unit)
                complete.await()
                sessions = listOf(mockk<PackageInstaller.SessionInfo>())
            }
        }
        entered.await()
        val discard = async { store.discardReady(update.tag, update.versionCode) }
        yield()
        assertFalse(discard.isCompleted)
        complete.complete(Unit)
        handoff.await()
        assertNull(discard.await())
        assertTrue(File(tracked.value!!.apkPath).isFile)
    }

    private val verifiedUpdate get() = update.copy(
        assetDigest = "sha256:039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81"
    )

    @Test fun downloadReusesVerifiedOrphanWithoutNetwork() = runBlocking {
        val file = saved("ota-recovery-pending.apk")
        tracked.value = null
        assertEquals(file.canonicalFile, store.download(verifiedUpdate).getOrThrow())
        assertEquals(file.canonicalPath, tracked.value?.apkPath)
    }

    @Test fun manualInstallRejectsOrphanWithInvalidPackageOrSigner() = runBlocking {
        val file = saved("ota-recovery-pending.apk")
        tracked.value = null
        every { ApkInstaller.validateUpdate(any(), any(), any(), any()) } throws IllegalArgumentException("Wrong signer")
        assertFalse(store.submitManualInstall(verifiedUpdate) { fail("Invalid signer") })
        assertTrue(file.isFile)
        assertNull(tracked.value)
    }

    @Test fun manualInstallRecoversVerifiedOrphanAfterMetadataLoss() = runBlocking {
        val file = saved("ota-recovery-pending.apk")
        tracked.value = null
        ManualInstallFeedback.set(ManualInstallPhase.INSTALLING)
        var submitted: File? = null
        assertTrue(store.submitManualInstall(verifiedUpdate) { submitted = it })
        assertEquals("install-" + file.name, submitted?.name)
        assertEquals(submitted?.absolutePath, tracked.value?.apkPath)
        assertEquals(update.tag, tracked.value?.tag)
        assertEquals(update.versionCode, tracked.value?.versionCode)
    }

    @Test fun manualInstallRecoversAlreadyReservedApkWithWrongMetadata() = runBlocking {
        val file = saved("install-ota-recovery-pending.apk")
        tracked.value = DownloadedUpdate("older", file.absolutePath, 1L)
        var submitted: File? = null
        assertTrue(store.submitManualInstall(verifiedUpdate) { submitted = it })
        assertEquals(file.canonicalFile, submitted)
        assertEquals(update.tag, tracked.value?.tag)
    }

    @Test fun manualInstallNeverAdoptsUnverifiedOrWrongDigestOrphan() = runBlocking {
        val file = saved("ota-recovery-pending.apk")
        tracked.value = null
        assertFalse(store.submitManualInstall(update) { fail("Missing digest") })
        assertFalse(store.submitManualInstall(verifiedUpdate.copy(assetDigest = "sha256:" + "0".repeat(64))) { fail("Wrong digest") })
        assertTrue(file.isFile)
        assertNull(tracked.value)
    }

    @Test fun manualInstallMissingFileRequestsFreshDownloadInsteadOfThrowing() = runBlocking {
        val file = saved("ota-recovery-pending.apk")
        assertTrue(file.delete())
        assertFalse(store.submitManualInstall(verifiedUpdate) { fail("Missing file") })
    }

    @Test fun manualInstallStillRejectsBusyInstaller() = runBlocking {
        saved("ota-recovery-pending.apk")
        sessions = listOf(mockk<PackageInstaller.SessionInfo>())
        assertTrue(runCatching {
            store.submitManualInstall(verifiedUpdate) { fail("Busy installer") }
        }.isFailure)
    }

    @Test fun manualInstallerBlocksBackgroundReservationAndDiscard() = runBlocking {
        val file = saved()
        ManualInstallFeedback.set(ManualInstallPhase.SYSTEM_INSTALLER)
        assertNull(store.discardReady(update.tag, update.versionCode))
        assertTrue(runCatching {
            store.submitTrackedInstall(update.tag, update.versionCode, 3L, null, true) { fail("Concurrent install") }
        }.isFailure)
        assertTrue(file.isFile)
    }
}
