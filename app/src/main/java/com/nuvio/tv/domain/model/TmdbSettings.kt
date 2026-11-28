package com.nuvio.tv.domain.model

// Use the settings picker code; the TMDB service normalizes it to pt-BR.
const val DEFAULT_TMDB_LANGUAGE = "pt-br"

fun tmdbLanguageOrDefault(language: String?): String =
    language?.takeIf(String::isNotBlank) ?: DEFAULT_TMDB_LANGUAGE

data class TmdbSettings(
    val enabled: Boolean = false,
    val modernHomeEnabled: Boolean = false,
    val enrichContinueWatching: Boolean = true,
    // TMDB language preference, including regional variants.
    val language: String = DEFAULT_TMDB_LANGUAGE,
    // Group: Artwork (logo, backdrop)
    val useArtwork: Boolean = true,
    // Group: Basic Info (description, genres, rating)
    val useBasicInfo: Boolean = true,
    // Group: Details (runtime, status, country, language)
    val useDetails: Boolean = true,
    // Group: Credits (cast with photos, director, writer)
    val useCredits: Boolean = true,
    // Group: Production companies
    val useProductions: Boolean = true,
    // Group: Networks (logo)
    val useNetworks: Boolean = true,
    // Group: Episodes (episode titles, overviews, thumbnails)
    val useEpisodes: Boolean = true,
    // Group: Trailers (TMDB trailer candidates merged into detail metadata)
    val useTrailers: Boolean = true,
    // Group: Recommendations (more like this)
    val useMoreLikeThis: Boolean = true,
    // Group: Collections
    val useCollections: Boolean = true,
    val showComments: Boolean = true
)
