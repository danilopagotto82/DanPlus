package com.nuvio.tv.domain.model

/** A title, not an episode or a localized title string. External IDs require a provider namespace. */
data class CollectionTitleRef private constructor(
    val namespace: String,
    val mediaType: ContentType,
    val id: String
) {
    companion object {
        fun create(namespace: String?, type: String?, id: String?): CollectionTitleRef? {
            val ns = namespace?.trim()?.takeIf { it.length in 1..160 } ?: return null
            val key = id?.trim()?.takeIf { it.length in 1..512 && it.none(Char::isISOControl) } ?: return null
            val media = when (type) {
                "movie" -> ContentType.MOVIE
                "series" -> ContentType.SERIES
                else -> return null
            }
            val normalized = when {
                ns == "tmdb" -> key.toIntOrNull()?.takeIf { it > 0 && key.all(Char::isDigit) }?.toString() ?: return null
                ns == "imdb" -> key.takeIf { Regex("tt[0-9]+").matches(it) } ?: return null
                ns.startsWith("addon:") && ns.length > 6 && ns.none(Char::isISOControl) -> key
                else -> return null
            }
            return CollectionTitleRef(ns, media, normalized)
        }
    }
}

data class CollectionManualTitle(val ref: CollectionTitleRef, val addedAtMillis: Long)

enum class CollectionWatchedFilter { ALL, WATCHED, UNWATCHED }

/** A presentation preference scoped to a personal folder, not an editorial or provider order. */
enum class CollectionLoadedOrder { ORIGINAL, RECENT, ALPHABETICAL, RATING, RELEASE, MANUAL }
enum class CollectionTitleWatchState { WATCHED, UNWATCHED, UNKNOWN }
@JvmInline
value class CollectionSourceIdentity(val value: String)

internal fun WatchedTitlesMode.collectionWatchedFilter(): CollectionWatchedFilter =
    if (this == WatchedTitlesMode.HIDE) CollectionWatchedFilter.UNWATCHED else CollectionWatchedFilter.ALL

internal enum class CollectionTitlePresence { MANUAL, AUTOMATIC, BOTH, ABSENT, UNKNOWN }

/** Pure policy. Alias input comes from the existing TmdbIdStore, never from names or guesses. */
internal object CollectionPersonalTitles {
    fun canonical(ref: CollectionTitleRef, aliases: Map<String, String>): CollectionTitleRef {
        if (ref.namespace != "tmdb") return ref
        val type = if (ref.mediaType == ContentType.MOVIE) "movie" else "tv"
        val imdb = aliases["${ref.id}:$type"]
        return CollectionTitleRef.create("imdb", ref.mediaType.toApiString(), imdb) ?: ref
    }

    private fun equivalent(a: CollectionTitleRef, b: CollectionTitleRef, aliases: Map<String, String>): Boolean =
        canonical(a, aliases) == canonical(b, aliases)

    /** Complete coverage means both pagination and identity resolution are proven complete. */
    fun presence(ref: CollectionTitleRef, manual: List<CollectionManualTitle>,
                 automatic: List<CollectionTitleRef>, coverageComplete: Boolean,
                 aliases: Map<String, String> = emptyMap()): CollectionTitlePresence {
        val m = manual.any { equivalent(ref, it.ref, aliases) }
        val a = automatic.any { equivalent(ref, it, aliases) }
        return when {
            m && a -> CollectionTitlePresence.BOTH
            m -> CollectionTitlePresence.MANUAL
            a -> CollectionTitlePresence.AUTOMATIC
            coverageComplete -> CollectionTitlePresence.ABSENT
            else -> CollectionTitlePresence.UNKNOWN
        }
    }

    fun add(manual: List<CollectionManualTitle>, ref: CollectionTitleRef, addedAtMillis: Long,
            aliases: Map<String, String> = emptyMap()): List<CollectionManualTitle> {
        require(addedAtMillis >= 0)
        if (manual.any { equivalent(ref, it.ref, aliases) }) return manual
        return manual + CollectionManualTitle(ref, addedAtMillis)
    }

    fun remove(manual: List<CollectionManualTitle>, ref: CollectionTitleRef,
               aliases: Map<String, String> = emptyMap()): List<CollectionManualTitle> =
        manual.filterNot { equivalent(ref, it.ref, aliases) }

    /** Explicit personal additions remain separate from the automatic source and its exclusions. */
    fun merge(manual: List<CollectionManualTitle>, automatic: List<CollectionTitleRef>,
              excluded: List<CollectionTitleRef>, aliases: Map<String, String> = emptyMap()): List<CollectionTitleRef> {
        val hidden = excluded.mapTo(hashSetOf()) { canonical(it, aliases) }
        val ordered = manual.sortedByDescending { it.addedAtMillis }.map { it.ref } +
            automatic.filterNot { canonical(it, aliases) in hidden }
        return ordered.distinctBy { canonical(it, aliases) }
    }

    fun effectiveFilter(global: CollectionWatchedFilter, collection: CollectionWatchedFilter?,
                        folder: CollectionWatchedFilter?, list: CollectionWatchedFilter? = null): CollectionWatchedFilter =
        list ?: folder ?: collection ?: global

    fun visible(filter: CollectionWatchedFilter, state: CollectionTitleWatchState): Boolean = when (filter) {
        CollectionWatchedFilter.ALL -> true
        CollectionWatchedFilter.WATCHED -> state == CollectionTitleWatchState.WATCHED
        CollectionWatchedFilter.UNWATCHED -> state != CollectionTitleWatchState.WATCHED
    }
}
