package com.nuvio.tv.ui.screens.search

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.ratinglimit.RatingLimit
import com.nuvio.tv.core.ratinglimit.RatingLimitGate
import com.nuvio.tv.core.scout.profileHistoryOwner
import com.nuvio.tv.core.tmdb.TmdbCollectionSourceResolver
import com.nuvio.tv.core.tmdb.TmdbEntityMediaType
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.TmdbCollectionSource
import com.nuvio.tv.domain.model.TmdbCollectionSourceType
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

// Release only after integration and physical TV/profile gates.
internal const val UNIVERSAL_SEARCH_HOMOLOGATED = true

enum class NativeSearchScope { MOVIES, SERIES, PEOPLE, COLLECTIONS }

data class NativeSearchProfile(
    val id: Int, val revision: Long, val limit: RatingLimit?,
    val generation: Long = 0L, val stableId: String? = null
)

sealed interface NativeSearchHit {
    val key: String
    val label: String

    data class Title(val item: MetaPreview) : NativeSearchHit {
        override val key get() = "${item.apiType}|${item.id}"
        override val label get() = item.name
    }
    data class Person(val id: Int, override val label: String, val preferCrew: Boolean, val photo: String? = null) : NativeSearchHit {
        override val key get() = "person|$id"
    }
    data class Collection(val id: Int, override val label: String, val poster: String? = null, val backdrop: String? = null) : NativeSearchHit {
        override val key get() = "collection|$id"
    }
}

data class NativeSearchPage(val items: List<NativeSearchHit>, val hasMore: Boolean)

data class NativeSearchState(
    val scope: NativeSearchScope = NativeSearchScope.MOVIES,
    val query: String = "",
    val profile: NativeSearchProfile? = null,
    val items: List<NativeSearchHit> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val blocked: Boolean = false,
    val openedCollection: NativeSearchHit.Collection? = null,
    val collectionItems: List<NativeSearchHit.Title> = emptyList()
)

internal data class NativeSearchFocus(
    val query: String, val profile: NativeSearchProfile, val scope: NativeSearchScope,
    val collectionId: Int?, val hitKey: String
) {
    fun matches(state: NativeSearchState): Boolean = state.query == query && state.profile == profile &&
        state.scope == scope && state.openedCollection?.id == collectionId
}

/** Profile boundary for the existing TMDB services. Not a second search engine. */
class NativeSearchAccess @Inject constructor(
    private val profiles: ProfileManager,
    private val ratings: RatingLimitGate,
    private val metadata: TmdbMetadataService,
    private val collections: TmdbCollectionSourceResolver
) {
    val enabled: Boolean get() = UNIVERSAL_SEARCH_HOMOLOGATED

    val changes: Flow<Unit> get() = combine(
        profiles.activeProfileId, profiles.activeProfileReady,
        profiles.profileSelectionRevision, profiles.profiles, ratings.limits
    ) { _, _, _, _, _ -> Unit }.combine(profiles.profileHistoryGenerationChanges) { _, _ -> Unit }

    private fun readOwner() = profileHistoryOwner(
        profiles.activeProfileId.value,
        profiles.profileSelectionRevision.value,
        profiles.profileHistoryGenerationChanges.value,
        profiles.activeProfileReady.value,
        profiles.profiles.value.map { it.id to it.serverProfileId }
    )

    fun snapshot(): NativeSearchProfile? {
        val owner = readOwner() ?: return null
        val limit = ratings.limitFor(owner.id)
        if (readOwner() != owner || ratings.limitFor(owner.id) != limit || readOwner() != owner) return null
        return NativeSearchProfile(owner.id, owner.revision, limit, owner.generation, owner.stableId)
    }

    fun allowed(profile: NativeSearchProfile, scope: NativeSearchScope): Boolean =
        profile.limit == null || scope == NativeSearchScope.MOVIES || scope == NativeSearchScope.SERIES

    private fun checkCurrent(profile: NativeSearchProfile) {
        check(snapshot() == profile) { "Search profile changed" }
    }

    suspend fun page(query: String, scope: NativeSearchScope, page: Int, profile: NativeSearchProfile): NativeSearchPage {
        checkCurrent(profile)
        check(allowed(profile, scope)) { "Search scope is restricted" }
        val result = when (scope) {
            NativeSearchScope.MOVIES, NativeSearchScope.SERIES -> {
                val media = if (scope == NativeSearchScope.MOVIES) TmdbEntityMediaType.MOVIE else TmdbEntityMediaType.TV
                val result = metadata.searchTitlePage(query, media, page)
                val limit = profile.limit
                val titles = if (limit == null) result.items else ratings.keepFitting(limit, result.items) { it.id to it.apiType }
                NativeSearchPage(titles.map { NativeSearchHit.Title(it) }, result.hasMore)
            }
            NativeSearchScope.PEOPLE -> {
                val result = metadata.searchPeoplePage(query, page)
                NativeSearchPage(result.results.orEmpty().mapNotNull { person ->
                    val name = person.name ?: return@mapNotNull null
                    NativeSearchHit.Person(person.id, name, person.knownForDepartment.equals("Directing", true), person.profilePath)
                }, page < (result.totalPages ?: page))
            }
            NativeSearchScope.COLLECTIONS -> {
                val result = collections.searchCollectionsPage(query, page)
                NativeSearchPage(result.results.orEmpty().mapNotNull { collection ->
                    val name = collection.name ?: return@mapNotNull null
                    NativeSearchHit.Collection(collection.id, name, collection.posterPath, collection.backdropPath)
                }, page < (result.totalPages ?: page))
            }
        }
        checkCurrent(profile)
        return result
    }

    suspend fun collection(hit: NativeSearchHit.Collection, profile: NativeSearchProfile): List<NativeSearchHit.Title> {
        checkCurrent(profile)
        check(allowed(profile, NativeSearchScope.COLLECTIONS))
        val result = collections.resolve(TmdbCollectionSource(
            sourceType = TmdbCollectionSourceType.COLLECTION, title = hit.label, tmdbId = hit.id
        )).first { it !is NetworkResult.Loading }
        val row = (result as? NetworkResult.Success)?.data ?: error("Collection unavailable")
        checkCurrent(profile)
        return row.items.distinctBy { it.apiType to it.id }.map { NativeSearchHit.Title(it) }
    }
}

private fun nativeTmdbImage(path: String?, size: String): String? =
    path?.trim()?.takeIf { it.matches(Regex("/[A-Za-z0-9_-]+[.](jpg|jpeg|png|webp)", RegexOption.IGNORE_CASE)) }
        ?.let { "https://image.tmdb.org/t/p/$size$it" }

internal fun NativeSearchHit.previewImages(): List<String> = when (this) {
    is NativeSearchHit.Title -> listOfNotNull(item.poster?.takeIf { it.isNotBlank() })
    is NativeSearchHit.Person -> listOfNotNull(nativeTmdbImage(photo, "w185"))
    is NativeSearchHit.Collection -> listOfNotNull(nativeTmdbImage(poster, "w342"), nativeTmdbImage(backdrop, "w780"))
}.distinct()

internal fun NativeSearchHit.previewImage(): String? = previewImages().firstOrNull()
