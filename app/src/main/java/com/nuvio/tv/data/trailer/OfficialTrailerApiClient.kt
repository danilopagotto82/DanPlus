package com.nuvio.tv.data.trailer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Supplied by the authorized project adapter. It accepts only typed official requests,
 * maps them to https://youtube.googleapis.com, cancels I/O with its coroutine and
 * rejects redirects. */
internal fun interface OfficialTrailerApiClient {
    suspend fun execute(request: OfficialTrailerDiscovery.Request): String?
}

internal const val OFFICIAL_TRAILER_DETAILS_ENABLED = true

/** A valid videos.list response proves API connectivity only; never proves playback. */
internal fun officialTrailerConnectionAccepted(body: String): Boolean = body.length <= 512 * 1024 &&
    runCatching {
        val root = com.google.gson.JsonParser.parseString(body).asJsonObject
        !root.has("error") && root.get("kind")?.asString == "youtube#videoListResponse" &&
            root.get("items")?.isJsonArray == true
    }.getOrDefault(false)

internal class OfficialTrailerAccess(
    val profileId: String,
    val profileRevision: Long,
    val expiresAtElapsedMs: Long,
    approvedChannels: Set<String>,
    val textSearchAllowed: Boolean,
    private val client: OfficialTrailerApiClient,
    val generalConsent: Boolean = false
) {
    val channels = approvedChannels.toSet()
    private data class CacheKey(val work: OfficialTrailerDiscovery.Work, val query: OfficialTrailerDiscovery.Query,
        val allTrailerVariants: Boolean)
    private data class CacheValue(val at: Long, val candidates: List<OfficialTrailerDiscovery.Candidate>)
    private val cache = linkedMapOf<CacheKey, CacheValue>()
    private val searchMutex = Mutex()

    /** Memory-only cache is scoped to the authorized credential/profile lease. */
    suspend fun searchGeneral(work: OfficialTrailerDiscovery.Work, query: OfficialTrailerDiscovery.Query,
        authorized: () -> Boolean, reserve: suspend (OfficialTrailerDiscovery.Request) -> Boolean,
        collectAllTrailerVariants: Boolean = false
    ): List<OfficialTrailerDiscovery.Candidate>? = searchMutex.withLock {
        currentCoroutineContext().ensureActive()
        if (!textSearchAllowed || !authorized()) return@withLock null
        val fullCatalog = collectAllTrailerVariants && query == OfficialTrailerDiscovery.Query.TRAILER
        val key = CacheKey(work, query, fullCatalog)
        val now = System.nanoTime() / 1_000_000L
        fun fresh(key: CacheKey) = cache[key]?.takeIf {
            val ttl = if (it.candidates.isEmpty()) 120_000L else 600_000L
            now - it.at in 0L until ttl
        }
        // A completed broad catalog may satisfy the button, but a short button search cannot satisfy the catalog.
        val cached = fresh(key) ?: if (!fullCatalog && query == OfficialTrailerDiscovery.Query.TRAILER)
            fresh(CacheKey(work, query, true)) else null
        if (cached != null) return@withLock cached.candidates.take(if (fullCatalog) 30 else 10).takeIf { authorized() }
        var complete = true
        val found = OfficialTrailerDiscovery.discoverGeneral(work, query, channels, authorized, reserve,
            collectAllTrailerVariants = fullCatalog, onIncomplete = { complete = false }) {
            execute(it, authorized)
        } ?: return@withLock null
        if (!authorized()) return@withLock null
        if (complete) {
            cache[key] = CacheValue(System.nanoTime() / 1_000_000L, found.toList())
            while (cache.size > 24) cache.remove(cache.keys.first())
        }
        found.takeIf { authorized() }
    }

    fun admits(owner: OfficialTrailerUiOwner, elapsedMs: Long): Boolean =
        owner.itemId.isNotBlank() && owner.itemType in setOf("movie", "tv", "series") &&
            profileId == owner.profileId && profileRevision == owner.profileRevision &&
            elapsedMs in 0 until expiresAtElapsedMs

    suspend fun execute(request: OfficialTrailerDiscovery.Request, authorized: () -> Boolean): String? {
        currentCoroutineContext().ensureActive()
        if (!authorized()) return null
        val body = client.execute(request)
        currentCoroutineContext().ensureActive()
        return body?.takeIf { authorized() && it.length <= 512 * 1024 }
    }
}
