package com.nuvio.tv.core.debrid

import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.local.CinemaCacheOwner
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.core.health.AddonHealthStore
import com.nuvio.tv.core.health.HealthOutcome
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.domain.model.StreamDebridCacheState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DirectDebridResolver @Inject constructor(
    private val dataStore: DebridSettingsDataStore,
    private val torboxResolver: TorboxDirectDebridResolver,
    private val realDebridResolver: RealDebridDirectDebridResolver,
    private val allDebridResolver: AllDebridDirectDebridResolver,
    private val premiumizeResolver: PremiumizeDirectDebridResolver,
    private val localDebridService: LocalDebridService,
    private val healthStore: AddonHealthStore,
    private val thumbnailCopies: ThumbnailCopyAdded,
    private val linkStore: ResolvedLinkStore,
    private val accounts: DebridAccounts,
    private val torboxCopies: ThumbnailCopyDebrid
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val resolvedCache = mutableMapOf<String, CachedDirectDebridResolve>()
    private class InFlightResolve(val deferred: Deferred<DirectDebridResolveResult>, var waiters: Int = 0)
    private val inFlightResolves = mutableMapOf<String, InFlightResolve>()

    /**
     * [mayAddToAccount] false keeps Real-Debrid, AllDebrid and TorBox to titles already in the account. Premiumize
     * adds nothing to the account either way. Only a lookup that may add claims a TorBox thumbnail copy of the same
     * title for playback.
     */
    suspend fun resolve(
        stream: Stream,
        season: Int?,
        episode: Int?,
        mayAddToAccount: Boolean = true
    ): DirectDebridResolveResult {
        if (mayAddToAccount) thumbnailCopies.claimAndWait(stream.getEffectiveInfoHash())
        val t0 = android.os.SystemClock.elapsedRealtime()
        val result = resolveInternal(stream, season, episode, mayAddToAccount)
        recordResolverHealth(stream, result, android.os.SystemClock.elapsedRealtime() - t0)
        return result
    }

    private suspend fun resolveInternal(
        stream: Stream,
        season: Int?,
        episode: Int?,
        mayAddToAccount: Boolean
    ): DirectDebridResolveResult {
        // One immutable credential snapshot for the key, list check and provider request.
        val owner = dataStore.captureCinemaCacheOwner()
        val settings = dataStore.settings.first()
        if (owner != null && (!dataStore.cinemaCacheOwnerCurrent(owner) ||
                dataStore.settingsForProfile(owner.profileId).first() != settings ||
                !dataStore.cinemaCacheOwnerCurrent(owner))) return DirectDebridResolveResult.Stale
        if (!shouldResolveToPlayableStream(stream, settings)) {
            return DirectDebridResolveResult.Stale
        }
        val cacheKey = stream.directDebridResolveCacheKey(season, episode, settings)
        if (cacheKey == null) {
            return resolveUncached(stream, season, episode, mayAddToAccount, settings)
                .takeIf { dataStore.settings.first() == settings } ?: DirectDebridResolveResult.Stale
        }
        getCachedResult(cacheKey)?.let {
            return if (dataStore.settings.first() == settings) it else DirectDebridResolveResult.Stale
        }
        linkStore.get(cacheKey)?.let { stored ->
            if (dataStore.settings.first() != settings) return DirectDebridResolveResult.Stale
            mutex.withLock {
                resolvedCache[cacheKey] = CachedDirectDebridResolve(stored.result, stored.savedAtMs)
            }
            return stored.result
        }

        val flightKey = if (mayAddToAccount) cacheKey else "$cacheKey|account"
        val flight = mutex.withLock {
            getCachedResultLocked(cacheKey)?.let { cached ->
                return if (dataStore.settings.first() == settings) cached else DirectDebridResolveResult.Stale
            }
            inFlightResolves.getOrPut(flightKey) {
                InFlightResolve(scope.async(start = CoroutineStart.LAZY) {
                    val result = resolveUncached(stream, season, episode, mayAddToAccount, settings)
                    if (result is DirectDebridResolveResult.Success) {
                        val origin = owner?.takeIf { dataStore.cinemaCacheOwnerCurrent(it) &&
                            dataStore.settingsForProfile(it.profileId).first() == settings &&
                            dataStore.settings.first() == settings && dataStore.cinemaCacheOwnerCurrent(it) }
                        mutex.withLock {
                            resolvedCache[cacheKey] = CachedDirectDebridResolve(
                                result = result,
                                cachedAtMs = System.currentTimeMillis(),
                                cinemaOwner = origin
                            )
                        }
                        linkStore.put(cacheKey, result)
                    }
                    result
                })
            }.also { it.waiters++ }
        }
        return try {
            val result = flight.deferred.await()
            if (dataStore.settings.first() == settings &&
                (owner == null || dataStore.cinemaCacheOwnerCurrent(owner))) result else DirectDebridResolveResult.Stale
        } finally {
            // Playback cancellation releases its claim even if the mutex is contended.
            withContext(NonCancellable) {
                mutex.withLock {
                    if (--flight.waiters == 0) {
                        inFlightResolves.remove(flightKey)
                        flight.deferred.cancel()
                    }
                }
            }
        }
    }

    suspend fun cachedPlayableStream(stream: Stream, season: Int?, episode: Int?): Stream? {
        val settings = dataStore.settings.first()
        if (!shouldResolveToPlayableStream(stream, settings)) return null
        val cacheKey = stream.directDebridResolveCacheKey(season, episode, settings) ?: return null
        val result = getCachedResult(cacheKey) ?: return null
        return if (dataStore.settings.first() == settings) stream.withResolvedDebridUrl(result) else null
    }

    /** Local memory only; uses explicit owner settings, never requests a provider. */
    internal suspend fun cachedCinemaPlayableStream(stream: Stream, season: Int?, episode: Int?, profileId: Int,
        stillCurrent: () -> Boolean): Stream? {
        if (profileId < 1 || !stillCurrent() || !stream.isDirectDebrid() || stream.getStreamUrl() != null ||
            stream.debridCacheStatus?.state?.let { it != StreamDebridCacheState.CACHED } == true) return null
        val resolve = stream.clientResolve ?: return null
        val provider = DebridProviders.byId(resolve.service)?.id ?: return null
        if (stream.debridCacheStatus?.let { DebridProviders.byId(it.providerId)?.id != provider } == true) return null
        val hash = resolve.infoHash?.lowercase(java.util.Locale.ROOT)?.takeIf {
            it.length in setOf(40, 64) && it.all { c -> c in '0'..'9' || c in 'a'..'f' }
        } ?: return null
        val index = resolve.fileIdx?.takeIf { it >= 0 } ?: return null
        if (!hash.equals(stream.getEffectiveInfoHash(), ignoreCase = true) || stream.getEffectiveFileIdx() != index ||
            !com.nuvio.tv.ui.screens.player.SourceFailoverSelection.isAutoFailoverPlayable(stream, season, episode)) return null
        val owner = dataStore.captureCinemaCacheOwner()?.takeIf { it.profileId == profileId } ?: return null
        val settings = dataStore.settingsForProfile(profileId).first()
        if (!stillCurrent() || !dataStore.cinemaCacheOwnerCurrent(owner) || dataStore.settings.first() != settings) return null
        val key = stream.directDebridResolveCacheKey(season, episode, settings) ?: return null
        val cached = mutex.withLock {
            if (resolvedCache[key]?.cinemaOwner == owner) getCachedResultLocked(key) else null
        } ?: return null
        if (!stillCurrent() || dataStore.settingsForProfile(profileId).first() != settings ||
            dataStore.settings.first() != settings || !dataStore.cinemaCacheOwnerCurrent(owner) || !stillCurrent()) return null
        return stream.withResolvedDebridUrl(cached).takeIf { com.nuvio.tv.core.player.cinemaRuntimeReady(it, season, episode) }
    }

    suspend fun resolveToPlayableStream(
        stream: Stream,
        season: Int?,
        episode: Int?,
        mayAddToAccount: Boolean = true
    ): DirectDebridPlayableResult {
        if (!shouldResolveToPlayableStream(stream)) {
            return DirectDebridPlayableResult.Success(stream)
        }
        return when (val result = resolve(stream, season, episode, mayAddToAccount)) {
            is DirectDebridResolveResult.Success -> DirectDebridPlayableResult.Success(stream.withResolvedDebridUrl(result))
            DirectDebridResolveResult.MissingApiKey -> DirectDebridPlayableResult.MissingApiKey
            DirectDebridResolveResult.NotCached -> DirectDebridPlayableResult.NotCached
            DirectDebridResolveResult.Stale, is DirectDebridResolveResult.Busy -> DirectDebridPlayableResult.Stale
            DirectDebridResolveResult.Error -> DirectDebridPlayableResult.Error
        }
    }

    suspend fun shouldResolveToPlayableStream(stream: Stream): Boolean =
        shouldResolveToPlayableStream(stream, dataStore.settings.first())

    private fun shouldResolveToPlayableStream(stream: Stream, settings: com.nuvio.tv.domain.model.DebridSettings): Boolean {
        if (!settings.canResolvePlayableLinks) return false
        if (stream.needsLocalDebridResolve()) {
            return DebridProviders.plainTorrentServices(settings).isNotEmpty()
        }
        if (!stream.isDirectDebrid() || stream.getStreamUrl() != null) return false
        val providerId = DebridProviders.byId(stream.clientResolve?.service)?.id ?: return false
        return DebridProviders.isVisible(providerId) && settings.apiKeyFor(providerId).isNotBlank()
    }

    private suspend fun getCachedResult(cacheKey: String): DirectDebridResolveResult.Success? =
        mutex.withLock { getCachedResultLocked(cacheKey) }

    private fun getCachedResultLocked(cacheKey: String): DirectDebridResolveResult.Success? {
        val cached = resolvedCache[cacheKey] ?: return null
        val age = System.currentTimeMillis() - cached.cachedAtMs
        return if (age in 0..DIRECT_DEBRID_RESOLVE_CACHE_TTL_MS) {
            cached.result
        } else {
            resolvedCache.remove(cacheKey)
            null
        }
    }

    private fun recordResolverHealth(
        stream: Stream,
        result: DirectDebridResolveResult,
        latencyMs: Long
    ) {
        val providerId = DebridProviders.byId(stream.clientResolve?.service)?.id ?: return
        val outcome = when (result) {
            is DirectDebridResolveResult.Success -> HealthOutcome.SUCCESS
            DirectDebridResolveResult.NotCached -> HealthOutcome.EMPTY
            DirectDebridResolveResult.Error -> HealthOutcome.FAILURE
            else -> return
        }
        scope.launch {
            healthStore.record(AddonHealthStore.resolverKey(providerId), outcome, latencyMs)
        }
    }

    private suspend fun resolveUncached(
        stream: Stream,
        season: Int?,
        episode: Int?,
        mayAddToAccount: Boolean,
        settings: com.nuvio.tv.domain.model.DebridSettings
    ): DirectDebridResolveResult {
        if (stream.needsLocalDebridResolve()) {
            return resolveLocalTorrentStream(stream, season, episode, mayAddToAccount, settings)
        }
        return resolveWithProvider(stream.clientResolve?.service, stream, season, episode, mayAddToAccount, settings)
    }

    private suspend fun resolveWithProvider(
        service: String?,
        stream: Stream,
        season: Int?,
        episode: Int?,
        mayAddToAccount: Boolean,
        settings: com.nuvio.tv.domain.model.DebridSettings
    ): DirectDebridResolveResult =
        when (DebridProviders.byId(service)?.id) {
            DebridProviders.TORBOX_ID ->
                if (mayAddToAccount || torboxCopies.inTorboxList(stream, settings) == true) {
                    torboxResolver.resolve(stream, season, episode, settings.torboxApiKey)
                } else {
                    DirectDebridResolveResult.NotCached
                }
            DebridProviders.PREMIUMIZE_ID -> premiumizeResolver.resolve(stream, season, episode, settings.premiumizeApiKey)
            DebridProviders.REAL_DEBRID_ID -> realDebridResolver.resolve(stream, season, episode, mayAddToAccount, settings.realDebridApiKey)
            DebridProviders.ALL_DEBRID_ID -> allDebridResolver.resolve(stream, season, episode, mayAddToAccount, settings.allDebridApiKey)
            else -> DirectDebridResolveResult.Error
        }

    /**
     * Gets the link for [stream] only when the title is already in the Real-Debrid or AllDebrid account, so
     * nothing new is added. Other services are left alone.
     */
    suspend fun prepareFromAccount(stream: Stream, season: Int?, episode: Int?): Boolean {
        if (!shouldResolveToPlayableStream(stream)) return false
        if (!DebridAccounts.supportsAccountList(resolverProviderId(stream))) return false
        return resolve(stream, season, episode, mayAddToAccount = false) is DirectDebridResolveResult.Success
    }

    private suspend fun resolverProviderId(stream: Stream): String? =
        if (stream.needsLocalDebridResolve()) {
            plainTorrentCredential(dataStore.settings.first(), stream)?.provider?.id
        } else {
            DebridProviders.byId(stream.clientResolve?.service)?.id
        }

    fun warmUp() {
        accounts.warmUp()
    }

    private suspend fun Stream.directDebridResolveCacheKey(season: Int?, episode: Int?,
        scopedSettings: com.nuvio.tv.domain.model.DebridSettings? = null): String? {
        if (needsLocalDebridResolve()) {
            val settings = scopedSettings ?: dataStore.settings.first()
            val account = plainTorrentCredential(settings, this) ?: return null
            val apiKey = account.apiKey.trim().takeIf { it.isNotBlank() } ?: return null
            val identity = getEffectiveInfoHash() ?: torrentMagnetUri() ?: behaviorHints?.filename ?: return null
            return listOf(
                account.provider.id,
                apiKey.stableFingerprint(),
                identity.trim().lowercase(),
                getEffectiveFileIdx()?.toString().orEmpty(),
                behaviorHints?.filename.orEmpty().trim().lowercase(),
                season?.toString().orEmpty(),
                episode?.toString().orEmpty()
            ).let(::directDebridCacheIdentity)
        }
        val resolve = clientResolve ?: return null
        val providerId = DebridProviders.byId(resolve.service)?.id ?: return null
        val settings = scopedSettings ?: dataStore.settings.first()
        if (!settings.canResolvePlayableLinks || !DebridProviders.isVisible(providerId)) return null
        val apiKey = settings.apiKeyFor(providerId).trim().takeIf { it.isNotBlank() } ?: return null
        val identity = resolve.infoHash
            ?: resolve.magnetUri
            ?: resolve.torrentName
            ?: resolve.filename
            ?: return null

        return listOf(
            providerId,
            apiKey.stableFingerprint(),
            identity.trim().lowercase(),
            resolve.fileIdx?.toString().orEmpty(),
            (resolve.filename ?: behaviorHints?.filename).orEmpty().trim().lowercase(),
            (season ?: resolve.season)?.toString().orEmpty(),
            (episode ?: resolve.episode)?.toString().orEmpty()
        ).let(::directDebridCacheIdentity)
    }

    private suspend fun resolveLocalTorrentStream(
        stream: Stream,
        season: Int?,
        episode: Int?,
        mayAddToAccount: Boolean,
        settings: com.nuvio.tv.domain.model.DebridSettings
    ): DirectDebridResolveResult {
        val services = DebridProviders.plainTorrentServices(settings)
        if (services.isEmpty()) return DirectDebridResolveResult.MissingApiKey
        val hash = stream.getEffectiveInfoHash()?.trim()?.lowercase()
        if (stream.debridCacheStatus?.state == StreamDebridCacheState.NOT_CACHED) {
            return DirectDebridResolveResult.NotCached
        }
        val account = plainTorrentCredential(settings, stream)
            ?: firstAccountWithCopy(services, hash)
            ?: return DirectDebridResolveResult.NotCached

        val magnet = DebridMagnetBuilder.fromStream(stream)
            ?: return DirectDebridResolveResult.Stale
        val resolveStream = stream.copy(
            clientResolve = StreamClientResolve(
                type = "torrent",
                infoHash = stream.getEffectiveInfoHash(),
                fileIdx = stream.getEffectiveFileIdx(),
                magnetUri = magnet,
                sources = stream.sources,
                torrentName = null,
                filename = stream.behaviorHints?.filename,
                mediaType = null,
                mediaId = null,
                mediaOnlyId = null,
                title = stream.title ?: stream.name,
                season = season,
                episode = episode,
                service = account.provider.id,
                serviceIndex = null,
                serviceExtension = null,
                isCached = stream.debridCacheStatus?.state == StreamDebridCacheState.CACHED,
                stream = null
            )
        )

        return resolveWithProvider(account.provider.id, resolveStream, season, episode, mayAddToAccount, settings)
    }

    /**
     * The account a plain torrent goes to: the one the list marked it cached on, or, when nothing was marked,
     * the preferred account if it cannot be asked; null when the accounts still have to be asked.
     */
    private fun plainTorrentCredential(
        settings: com.nuvio.tv.domain.model.DebridSettings,
        stream: Stream
    ): DebridServiceCredential? {
        val services = DebridProviders.plainTorrentServices(settings)
        val status = stream.debridCacheStatus
        if (status?.state == StreamDebridCacheState.CACHED) {
            services.firstOrNull { it.provider.id == DebridProviders.byId(status.providerId)?.id }?.let { return it }
        }
        return services.firstOrNull()?.takeIf { services.size == 1 }
    }

    /** The first account, in the preferred order, that has [hash] cached; the first one when none can say. */
    private suspend fun firstAccountWithCopy(
        services: List<DebridServiceCredential>,
        hash: String?
    ): DebridServiceCredential? {
        if (hash.isNullOrBlank()) return services.firstOrNull()
        var unknown: DebridServiceCredential? = null
        for (account in services) {
            if (!account.provider.supports(DebridProviderCapability.LocalTorrentCacheCheck)) return account
            when (localDebridService.isCached(account, hash)) {
                true -> return account
                null -> if (unknown == null) unknown = account
                false -> Unit
            }
        }
        return unknown
    }
}

private const val DIRECT_DEBRID_RESOLVE_CACHE_TTL_MS = 15L * 60L * 1000L

private data class CachedDirectDebridResolve(
    val result: DirectDebridResolveResult.Success,
    val cachedAtMs: Long,
    val cinemaOwner: CinemaCacheOwner? = null
)

sealed class DirectDebridPlayableResult {
    data class Success(val stream: Stream) : DirectDebridPlayableResult()
    data object MissingApiKey : DirectDebridPlayableResult()
    data object NotCached : DirectDebridPlayableResult()
    data object Stale : DirectDebridPlayableResult()
    data object Error : DirectDebridPlayableResult()
}

/** Field boundaries remain unambiguous even when a provider supplies separators in names or magnets. */
internal fun directDebridCacheIdentity(fields: List<String>): String =
    "key4:" + fields.joinToString("") { "${it.length}:$it" }.stableFingerprint()

// Versioned cryptographic identity; old weak-fingerprint cache entries are deliberately not reused.
private fun String.stableFingerprint(): String =
    "v2:" + java.security.MessageDigest.getInstance("SHA-256")
        .digest(toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) }

private fun Stream.withResolvedDebridUrl(result: DirectDebridResolveResult.Success): Stream =
    copy(
        url = result.url,
        externalUrl = null,
        behaviorHints = behaviorHints.mergeResolvedDebridHints(result)
    )

private fun StreamBehaviorHints?.mergeResolvedDebridHints(
    result: DirectDebridResolveResult.Success
): StreamBehaviorHints {
    val current = this
    if (current != null) {
        return current.copy(
            filename = result.filename ?: current.filename,
            videoSize = result.videoSize ?: current.videoSize
        )
    }
    return StreamBehaviorHints(
        notWebReady = null,
        bingeGroup = null,
        countryWhitelist = null,
        proxyHeaders = null,
        filename = result.filename,
        videoSize = result.videoSize
    )
}
