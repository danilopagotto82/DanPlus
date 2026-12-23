package com.nuvio.tv.core.torrent

import com.nuvio.engine.NuvioEngineConfig
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import java.io.File

internal const val DEFAULT_TORRENT_MEMORY_BYTES = 64L * 1024L * 1024L
internal const val LAB_TORRENT_MEMORY_BYTES = 128L * 1024L * 1024L
internal data class TorrentCacheBudget(val memoryBytes: Long, val diskBytes: Long, val ramPreferred: Boolean)

/** Only an opt-in LAB preference. Native disk writes and seek behavior still need physical proof. */
internal fun torrentCacheBudget(requested: Boolean, diskBytes: Long, availableBytes: Long,
    thresholdBytes: Long, lowMemory: Boolean): TorrentCacheBudget {
    val normal = TorrentCacheBudget(DEFAULT_TORRENT_MEMORY_BYTES, diskBytes, false)
    if (!requested || lowMemory || thresholdBytes < 0 || availableBytes < thresholdBytes ||
        availableBytes - thresholdBytes < 2 * LAB_TORRENT_MEMORY_BYTES) return normal
    return TorrentCacheBudget(LAB_TORRENT_MEMORY_BYTES, 0L, true)
}

internal fun buildTorrentEngineConfig(
    stateDirectory: File,
    cacheDirectory: File,
    uploadEnabled: Boolean,
    torrentProfile: TorrentProfile,
    diskCacheCapacityBytes: Long,
    memoryCacheCapacityBytes: Long = DEFAULT_TORRENT_MEMORY_BYTES
): NuvioEngineConfig = NuvioEngineConfig(
    dataDirectory = stateDirectory,
    cacheDirectory = cacheDirectory,
    memoryCacheCapacityBytes = memoryCacheCapacityBytes,
    diskCacheCapacityBytes = diskCacheCapacityBytes,
    torrentProfile = when (torrentProfile) {
        TorrentProfile.SOFT -> NuvioTorrentProfile.Soft
        TorrentProfile.BALANCED -> NuvioTorrentProfile.Balanced
        TorrentProfile.FAST -> NuvioTorrentProfile.Fast
    },
    uploadMode = if (uploadEnabled) {
        NuvioUploadMode.Unlimited
    } else {
        NuvioUploadMode.Disabled
    },
    streamInactivityTimeoutMilliseconds = 0
)

internal fun migrateNestedPayloadDirectory(cacheDirectory: File) {
    val payloadDirectory = File(cacheDirectory, "payload")
    val nestedDirectory = File(payloadDirectory, "payload")
    val entries = nestedDirectory.listFiles() ?: return
    entries.forEach { entry ->
        val target = File(payloadDirectory, entry.name)
        if (target.exists() || !entry.renameTo(target)) {
            entry.deleteRecursively()
        }
    }
    nestedDirectory.deleteRecursively()
}

internal fun unexpectedStreamStopError(
    requestId: Long,
    eventStreamId: String?,
    currentStreamId: String?,
    message: String?,
    fallbackMessage: String
): TorrentState.Error? {
    if (requestId != 0L || currentStreamId == null || eventStreamId != currentStreamId) {
        return null
    }
    return TorrentState.Error(message?.trim()?.takeIf(String::isNotEmpty) ?: fallbackMessage)
}

internal fun unexpectedTorrentError(
    eventTorrentId: String?,
    currentTorrentId: String?,
    message: String?,
    fallbackMessage: String
): TorrentState.Error? {
    if (eventTorrentId == null ||
        currentTorrentId == null ||
        eventTorrentId != currentTorrentId
    ) {
        return null
    }
    return TorrentState.Error(message?.trim()?.takeIf(String::isNotEmpty) ?: fallbackMessage)
}
