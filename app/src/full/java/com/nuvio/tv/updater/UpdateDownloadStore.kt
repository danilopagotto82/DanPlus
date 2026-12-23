package com.nuvio.tv.updater

import android.content.Context
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.updater.model.AppUpdate
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the downloaded update APK in app storage and remembers which release it belongs to, so a download made in the
 * background can be installed later, from the banner or by the idle install job.
 */
@Singleton
class UpdateDownloadStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val updatePreferences: UpdatePreferences,
    private val apkDownloader: ApkDownloader
) {
    // Files storage instead of cache, which the system may clear before the update is installed.
    private val updatesDir: File get() = File(context.filesDir, "updates")

    // The banner and the background job can ask for the same download; the second one waits and reuses the file.
    private val downloadMutex = Mutex()
    private val _transfer = MutableStateFlow<UpdateTransfer?>(null)
    internal val transfer = _transfer.asStateFlow()

    fun destinationFor(update: AppUpdate): File {
        val safeName = update.assetName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(updatesDir, safeName)
    }

    /** Returns the already downloaded APK for this release, or null when it is missing or incomplete. */
    suspend fun downloadedFileFor(update: AppUpdate): File? {
        val tracked = updatePreferences.downloadedUpdate.first() ?: return null
        if (!tracked.matchesRelease(update.tag, update.versionCode)) return null
        val validated = withContext(Dispatchers.IO) {
            ownedApk(File(tracked.apkPath))?.takeIf(File::isFile)?.takeIf {
                runCatching {
                    ApkInstaller.validateUpdate(context, it, update.versionCode, update.assetSizeBytes)
                    validateUpdateDigest(it, update.assetDigest)
                }.isSuccess
            }
        }
        // Never return a stale reference after a concurrent reservation/discard.
        return validated?.takeIf { updatePreferences.downloadedUpdate.first() == tracked && it.isFile }
    }

    /** Returns the downloaded APK when it is for a version newer than the installed one. */
    suspend fun pendingInstall(): PendingInstall? {
        val downloaded = updatePreferences.downloadedUpdate.first() ?: return null
        val file = ownedApk(File(downloaded.apkPath)) ?: return null
        if (!file.exists() || !downloaded.isNewerThanInstalled()) return null
        return PendingInstall(downloaded.tag, file, downloaded.versionCode)
    }

    suspend fun download(
        update: AppUpdate,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> }
    ): Result<File> = downloadMutex.withLock {
        downloadedFileFor(update)?.let { return@withLock Result.success(it) }
        if (installerBusy() || ManualInstallFeedback.phase.value.isActive) {
            return@withLock Result.failure(IllegalStateException("Update installer is busy"))
        }
        // Reuse a complete verified APK even if its persisted record disappeared.
        recoverVerifiedApk(update)?.let { recovered ->
            updatePreferences.setDownloadedUpdate(update.tag, recovered.absolutePath, update.versionCode)
            return@withLock Result.success(recovered)
        }
        updatesDir.mkdirs()
        val temporary = File.createTempFile("ota-", ".part", updatesDir)
        var unpublished: File? = null
        try {
            val start = android.os.SystemClock.elapsedRealtime()
            var reportedAt = start
            _transfer.value = UpdateTransfer(update.dismissalKey, 0L, update.assetSizeBytes?.takeIf { it > 0 }, null)
            val file = apkDownloader.download(update.assetUrl, temporary) { bytes, total ->
                val now = android.os.SystemClock.elapsedRealtime()
                val expected = total ?: update.assetSizeBytes?.takeIf { it > 0 }
                if (_transfer.value == null || now - reportedAt >= 150 || bytes == expected) {
                    reportedAt = now
                    _transfer.value = UpdateTransfer(update.dismissalKey, bytes, expected,
                        (now - start).takeIf { it >= 1_000L }?.let { (bytes * 1000.0 / it).toLong() })
                }
                onProgress(bytes, total)
            }.getOrThrow()
            val destination = File(updatesDir, file.nameWithoutExtension + "-" + destinationFor(update).name)
            check(file.renameTo(destination)) { "Could not save validated update" }
            unpublished = destination
            validateUpdateDigest(destination, update.assetDigest)
            ApkInstaller.validateUpdate(context, destination, update.versionCode, update.assetSizeBytes)
            withContext(kotlinx.coroutines.NonCancellable) {
                updatePreferences.setDownloadedUpdate(update.tag, destination.absolutePath, update.versionCode)
                unpublished = null
            }
            Result.success(destination)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            _transfer.value = null
            temporary.delete()
            unpublished?.delete()
        }
    }

    private fun installerBusy(): Boolean =
        runCatching { context.packageManager.packageInstaller.mySessions.isNotEmpty() }.getOrDefault(true)

    private fun ownedApk(file: File): File? = privateUpdateApk(updatesDir, file)

    private suspend fun discardTracked(downloaded: DownloadedUpdate): Long {
        val file = ownedApk(File(downloaded.apkPath))
        val bytes = file?.takeIf(File::isFile)?.length() ?: 0L
        if (file == null || !file.exists() || file.delete()) {
            updatePreferences.setDownloadedUpdate(null, null)
            return bytes
        }
        return 0L
    }

    /**
     * Resolve the release from durable metadata, not a possibly stale UI path.
     * Keep the lock through submission so discard/download cannot race the handoff.
     */
    suspend fun submitTrackedInstall(
        tag: String, code: Long?, expectedSize: Long?, digest: String?,
        background: Boolean, submit: suspend (File) -> Unit
    ) = downloadMutex.withLock {
        check(!installerBusy() && !(background && ManualInstallFeedback.phase.value.isActive)) {
            "Update installer is busy"
        }
        val current = updatePreferences.downloadedUpdate.first()
            ?.takeIf { it.matchesRelease(tag, code) } ?: error("Update is no longer available")
        val file = ownedApk(File(current.apkPath))?.takeIf(File::isFile)
            ?: error("Update file is no longer available")
        ApkInstaller.validateUpdate(context, file, code, expectedSize)
        validateUpdateDigest(file, digest)
        reserveAndSubmit(current, file, submit)
    }

    /**
     * Manual installation is a single locked operation. Durable metadata is a hint,
     * not the only proof of a completed download. Recover only an APK that matches
     * the selected release digest, package, signer, version and size.
     * False means there is no verified candidate; the UI must download again.
     */
    internal suspend fun submitManualInstall(update: AppUpdate, submit: suspend (File) -> Unit): Boolean =
        downloadMutex.withLock {
            check(!installerBusy()) { "Update installer is busy" }
            val ready = downloadedFileFor(update) ?: recoverVerifiedApk(update) ?: return@withLock false
            val current = DownloadedUpdate(update.tag, ready.absolutePath, update.versionCode)
            // Re-establish the selected identity even when the old record was absent or stale.
            // The lock remains held until PackageInstaller receives the reserved file.
            reserveAndSubmit(current, ready, submit)
            true
        }

    private fun recoverVerifiedApk(update: AppUpdate): File? {
        // Without an authoritative digest, a loose file is never adopted.
        val digest = update.assetDigest?.takeIf { it.matches(Regex("(?i)sha256:[a-f0-9]{64}")) }
            ?: return null
        val suffix = "-" + destinationFor(update).name
        return updatesDir.listFiles().orEmpty().asSequence()
            .filter { it.isFile && (it.name.startsWith("ota-") || it.name.startsWith("install-ota-")) &&
                it.name.endsWith(suffix) }
            .mapNotNull(::ownedApk)
            .filter { update.assetSizeBytes == null || it.length() == update.assetSizeBytes }
            .firstOrNull { candidate ->
                runCatching {
                    validateUpdateDigest(candidate, digest)
                    ApkInstaller.validateUpdate(context, candidate, update.versionCode, update.assetSizeBytes)
                }.isSuccess
            }
    }

    private suspend fun reserveAndSubmit(
        current: DownloadedUpdate, file: File, submit: suspend (File) -> Unit
    ) {
        val handoff = if (file.name.startsWith("install-")) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                updatePreferences.setDownloadedUpdate(current.tag, file.absolutePath, current.versionCode)
            }
            file
        } else {
            val reserved = File(updatesDir, "install-" + file.name)
            check(!reserved.exists() && file.renameTo(reserved)) { "Could not reserve update for installer" }
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    updatePreferences.setDownloadedUpdate(current.tag, reserved.absolutePath, current.versionCode)
                }
            } catch (error: Exception) {
                reserved.renameTo(file)
                throw error
            }
            reserved
        }
        submit(handoff)
    }

    /** Returns the number of bytes removed from the private update directory. */
    suspend fun clear(): Long = downloadMutex.withLock {
        if (installerBusy() || ManualInstallFeedback.phase.value.isActive) return@withLock 0L
        updatePreferences.downloadedUpdate.first()?.let { discardTracked(it) } ?: 0L
    }

    /** An interrupted reservation is discardable when no installer is active. */
    suspend fun discardReady(tag: String, code: Long?): Long? = downloadMutex.withLock {
        if (installerBusy() || ManualInstallFeedback.phase.value.isActive) return@withLock null
        val current = updatePreferences.downloadedUpdate.first()
            ?.takeIf { it.matchesRelease(tag, code) } ?: return@withLock null
        discardTracked(current).takeIf { updatePreferences.downloadedUpdate.first() == null }
    }

    suspend fun clearIfInstalled(): Long = downloadMutex.withLock {
        if (installerBusy()) return@withLock 0L
        val downloaded = updatePreferences.downloadedUpdate.first()
        var bytes = if (downloaded != null && !downloaded.isNewerThanInstalled()) discardTracked(downloaded) else 0L
        updatesDir.listFiles()?.filter {
            it.isFile && it.name.startsWith("ota-") && it.extension == "part" &&
                it.canonicalFile == it.absoluteFile
        }?.forEach {
            val size = it.length()
            if (it.delete()) bytes += size
        }
        bytes
    }
}

data class DownloadedUpdate(val tag: String, val apkPath: String, val versionCode: Long? = null) {
    internal fun matchesRelease(expectedTag: String, expectedCode: Long?): Boolean =
        tag == expectedTag && versionCode == expectedCode

    /** By version code when the release had one, as the update check decides; by name otherwise. */
    fun isNewerThanInstalled(
        installedName: String = BuildConfig.VERSION_NAME,
        installedCode: Long = BuildConfig.VERSION_CODE.toLong()
    ): Boolean = VersionUtils.isRemoteNewer(tag, installedName, versionCode, installedCode)
}

data class PendingInstall(val tag: String, val file: File, val versionCode: Long?)

internal data class UpdateTransfer(val release: String, val bytes: Long, val total: Long?, val bytesPerSecond: Long?)

internal fun privateUpdateApk(directory: File, file: File): File? = runCatching {
    file.canonicalFile.takeIf {
        it.parentFile == directory.canonicalFile && it.name == file.name && it.extension.equals("apk", true)
    }
}.getOrNull()
