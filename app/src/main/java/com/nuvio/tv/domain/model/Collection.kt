package com.nuvio.tv.domain.model

import androidx.compose.runtime.Immutable

@Immutable
data class CollectionCatalogSource(
    val addonId: String,
    val type: String,
    val catalogId: String,
    val genre: String? = null
)

@Immutable
sealed interface CollectionSource

/** A link to the original Scout theme, never a copy of a provider query or its results. */
@Immutable
data class ScoutThemeCollectionSource(val themeId: String) : CollectionSource {
    companion object {
        fun parse(id: String?): ScoutThemeCollectionSource? =
            id?.takeIf { it.length in 1..80 && it.none { ch -> ch.isISOControl() || ch.isWhitespace() || ch == '/' || ch == '\\' } }
                ?.let(::ScoutThemeCollectionSource)
    }
}

@Immutable
data class AddonCatalogCollectionSource(
    val addonId: String,
    val type: String,
    val catalogId: String,
    val genre: String? = null
) : CollectionSource

@Immutable
data class TmdbCollectionSource(
    val sourceType: TmdbCollectionSourceType,
    val title: String,
    val tmdbId: Int? = null,
    val mediaType: TmdbCollectionMediaType = TmdbCollectionMediaType.MOVIE,
    val sortBy: String = TmdbCollectionSort.POPULAR_DESC.value,
    val filters: TmdbCollectionFilters = TmdbCollectionFilters(),
    val ids: List<Int> = emptyList()
) : CollectionSource

@Immutable
data class TraktCollectionSource(
    val title: String,
    val traktListId: Long,
    val mediaType: TmdbCollectionMediaType = TmdbCollectionMediaType.MOVIE,
    val sortBy: String = TraktListSort.RANK.value,
    val sortHow: String = TraktSortHow.ASC.value
) : CollectionSource

enum class TmdbCollectionSourceType {
    LIST,
    COLLECTION,
    COMPANY,
    NETWORK,
    DISCOVER,
    PERSON,
    DIRECTOR
}

enum class TmdbCollectionMediaType(val value: String) {
    MOVIE("movie"),
    TV("tv")
}

enum class TmdbCollectionSort(val value: String) {
    ORIGINAL("original"),
    POPULAR_DESC("popularity.desc"),
    VOTE_AVERAGE_DESC("vote_average.desc"),
    VOTE_COUNT_DESC("vote_count.desc"),
    RELEASE_DATE_DESC("primary_release_date.desc"),
    FIRST_AIR_DATE_DESC("first_air_date.desc")
}

enum class TraktListSort(val value: String) {
    RANK("rank"),
    ADDED("added"),
    TITLE("title"),
    RELEASED("released"),
    RUNTIME("runtime"),
    POPULARITY("popularity"),
    PERCENTAGE("percentage"),
    VOTES("votes");

    companion object {
        fun normalize(value: String?): String {
            val raw = value?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.value == raw }?.value ?: RANK.value
        }
    }
}

enum class TraktSortHow(val value: String) {
    ASC("asc"),
    DESC("desc");

    companion object {
        fun normalize(value: String?): String {
            val raw = value?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.value == raw }?.value ?: ASC.value
        }
    }
}

@Immutable
data class TmdbCollectionFilters(
    val withGenres: String? = null,
    val withoutGenres: String? = null,
    val releaseDateGte: String? = null,
    val releaseDateLte: String? = null,
    val voteAverageGte: Double? = null,
    val voteAverageLte: Double? = null,
    val voteCountGte: Int? = null,
    val withOriginalLanguage: String? = null,
    val withOriginCountry: String? = null,
    val withKeywords: String? = null,
    val withoutKeywords: String? = null,
    val withCompanies: String? = null,
    val withoutCompanies: String? = null,
    val withNetworks: String? = null,
    val year: Int? = null,
    val watchRegion: String? = null,
    val withWatchProviders: String? = null,
    val withoutWatchProviders: String? = null,
    val voteCountLte: Int? = null,
    val withRuntimeLte: Int? = null,
    val withRuntimeGte: Int? = null,
    val withStatus: String? = null,
    val certificationCountry: String? = null,
    val certificationLte: String? = null,
    val withType: String? = null
)

@Immutable
data class CollectionFolder(
    val id: String,
    val title: String,
    val coverImageUrl: String? = null,
    val focusGifUrl: String? = null,
    val focusGifEnabled: Boolean = true,
    val coverEmoji: String? = null,
    val tileShape: PosterShape = PosterShape.SQUARE,
    val hideTitle: Boolean = false,
    val sources: List<CollectionSource> = emptyList(),
    val heroBackdropUrl: String? = null,
    val heroVideoUrl: String? = null,
    val titleLogoUrl: String? = null,
    val scoutMix: ScoutMixTile? = null,
    val manualTitles: List<CollectionManualTitle> = emptyList(),
    val excludedAutomaticTitles: List<CollectionTitleRef> = emptyList(),
    val watchedFilter: CollectionWatchedFilter? = null,
    val sourceWatchedFilters: Map<CollectionSourceIdentity, CollectionWatchedFilter> = emptyMap(),
    val loadedTitleOrder: CollectionLoadedOrder? = null
) {
    val catalogSources: List<CollectionCatalogSource>
        get() = sources.mapNotNull { source ->
            (source as? AddonCatalogCollectionSource)?.let {
                CollectionCatalogSource(
                    addonId = it.addonId,
                    type = it.type,
                    catalogId = it.catalogId,
                    genre = it.genre
                )
            }
        }
}

@Immutable
data class Collection(
    val id: String,
    val title: String,
    val backdropImageUrl: String? = null,
    val pinToTop: Boolean = false,
    val focusGlowEnabled: Boolean = true,
    val viewMode: FolderViewMode = FolderViewMode.TABBED_GRID,
    val showAllTab: Boolean = true,
    val folders: List<CollectionFolder> = emptyList(),
    val highlight: CollectionHighlight? = null,
    val highlightColors: CollectionHighlightColors = CollectionHighlightColors(),
    val contentCardFormat: CollectionCardFormat = CollectionCardFormat.INHERIT,
    val signatureDynamicHero: Boolean = false,
    val signatureDescription: String? = null,
    val signatureLogoUrl: String? = null,
    val watchedFilter: CollectionWatchedFilter? = null
)

enum class CollectionHighlight { SOLID, GRADIENT }

@Immutable
data class CollectionHighlightColors(
    val solid: Int? = null,
    val gradient: Int? = null
) {
    fun forStyle(style: CollectionHighlight): Int? = when (style) {
        CollectionHighlight.SOLID -> solid
        CollectionHighlight.GRADIENT -> gradient
    }

    fun withColor(style: CollectionHighlight, rgb: Int): CollectionHighlightColors = when (style) {
        CollectionHighlight.SOLID -> copy(solid = rgb and 0xFFFFFF)
        CollectionHighlight.GRADIENT -> copy(gradient = rgb and 0xFFFFFF)
    }
}
