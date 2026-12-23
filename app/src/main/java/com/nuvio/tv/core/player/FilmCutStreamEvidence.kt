package com.nuvio.tv.core.player

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState

/** Adapter for the existing parsed release metadata. No network and no changes to legacy autoplay. */
internal fun Stream.filmCutEvidence(knownTitle: String?): FilmCutEvidence {
    val parsed = clientResolve?.stream?.raw?.parsed
    return FilmCutPolicy.evidence(parsed?.edition, parsed?.extended, parsed?.theatrical,
        parsed?.remastered, parsed?.unrated,
        behaviorHints?.filename ?: clientResolve?.filename ?: clientResolve?.stream?.raw?.filename,
        knownTitle)
}

/** The restricted path currently accepts only a ready internal HTTP source. */
internal fun Stream.filmCutDirectUrl(): String? {
    val source = url ?: return null
    val uri = runCatching { java.net.URI(source) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) && !uri.scheme.equals("http", ignoreCase = true)) return null
    if (uri.host.isNullOrBlank() || uri.rawUserInfo != null || serverTarget != null || ytId != null ||
        clientResolve != null || isTorrent()) return null
    val pathExtension = uri.path?.substringAfterLast('/')?.substringAfterLast('.', "")
        ?.lowercase(java.util.Locale.ROOT)
    if (pathExtension in setOf("m3u8", "m3u", "mpd", "ism", "isml")) return null
    if (uri.path.orEmpty().contains(".ism/manifest", ignoreCase = true)) return null
    if (getEffectiveInfoHash() != null && !confirmedCinemaCache()) return null
    val filename = behaviorHints?.filename ?: uri.path ?: return null
    val extension = filename.substringAfterLast('.').lowercase(java.util.Locale.ROOT)
    return source.takeIf { extension in setOf("mkv", "mp4", "m4v", "webm") }
}

/** A newer explicit cache check overrides an addon hint. Unknown never becomes confirmed. */
internal fun Stream.confirmedCinemaCache(): Boolean =
    when (debridCacheStatus?.state) {
        StreamDebridCacheState.CACHED -> true
        null -> clientResolve?.isCached == true
        else -> false
    }
