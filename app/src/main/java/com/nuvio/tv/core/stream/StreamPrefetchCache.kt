package com.nuvio.tv.core.stream

import android.os.SystemClock
import android.util.Log
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.player.PrefetchedSelection
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.repository.StreamRepository
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Per-profile, opt-in source listing cache. Provider resolution and media access are playback-only.
 * One cancellable search runs at a time; four completed metadata entries live for at most five minutes.
 * Explicit Play reuses metadata where possible and falls back to its normal repository search.
 */
object StreamPrefetchCache {

    private const val TAG = "StreamPrefetch"
    private const val TTL_MS = 5L * 60L * 1000L
    private const val MAX_ENTRIES = 4
    private const val JOIN_TIMEOUT_MS = 20_000L
    private const val RANK_TIMEOUT_MS = 3_000L
    private const val EMPTY_CAP_WAIT_MS = 20_000L
    private const val EMPTY_CAP_POLL_MS = 100L
    /** The player takes over a completed list only this fresh; an older one is loaded again. */
    const val PLAYER_REUSE_MS = 3L * 60L * 1000L

    /** Outlives any ViewModel: the details screen may be gone before this finishes. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class Entry(
        val streams: List<AddonStreams>,
        val atMs: Long,
        /** Winner ranked at prefetch time, null when no ranker was supplied. */
        var selection: PrefetchedSelection?,
        /**
         * True when this pool was cut short by the prefetch completion cap
         * (see collectFinal). Remaining speculative source children are cancelled.
         * Explicit Play re-collects normally instead of treating a subset as final.
         */
        val capHit: Boolean = false,
        val playbackComplete: Boolean,
        val configuration: String?
    )

    private val lock = Any()
    private var policyProfile: Int? = null
    private var policyEnabled = false
    private var policyRevision = 0L
    private val allowed = MutableStateFlow(false)
    val speculationAllowed = allowed.asStateFlow()
    private var policyGeneration = 0L
    @Volatile private var profileReader: () -> Pair<Int?, Long> = { null to 0L }
    private fun currentProfile() = profileReader().first

    fun bindProfile(reader: () -> Pair<Int?, Long>) = synchronized(lock) { profileReader = reader }

    /** No speculative work until the current profile's saved preference is loaded. */
    fun updatePolicy(profile: Int, enabled: Boolean, revision: Long = profileReader().second) = synchronized(lock) {
        if (policyProfile == profile && policyEnabled == enabled && policyRevision == revision) return@synchronized
        if (policyProfile != profile || policyRevision != revision) completed.clear()
        policyProfile = profile
        policyEnabled = enabled
        policyRevision = revision
        cancelPendingLocked()
        allowed.value = permittedLocked()
    }

    fun cancelPending() = synchronized(lock) { cancelPendingLocked() }

    private fun cancelPendingLocked() {
        policyGeneration++
        val request = inFlightJob
        inFlightJob = null
        inFlightKey = null
        request?.cancel()
    }

    private fun policyIdentityCurrent() = profileReader() == (policyProfile to policyRevision)

    private fun permittedLocked() = policyEnabled && policyIdentityCurrent()

    private val completed = LinkedHashMap<String, Entry>(4, 0.75f, true)
    private var inFlightKey: String? = null
    private var inFlightJob: Deferred<List<AddonStreams>>? = null

    /**
     * True when the in-flight job was started by a background warmer.
     * Consulted only while [inFlightJob] is active, so a stale value after the
     * job clears itself is harmless. Guarded by [lock] like its siblings.
     */
    private var inFlightBackground: Boolean = false

    fun keyOf(type: String, videoId: String, season: Int?, episode: Int?): String {
        val (profile, revision) = profileReader()
        return "$profile|$revision|$type|$videoId|${season ?: -1}|${episode ?: -1}"
    }

    internal fun isCurrentRequestKey(key: String): Boolean {
        val (profile, revision) = profileReader()
        return profile != null && key.startsWith("$profile|$revision|")
    }

    /** Caller must hold [lock]. */
    private fun freshLocked(key: String): List<AddonStreams>? {
        if (!policyIdentityCurrent()) return null
        val entry = completed[key] ?: return null
        if (SystemClock.elapsedRealtime() - entry.atMs > TTL_MS) {
            completed.remove(key)
            return null
        }
        return entry.streams
    }

    /** Caller must hold [lock]. */
    private fun putLocked(
        key: String,
        streams: List<AddonStreams>,
        selection: PrefetchedSelection?,
        capHit: Boolean,
        playbackComplete: Boolean,
        configuration: String?
    ) {
        completed[key] = Entry(streams, SystemClock.elapsedRealtime(), selection, capHit, playbackComplete, configuration)
        while (completed.size > MAX_ENTRIES) {
            val eldest = completed.keys.firstOrNull() ?: break
            completed.remove(eldest)
        }
    }

    /**
     * Returns the actual metadata request, including completed and in-flight dedup hits.
     * Awaiting it never transfers cancellation ownership to the caller.
     */
    fun prefetch(
        repository: StreamRepository,
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        source: String,
        background: Boolean = false,
        capMs: Long? = null,
        rank: (suspend (List<AddonStreams>) -> PrefetchedSelection?)? = null
    ): Deferred<List<AddonStreams>>? {
        if (type.isBlank() || videoId.isBlank()) return null
        synchronized(lock) {
            if (!permittedLocked()) return null
            val identity = profileReader()
            val key = keyOf(type, videoId, season, episode)
            if (identity != profileReader()) return null
            freshLocked(key)?.let { return CompletableDeferred(it) }
            val existing = inFlightJob
            if (inFlightKey == key && existing != null && existing.isActive) {
                if (!background) inFlightBackground = false
                return existing
            }
            if (background && existing?.isActive == true && !inFlightBackground) return null

            existing?.cancel()
            val generation = policyGeneration
            inFlightKey = key
            inFlightBackground = background
            val request = scope.async {
                val configuration = configurationToken(repository,type,videoId,season,episode)
                val (result, capHit, failed) = collectFinal(repository, type, videoId, season, episode, capMs, configuration)
                val playbackComplete = configuration != null && !capHit && !failed && result.any { it.streams.isNotEmpty() } &&
                    reuseAllowed(repository, type, videoId, season, episode, result) &&
                    configurationToken(repository,type,videoId,season,episode) == configuration
                val selection = try {
                    rank?.let { withTimeoutOrNull(RANK_TIMEOUT_MS) { it(result) } }
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                } catch (_: Exception) {
                    Log.w(TAG, "PREFETCH rank failed")
                    null
                }
                currentCoroutineContext().ensureActive()
                synchronized(lock) {
                    if (generation != policyGeneration || !permittedLocked() || identity != profileReader()) {
                        return@async emptyList()
                    }
                    if (result.isNotEmpty()) putLocked(key, result, selection, capHit, playbackComplete, configuration)
                }
                result
            }
            inFlightJob = request
            request.invokeOnCompletion { clearRequest(request) }
            Log.i(TAG, "PREFETCH start source=$source")
            return request
        }
    }

    private fun clearRequest(request: Job) = synchronized(lock) {
        if (inFlightJob === request) {
            inFlightKey = null
            inFlightJob = null
        }
    }

    /** Attach a hero ranking only to the exact list that was admitted for this profile and target. */
    internal fun rememberSelection(key: String, streams: List<AddonStreams>, selection: PrefetchedSelection) =
        synchronized(lock) {
            if (permittedLocked() && freshLocked(key) === streams) completed[key]?.selection = selection
        }

    /**
     * Runs [collect] until [capMs]; with no streams by then it keeps going until the first arrive, up to
     * [emptyWaitMs] from the start, so a slow source still gets a pick. True when the search was cut short.
     */
    internal suspend fun collectCapped(
        capMs: Long,
        emptyWaitMs: Long,
        hasStreams: () -> Boolean,
        collect: suspend () -> Unit
    ): Boolean = coroutineScope {
        val collecting = launch { collect() }
        val finished = withTimeoutOrNull(capMs) { collecting.join() } != null
        if (!finished) {
            withTimeoutOrNull((emptyWaitMs - capMs).coerceAtLeast(0L)) {
                while (collecting.isActive && !hasStreams()) delay(EMPTY_CAP_POLL_MS)
            }
        }
        val cut = collecting.isActive
        if (cut) collecting.cancel()
        cut
    }

    private data class CollectFinalResult(
        val streams: List<AddonStreams>,
        val capHit: Boolean,
        val failed: Boolean
    )

    private suspend fun collectFinal(
        repository: StreamRepository,
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        capMs: Long?,
        configuration: String?
    ): CollectFinalResult {
        val last = AtomicReference<List<AddonStreams>>(emptyList())
        var capHit = false
        var failed = false
        // Each Success emission from the repository carries the FULL accumulated
        // pool, so `last` after the collect (or after the cap cancels it) always
        // holds the most complete set seen. Under the cap, withTimeoutOrNull
        // cancels this speculative search and all its source children. A cap-hit
        // remains partial: explicit Play can collect the normal complete search.
        val collectBlock: suspend () -> Unit = {
            repository.getStreamsForPrefetch(type, videoId, season, episode, configuration).collect { result ->
                when (result) {
                    is NetworkResult.Success -> last.set(result.data)
                    is NetworkResult.Error -> failed = true
                    NetworkResult.Loading -> Unit
                }
            }
        }
        if (capMs != null) {
            capHit = collectCapped(capMs, EMPTY_CAP_WAIT_MS, { last.get().any { it.streams.isNotEmpty() } }, collectBlock)
            if (capHit) Log.i(TAG, "PREFETCH cap-hit ms=$capMs groups=${last.get().size}")
        } else {
            collectBlock()
        }
        if (failed && last.get().none { it.streams.isNotEmpty() }) error("Prefetch metadata unavailable")
        Log.i(TAG, "PREFETCH done groups=${last.get().size}")
        return CollectFinalResult(last.get(), capHit, failed)
    }

    /**
     * The winner ranked during the prefetch, or null.
     *
     * Read at presentation time rather than at [streamsFor] time, so a prefetch
     * that completes during the join is still usable. A join that falls through
     * to the live flow returns null here and the caller ranks live.
     */
    fun selectionFor(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?
    ): PrefetchedSelection? {
        val key = keyOf(type, videoId, season, episode)
        synchronized(lock) {
            if (!policyIdentityCurrent()) return null
            val entry = completed[key] ?: return null
            if (SystemClock.elapsedRealtime() - entry.atMs > TTL_MS) {
                completed.remove(key)
                return null
            }
            return entry.selection.takeIf { entry.playbackComplete && !entry.capHit }
        }
    }

    /**
     * True when the completed prefetch for this target was cut short by the
     * completion cap. Read at presentation time by the ViewModel to decide
     * whether still-loading source chips are genuinely dead or merely late
     * (alive in the session and re-collectable). No TTL prune here; an evicted
     * entry simply yields a conservative false.
     */
    fun capHitFor(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?
    ): Boolean {
        val key = keyOf(type, videoId, season, episode)
        synchronized(lock) {
            return policyIdentityCurrent() && (completed[key]?.capHit ?: false)
        }
    }

    /**
     * Whether a completed list may stand in for the player's own load: complete (not cut short by the cap), at most
     * [maxAgeMs] old and of the profile now in use.
     */
    fun reusableForPlayer(ageMs: Long, capHit: Boolean, sameProfile: Boolean, maxAgeMs: Long = PLAYER_REUSE_MS): Boolean =
        sameProfile && !capHit && ageMs in 0..maxAgeMs

    /**
     * The completed list the stream screen just showed for this target (same profile, title, season and episode),
     * for the player's own source list instead of searching every source again; null when there is none fit to
     * reuse ([reusableForPlayer]): the player then loads it as usual.
     */
    suspend fun completedForPlayer(repository: StreamRepository, type: String, videoId: String, season: Int?, episode: Int?): List<AddonStreams>? {
        if (type.isBlank() || videoId.isBlank()) return null
        val identity = profileReader()
        val key = keyOf(type, videoId, season, episode)
        val streams = synchronized(lock) {
            val entry = completed[key]?.takeIf { it.playbackComplete } ?: return null
            val age = SystemClock.elapsedRealtime() - entry.atMs
            if (!reusableForPlayer(age, entry.capHit, policyIdentityCurrent() && currentProfile() != null)) return null
            entry.streams.takeIf { it.isNotEmpty() } ?: return null
        }
        return if (reusableForRequest(repository,type,videoId,season,episode,identity,streams)) streams else null
    }

    /**
     * The stream list for this target: a completed prefetch, a join onto one in
     * flight, or the live repository flow. Drop-in for the repository call.
     */
    fun streamsFor(
        repository: StreamRepository,
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        forceRefresh: Boolean = false,
        priorityBingeGroup: String? = null,
        preferredPluginOnly: Boolean = false,
        continuePluginOnly: Boolean = false
    ): Flow<NetworkResult<List<AddonStreams>>> {
        // A user refresh must bypass BOTH caches -- this
        // prefetch layer (hit/join below) AND the repository session cache
        // (forwarded via getStreamsFromAllAddons). Skipping the hit/join here
        // means a refresh always reaches a live scrape rather than replaying a
        // warmed or in-flight prefetch.
        // A search narrowed to the playing plugin is not what the prefetch warmed, so it goes live too.
        if (forceRefresh || preferredPluginOnly || continuePluginOnly) {
            return repository.getStreamsFromAllAddons(
                type, videoId, season, episode,
                forceRefresh = forceRefresh,
                priorityBingeGroup = priorityBingeGroup,
                preferredPluginOnly = preferredPluginOnly,
                continuePluginOnly = continuePluginOnly
            )
        }
        val requestedProfile = profileReader()
        val key = keyOf(type, videoId, season, episode)
        var hit: List<AddonStreams>? = null
        var join: Deferred<List<AddonStreams>>? = null
        synchronized(lock) {
            hit = freshLocked(key)
            if (policyIdentityCurrent() && hit == null && inFlightKey == key) {
                val running = inFlightJob
                if (running != null && running.isActive) join = running
            }
        }

        val hitData = hit
        if (hitData != null) {
            Log.i(TAG, "PREFETCH hit groups=${hitData.size}")
            return flow {
                if (!reusableForRequest(repository, type, videoId, season, episode, requestedProfile, hitData)) {
                    emitAll(repository.getStreamsFromAllAddons(type, videoId, season, episode, priorityBingeGroup = priorityBingeGroup))
                    return@flow
                }
                emit(NetworkResult.Loading)
                emit(NetworkResult.Success(hitData))
            }
        }

        val joinJob = join
        if (joinJob != null) {
            Log.i(TAG, "PREFETCH join")
            return flow {
                emit(NetworkResult.Loading)
                val joined = try {
                    withTimeoutOrNull(JOIN_TIMEOUT_MS) { joinJob.await() }
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null // OFF/navigation cancelled the speculative job; Play still searches.
                } catch (e: Exception) {
                    null
                }
                if (joined != null && joined.isNotEmpty() &&
                    reusableForRequest(repository, type, videoId, season, episode, requestedProfile, joined)
                ) {
                    emit(NetworkResult.Success(joined))
                } else {
                    Log.i(TAG, "PREFETCH join empty; falling back to live scrape")
                    emitAll(repository.getStreamsFromAllAddons(type, videoId, season, episode, priorityBingeGroup = priorityBingeGroup))
                }
            }
        }

        Log.i(TAG, "PREFETCH miss")
        return repository.getStreamsFromAllAddons(type, videoId, season, episode, priorityBingeGroup = priorityBingeGroup)
    }

    private suspend fun reusableForRequest(
        repository: StreamRepository, type: String, videoId: String, season: Int?, episode: Int?,
        identity: Pair<Int?, Long>, groups: List<AddonStreams>
    ): Boolean {
        val key = keyOf(type, videoId, season, episode)
        fun admittedToken() = synchronized(lock) {
            if (profileReader() != identity || freshLocked(key) !== groups) null
            else completed[key]?.takeIf { it.playbackComplete && !it.capHit }?.configuration
        }
        val expected = admittedToken() ?: return false
        return configurationToken(repository,type,videoId,season,episode) == expected &&
            reuseAllowed(repository, type, videoId, season, episode, groups) &&
            configurationToken(repository,type,videoId,season,episode) == expected && admittedToken() == expected
    }

    private suspend fun configurationToken(repository: StreamRepository, type: String, videoId: String,
                                           season: Int?, episode: Int?): String? = try {
        withTimeoutOrNull(RANK_TIMEOUT_MS) { repository.prefetchConfigurationToken(type,videoId,season,episode) }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }

    private suspend fun reuseAllowed(
        repository: StreamRepository, type: String, videoId: String,
        season: Int?, episode: Int?, groups: List<AddonStreams>
    ): Boolean = try {
        withTimeoutOrNull(RANK_TIMEOUT_MS) { repository.canReusePrefetch(type, videoId, season, episode, groups) } ?: false
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}
