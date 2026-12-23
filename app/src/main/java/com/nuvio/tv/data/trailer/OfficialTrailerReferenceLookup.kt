package com.nuvio.tv.data.trailer

import com.nuvio.tv.core.tmdb.TmdbService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Existing references stay scoped to the selected title and are validated with videos.list. */
internal suspend fun lookupOfficialTrailerReference(
    work: OfficialTrailerDiscovery.Work,
    existing: suspend () -> OfficialTrailerKnownReferences,
    approvedChannels: Set<String>,
    authorized: () -> Boolean,
    reserve: suspend (OfficialTrailerDiscovery.Request) -> Boolean,
    execute: suspend (OfficialTrailerDiscovery.Request) -> String?,
    allowTextSearch: Boolean
): OfficialTrailerDiscovery.Candidate? {
    if (!authorized()) return null
    return try {
        val known = existing()
        currentCoroutineContext().ensureActive()
        if (!authorized()) return null
        val refs = known.references.distinctBy { it.id }
        // Batching beyond this bound requires a separate quota and pagination decision.
        val batch = refs.take(OfficialTrailerDiscovery.MAX_VIDEO_DETAILS)
        var fallback: OfficialTrailerDiscovery.Candidate? = null
        if (batch.isNotEmpty()) {
            val request = OfficialTrailerDiscovery.details(batch.map { it.id }) ?: return null
            if (!reserve(request) || !authorized()) return null
            val body = execute(request) ?: return null
            currentCoroutineContext().ensureActive()
            if (!authorized()) return null
            val eligible = OfficialTrailerDiscovery.candidates(
                body, work, batch.map { it.id }.toSet(), approvedChannels, batch
            ) ?: return null
            eligible.firstOrNull { candidate ->
                candidate.language == OfficialTrailerDiscovery.Language.BR_AUDIO_METADATA
            }?.let { return it }
            fallback = eligible.firstOrNull()
        }
        if (!authorized()) return null
        if (!known.complete || refs.size > batch.size || !allowTextSearch) return fallback
        val searched = OfficialTrailerDiscovery.discoverExcluding(work, approvedChannels, authorized,
            reserve, batch.mapTo(hashSetOf()) { it.id }, execute).orEmpty()
        // PT-BR locale and a title containing "legendado" are not track proof.
        // Stable ties retain the reference from TMDB before textual results.
        (listOfNotNull(fallback) + searched).minByOrNull { it.language.ordinal }
            ?.takeIf { authorized() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

/** The automatic trailer routes must finish the TMDB Brazilian-reference check before
 * spending textual YouTube search quota. A valid locale is source priority, not audio-track proof. */
internal suspend fun brazilianFirstTrailerCatalog(
    work: OfficialTrailerDiscovery.Work,
    existing: suspend () -> OfficialTrailerKnownReferences,
    approvedChannels: Set<String>,
    authorized: () -> Boolean,
    reserve: suspend (OfficialTrailerDiscovery.Request) -> Boolean,
    execute: suspend (OfficialTrailerDiscovery.Request) -> String?,
    fallbackSearch: suspend () -> List<OfficialTrailerDiscovery.Candidate>?
): List<OfficialTrailerDiscovery.Candidate>? {
    if (!authorized()) return null
    return try {
        val known = existing()
        currentCoroutineContext().ensureActive()
        if (!authorized()) return null
        val brazilian = known.references.filter { it.brazilianLocale }.distinctBy { it.id }
        val batch = brazilian.take(OfficialTrailerDiscovery.MAX_VIDEO_DETAILS)
        if (batch.isNotEmpty()) {
            val request = OfficialTrailerDiscovery.details(batch.map { it.id }) ?: return null
            if (!reserve(request) || !authorized()) return null
            val body = execute(request) ?: return null
            currentCoroutineContext().ensureActive()
            if (!authorized()) return null
            val candidates = OfficialTrailerDiscovery.candidates(body, work, batch.map { it.id }.toSet(),
                approvedChannels, batch, query = OfficialTrailerDiscovery.Query.TRAILER) ?: return null
            if (candidates.isNotEmpty()) return candidates
        }
        // Unknown, truncated, denied or malformed is NOT evidence of absence.
        if (!known.complete || brazilian.size > batch.size || !authorized()) return null
        fallbackSearch()?.takeIf { authorized() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

/** Explicit catalog: validate available TMDB references, independently of YouTube textual search. */
internal suspend fun resolveTmdbCatalogReferences(
    work: OfficialTrailerDiscovery.Work,
    known: OfficialTrailerKnownReferences,
    approvedChannels: Set<String>,
    authorized: () -> Boolean,
    reserve: suspend (OfficialTrailerDiscovery.Request) -> Boolean,
    execute: suspend (OfficialTrailerDiscovery.Request) -> String?
): List<Pair<OfficialTrailerDiscovery.Reference, OfficialTrailerDiscovery.Candidate>>? {
    if (!authorized()) return null
    val refs = known.references.sortedByDescending { it.brazilianLocale }.distinctBy { it.id }
        .take(OfficialTrailerDiscovery.MAX_VIDEO_DETAILS)
    if (refs.isEmpty()) return emptyList< Pair<OfficialTrailerDiscovery.Reference, OfficialTrailerDiscovery.Candidate> >()
        .takeIf { known.complete && authorized() }
    val request = OfficialTrailerDiscovery.details(refs.map { it.id }) ?: return null
    if (!reserve(request) || !authorized()) return null
    val body = execute(request) ?: return null
    currentCoroutineContext().ensureActive()
    if (!authorized()) return null
    val candidates = OfficialTrailerDiscovery.candidates(body, work, refs.map { it.id }.toSet(),
        approvedChannels, refs, query = OfficialTrailerDiscovery.Query.TRAILER) ?: return null
    val byId = refs.associateBy { it.id }
    return candidates.mapNotNull { candidate -> byId[candidate.id]?.let { it to candidate } }
        .takeIf { authorized() }
}

internal data class OfficialTrailerKnownReferences(
    val references: List<OfficialTrailerDiscovery.Reference>,
    val complete: Boolean
)

internal suspend fun officialTrailerKnownReferences(
    trailerService: TrailerService,
    tmdbService: TmdbService,
    itemId: String,
    apiType: String,
    imdbId: String?,
    references: List<OfficialTrailerDiscovery.Reference>,
    authorized: () -> Boolean
): OfficialTrailerKnownReferences {
    val tmdb = tmdbService.ensureTmdbId(itemId, apiType, fallbackImdbId = imdbId)?.toIntOrNull()
    currentCoroutineContext().ensureActive()
    val known = tmdb?.takeIf { authorized() }?.let {
        trailerService.officialTmdbReferences(it, apiType, authorized)
    }
    return OfficialTrailerKnownReferences(known?.references.orEmpty() + references, known?.complete == true)
}
