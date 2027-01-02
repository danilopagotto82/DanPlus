package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.debrid.DirectDebridStreamFilter
import com.nuvio.tv.core.player.thumbnail.CopyChoice
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamResolution
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Which list entry the player may switch to on its own when a source fails.
 *
 * Entries with a playable http(s) link qualify, media server entries (their link is made when they
 * are opened), and debrid entries the service reports as cached: those are added only if cached, so
 * no download starts. Plain torrents and magnets are skipped (they would play peer to peer), as are
 * uncached entries, external links (they open a browser) and Usenet entries (they fetch the release).
 */
internal object SourceFailoverSelection {
    private val defaultFacts = DebridStreamPreferences()

    /**
     * Tier order inside the same quality/resolution band during source fallback:
     * 1. Cached Debrid (never uncached/checking/unknown)
     * 2. Direct HTTP(S) / media server
     * 3. Usenet (playable HTTP(S) bridge link)
     * 4. P2P (plain torrent/magnet, never an uncached Debrid entry)
     */
    internal enum class FailoverSourceTier {
        DEBRID_CACHED,
        HTTP_DIRECT,
        USENET,
        P2P
    }

    /**
     * Classifies a candidate for quality-first fallback across addons.
     * Returns null for uncached Debrid entries, external browser links, or episode mismatches.
     */
    fun classifyForQualityFailover(stream: Stream, season: Int?, episode: Int?): FailoverSourceTier? {
        if (stream.isExternal() || !matchesEpisode(stream, season, episode)) return null
        when (stream.debridCacheStatus?.state) {
            StreamDebridCacheState.CHECKING,
            StreamDebridCacheState.NOT_CACHED,
            StreamDebridCacheState.UNKNOWN -> return null
            null, StreamDebridCacheState.CACHED -> Unit
        }
        val resolve = stream.clientResolve
        if (resolve != null && resolve.type.equals("debrid", ignoreCase = true) && resolve.isCached != true) {
            return null
        }
        if (isUsenet(stream)) {
            return if (addressKey(stream.getStreamUrl()) != null) FailoverSourceTier.USENET else null
        }
        if (stream.isDirectDebrid() || stream.debridCacheStatus?.state == StreamDebridCacheState.CACHED) {
            val url = stream.getStreamUrl()?.takeIf(String::isNotBlank)
            return if (stream.isDirectDebrid() || (url != null && addressKey(url) != null)) {
                FailoverSourceTier.DEBRID_CACHED
            } else {
                null
            }
        }
        if (stream.serverTarget != null) return FailoverSourceTier.HTTP_DIRECT
        val url = stream.getStreamUrl()?.takeIf(String::isNotBlank)
        if (url != null) {
            return if (addressKey(url) != null) FailoverSourceTier.HTTP_DIRECT else null
        }
        if (stream.isTorrent() && stream.debridCacheStatus == null && stream.clientResolve == null) {
            return FailoverSourceTier.P2P
        }
        return null
    }

    /**
     * Selects the next fallback source across ALL addons by exhausting the current quality/resolution
     * band first (Debrid Cached -> HTTP Direct -> Usenet -> P2P) before stepping down to lower quality.
     * Never selects uncached Debrid entries; returns null when exhausted so UI returns to the source list.
     */
    fun selectNextByQualityAndTier(
        streams: List<Stream>,
        currentStream: Stream,
        triedKeys: Set<String>,
        season: Int?,
        episode: Int?,
        preferences: DebridStreamPreferences = defaultFacts,
        predicate: (Stream) -> Boolean = { true }
    ): Stream? {
        val currentKey = failoverKey(currentStream)
        val currentAddress = addressKey(currentStream.getStreamUrl())
        val currentDebridKey = debridKey(currentStream)
        val currentResRank = DirectDebridStreamFilter.factsFor(currentStream, preferences).resolutionRank

        val eligible = streams.mapIndexedNotNull { idx, candidate ->
            if (candidate == currentStream) return@mapIndexedNotNull null
            if (!predicate(candidate)) return@mapIndexedNotNull null
            val tier = classifyForQualityFailover(candidate, season, episode) ?: return@mapIndexedNotNull null
            val key = failoverKey(candidate) ?: return@mapIndexedNotNull null
            val address = addressKey(candidate.getStreamUrl())
            val dKey = debridKey(candidate)
            if (key == currentKey || key in triedKeys) return@mapIndexedNotNull null
            if (address != null && (address == currentAddress || address in triedKeys)) return@mapIndexedNotNull null
            if (dKey != null && (dKey == currentDebridKey || dKey in triedKeys)) return@mapIndexedNotNull null
            val facts = DirectDebridStreamFilter.factsFor(candidate, preferences)
            Triple(candidate, tier, Triple(facts.resolutionRank, facts.qualityRank, idx))
        }
        if (eligible.isEmpty()) return null

        return eligible.minWithOrNull(
            compareBy<Triple<Stream, FailoverSourceTier, Triple<Int, Int, Int>>> { (_, _, meta) ->
                if (meta.first <= currentResRank) 0 else 1
            }
                .thenBy { (_, _, meta) -> meta.first }
                .thenBy { (_, tier, _) -> tier.ordinal }
                .thenBy { (_, _, meta) -> meta.second }
                .thenBy { (_, _, meta) -> meta.third }
        )?.first
    }

    /**
     * In-player quick switch (DP-EXP-03): picks the next cached/direct alternative in the SAME
     * quality/resolution band from another addon (or same addon if none), keeping the exact scene
     * position and never selecting uncached Debrid entries.
     */
    fun selectNextSameQualityInPlayer(
        streams: List<Stream>,
        currentStream: Stream,
        triedKeys: Set<String>,
        season: Int?,
        episode: Int?,
        preferences: DebridStreamPreferences = defaultFacts,
        predicate: (Stream) -> Boolean = { true }
    ): Stream? = selectNextByQualityAndTier(
        streams = streams,
        currentStream = currentStream,
        triedKeys = triedKeys,
        season = season,
        episode = episode,
        preferences = preferences
    ) { candidate ->
        predicate(candidate) &&
            DirectDebridStreamFilter.factsFor(candidate, preferences).resolutionRank ==
            DirectDebridStreamFilter.factsFor(currentStream, preferences).resolutionRank
    }

    /**
     * In-player quick switch (DP-EXP-03): steps down one quality/weight level (e.g. 4K Remux ->
     * 4K WEB-DL -> 1080p cached) to ride out network congestion, preserving language and never
     * selecting uncached Debrid entries.
     */
    fun selectLighterVersionInPlayer(
        streams: List<Stream>,
        currentStream: Stream,
        triedKeys: Set<String>,
        season: Int?,
        episode: Int?,
        preferences: DebridStreamPreferences = defaultFacts,
        predicate: (Stream) -> Boolean = { true }
    ): Stream? {
        val currentFacts = DirectDebridStreamFilter.factsFor(currentStream, preferences)
        val currentKey = failoverKey(currentStream)
        val currentAddress = addressKey(currentStream.getStreamUrl())
        val currentDebridKey = debridKey(currentStream)

        val candidates = streams.mapIndexedNotNull { idx, candidate ->
            if (candidate == currentStream || !predicate(candidate)) return@mapIndexedNotNull null
            val tier = classifyForQualityFailover(candidate, season, episode) ?: return@mapIndexedNotNull null
            if (tier == FailoverSourceTier.P2P) return@mapIndexedNotNull null
            val key = failoverKey(candidate) ?: return@mapIndexedNotNull null
            val address = addressKey(candidate.getStreamUrl())
            val dKey = debridKey(candidate)
            if (key == currentKey || key in triedKeys) return@mapIndexedNotNull null
            if (address != null && (address == currentAddress || address in triedKeys)) return@mapIndexedNotNull null
            if (dKey != null && (dKey == currentDebridKey || dKey in triedKeys)) return@mapIndexedNotNull null
            val facts = DirectDebridStreamFilter.factsFor(candidate, preferences)
            val isLighter = facts.resolutionRank > currentFacts.resolutionRank ||
                (facts.resolutionRank == currentFacts.resolutionRank && facts.qualityRank > currentFacts.qualityRank) ||
                (facts.resolutionRank == currentFacts.resolutionRank &&
                    facts.size != null && currentFacts.size != null && facts.size < currentFacts.size)
            if (!isLighter) return@mapIndexedNotNull null
            Triple(candidate, tier, Triple(facts.resolutionRank, facts.qualityRank, idx))
        }
        if (candidates.isEmpty()) return null
        return candidates.minWithOrNull(
            compareBy<Triple<Stream, FailoverSourceTier, Triple<Int, Int, Int>>> { (_, _, meta) -> meta.first }
                .thenBy { (_, tier, _) -> tier.ordinal }
                .thenBy { (_, _, meta) -> meta.second }
                .thenBy { (_, _, meta) -> meta.third }
        )?.first
    }

    /**
     * The server version, the link, or for a debrid entry not prepared yet its torrent and file,
     * so a failed entry is not tried twice.
     */
    fun failoverKey(stream: Stream): String? =
        stream.serverTarget?.key()
            ?: stream.getStreamUrl()?.takeIf { it.isNotBlank() }
            ?: stream.getEffectiveInfoHash()?.let { "$it:${stream.getEffectiveFileIdx() ?: -1}" }

    /** Use the same HTTP URL identity before and after resolution, keeping signed queries intact. */
    fun addressKey(url: String?): String? = url?.trim()
        ?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
        ?.toHttpUrlOrNull()?.newBuilder()
        ?.username("")?.password("")?.fragment(null)?.build()?.toString()

    fun debridKey(stream: Stream): String? {
        val resolve = stream.clientResolve?.takeIf { stream.isDirectDebrid() } ?: return null
        val hash = stream.getEffectiveInfoHash()?.lowercase() ?: return null
        val fileIndex = stream.getEffectiveFileIdx()
        val file = fileIndex?.toString() ?: resolve.filename?.takeIf(String::isNotBlank) ?: return null
        return "debrid:${resolve.service?.lowercase()}:${resolve.serviceIndex}:$hash:$file"
    }

    fun matchesEpisode(stream: Stream, season: Int?, episode: Int?): Boolean {
        val resolve = stream.clientResolve
        if (resolve != null) {
            if (season != null && resolve.season != null && resolve.season != season) return false
            if (episode != null && resolve.episode != null && resolve.episode != episode) return false
            val parsed = resolve.stream?.raw?.parsed
            val parsedSeasons = parsed?.seasons.orEmpty()
            val parsedEpisodes = parsed?.episodes.orEmpty()
            if (season != null && parsedSeasons.isNotEmpty() && season !in parsedSeasons) return false
            if (episode != null && parsedEpisodes.isNotEmpty() && episode !in parsedEpisodes) return false
        }
        return true
    }

    fun isAutoFailoverPlayable(stream: Stream, season: Int?, episode: Int?): Boolean {
        if (stream.isExternal() || isUsenet(stream) || !matchesEpisode(stream, season, episode)) return false
        if (stream.serverTarget != null) return true
        when (stream.debridCacheStatus?.state) {
            null, StreamDebridCacheState.CACHED -> Unit
            StreamDebridCacheState.CHECKING,
            StreamDebridCacheState.NOT_CACHED,
            StreamDebridCacheState.UNKNOWN -> return false
        }
        val url = stream.getStreamUrl()?.takeIf(String::isNotBlank)
        if (url != null) return addressKey(url) != null
        return stream.isDirectDebrid()
    }

    /** A Usenet entry, by its add-on's marking, its link or its name (an NZB indexer or "Usenet"). */
    fun isUsenet(stream: Stream): Boolean {
        stream.clientResolve?.let { if (CopyChoice.usenetMarked(it.type, it.service)) return true }
        if (SlowStartServer.isUsenet(stream.getStreamUrl())) return true
        return SlowStartServer.USENET_NAME.containsMatchIn(stream.name?.lineSequence()?.firstOrNull().orEmpty())
    }

    /**
     * Scan after the current entry, then wrap once. A partial list can grow between calls.
     * The request identity and attempted entries are checked on every scan.
     */
    fun selectNext(
        streams: List<Stream>,
        currentIndex: Int,
        listRequestKey: String?,
        currentRequestKey: String?,
        deadUrls: Set<String>,
        season: Int?,
        episode: Int?,
        addonName: String? = null,
        attemptedKeys: Set<String> = emptySet(),
        knownBytesPerSecond: (Stream) -> Long? = { null },
        matchesProfile: (Stream) -> Boolean = { true }
    ): Stream? {
        if (currentRequestKey == null || listRequestKey != currentRequestKey) return null
        val playingIndex = currentIndex.takeIf { it in streams.indices } ?: -1
        val playingAddress = addressKey(streams.getOrNull(playingIndex)?.getStreamUrl())
        val deadAddresses = deadUrls.mapNotNullTo(HashSet(), ::addressKey)
        var preferred: Stream? = null
        var preferredSpeed = 0L
        for (offset in streams.indices) {
            val index = (playingIndex + 1 + offset) % streams.size
            if (index == playingIndex) continue
            val candidate = streams[index]
            if (addonName != null && candidate.addonName != addonName) continue
            if (!isAutoFailoverPlayable(candidate, season, episode) || !matchesProfile(candidate)) continue
            val key = failoverKey(candidate) ?: continue
            val address = addressKey(candidate.getStreamUrl())
            val triedDebridFile = debridKey(candidate)?.let { it in attemptedKeys } == true
            if (key in deadUrls || key in attemptedKeys ||
                (address != null && (address == playingAddress || address in deadAddresses)) ||
                triedDebridFile
            ) continue
            val speed = knownBytesPerSecond(candidate)?.takeIf { it > 0L } ?: return preferred ?: candidate
            val first = preferred
            if (first != null && !samePlaybackPreferences(first, candidate)) return first
            if (speed > preferredSpeed) {
                preferred = candidate
                preferredSpeed = speed
            }
        }
        return preferred
    }

    /** Speed only breaks ties inside a run of measured, equivalent choices. */
    private fun samePlaybackPreferences(first: Stream, second: Stream): Boolean {
        if (first.behaviorHints?.bingeGroup != second.behaviorHints?.bingeGroup) return false
        val left = DirectDebridStreamFilter.factsFor(first, defaultFacts)
        val right = DirectDebridStreamFilter.factsFor(second, defaultFacts)
        return left.resolution != DebridStreamResolution.UNKNOWN && left.copy(size = null) == right.copy(size = null)
    }

    fun startPositionMs(explicitSeekMs: Long?, playingPositionMs: Long?, carriedPositionMs: Long?, durationMs: Long?): Long? {
        val position = explicitSeekMs ?: playingPositionMs ?: carriedPositionMs ?: return null
        val lastPosition = durationMs?.takeIf { it > 0L }?.minus(1) ?: Long.MAX_VALUE
        return position.coerceIn(0L, lastPosition)
    }
}
