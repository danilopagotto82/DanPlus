package com.nuvio.tv.ui.screens.ambient

/** Explicit media identity only: no title searches or ambiguous numeric addon IDs. */
internal object AmbientTrailerPolicy {
    fun identifiedId(id: String, imdbId: String?, type: String): String? {
        if (type !in setOf("movie", "series", "tv")) return null
        val explicit = id.trim()
        val imdb = imdbId?.trim()?.takeIf { it.matches(Regex("tt[0-9]+")) }
        if (explicit.matches(Regex("tt[0-9]+"))) {
            return explicit.takeIf { imdb == null || imdb == it }
        }
        if (explicit.matches(Regex("tmdb:[1-9][0-9]*"))) return explicit
        return imdb
    }

    fun acceptsCatalogResult(enabled: Boolean, requestedKeys: List<String>, currentKeys: List<String>): Boolean =
        enabled && requestedKeys == currentKeys

    fun volume(percent: Int): Float = percent.coerceIn(0, 100) / 100f
}
