package com.nuvio.tv.domain.model

import org.junit.Assert.*
import org.junit.Test

class CollectionPersonalTitlesTest {
    private fun ref(ns: String, id: String, type: String = "movie") =
        requireNotNull(CollectionTitleRef.create(ns, type, id))
    private val movie = ref("tmdb", "7")
    private val series = ref("tmdb", "7", "series")
    private val imdb = ref("imdb", "tt1234567")
    private val aliases = mapOf("7:movie" to "tt1234567")

    @Test fun identityRequiresMediaTypeAndNamespace() {
        assertNotEquals(movie, series)
        assertNotEquals(ref("addon:a", "same"), ref("addon:b", "same"))
        assertNull(CollectionTitleRef.create("tmdb", "series", "7:1:2"))
        assertNull(CollectionTitleRef.create("imdb", "movie", "Title"))
        assertNull(CollectionTitleRef.create("unknown", "movie", "7"))
        assertNull(CollectionTitleRef.create("tmdb", "channel", "7"))
    }

    @Test fun onlyProvenTypedAliasesDeduplicate() {
        val initial = CollectionPersonalTitles.add(emptyList(), movie, 12)
        assertEquals(initial, CollectionPersonalTitles.add(initial, imdb, 99, aliases))
        assertEquals(2, CollectionPersonalTitles.add(initial, imdb, 99).size)
        assertEquals(2, CollectionPersonalTitles.add(initial, series, 99, aliases).size)
    }

    @Test fun manualAndAutomaticPresenceDifferFromUnknown() {
        val manual = listOf(CollectionManualTitle(movie, 1))
        val auto = listOf(imdb)
        assertEquals(CollectionTitlePresence.BOTH, CollectionPersonalTitles.presence(movie, manual, auto, false, aliases))
        assertEquals(CollectionTitlePresence.MANUAL, CollectionPersonalTitles.presence(movie, manual, emptyList(), false))
        assertEquals(CollectionTitlePresence.AUTOMATIC, CollectionPersonalTitles.presence(movie, emptyList(), auto, false, aliases))
        assertEquals(CollectionTitlePresence.UNKNOWN, CollectionPersonalTitles.presence(series, manual, auto, false, aliases))
        assertEquals(CollectionTitlePresence.ABSENT, CollectionPersonalTitles.presence(series, manual, auto, true, aliases))
    }

    @Test fun removalOfManualEntryDoesNotSuppressAutomatic() {
        val manual = listOf(CollectionManualTitle(movie, 1))
        val removed = CollectionPersonalTitles.remove(manual, imdb, aliases)
        assertTrue(removed.isEmpty())
        assertEquals(listOf(imdb), CollectionPersonalTitles.merge(removed, listOf(imdb), emptyList(), aliases))
        assertTrue(CollectionPersonalTitles.merge(removed, listOf(imdb), listOf(movie), aliases).isEmpty())
    }

    @Test fun mergeKeepsRecentManualFirstAndDeduplicatesAutomatic() {
        val manual = listOf(CollectionManualTitle(movie, 1), CollectionManualTitle(series, 9))
        assertEquals(listOf(series, movie), CollectionPersonalTitles.merge(manual, listOf(imdb, series), emptyList(), aliases))
    }

    @Test fun watchedFilterUsesMostSpecificKnownPreference() {
        val global = CollectionWatchedFilter.UNWATCHED
        val collection = CollectionWatchedFilter.ALL
        val folder = CollectionWatchedFilter.WATCHED
        assertEquals(global, CollectionPersonalTitles.effectiveFilter(global, null, null))
        assertEquals(collection, CollectionPersonalTitles.effectiveFilter(global, collection, null))
        assertEquals(folder, CollectionPersonalTitles.effectiveFilter(global, collection, folder))
        assertEquals(global, CollectionPersonalTitles.effectiveFilter(global, collection, folder, global))
        assertTrue(CollectionPersonalTitles.visible(collection, CollectionTitleWatchState.UNKNOWN))
        assertFalse(CollectionPersonalTitles.visible(folder, CollectionTitleWatchState.UNKNOWN))
        assertTrue(CollectionPersonalTitles.visible(global, CollectionTitleWatchState.UNKNOWN))
        assertTrue(CollectionPersonalTitles.visible(folder, CollectionTitleWatchState.WATCHED))
        assertTrue(CollectionPersonalTitles.visible(global, CollectionTitleWatchState.UNWATCHED))
    }

    @Test fun globalInheritanceReflectsTheProfileLayoutMode() {
        assertEquals(CollectionWatchedFilter.UNWATCHED, WatchedTitlesMode.HIDE.collectionWatchedFilter())
        assertEquals(CollectionWatchedFilter.ALL, WatchedTitlesMode.SHOW.collectionWatchedFilter())
        assertEquals(CollectionWatchedFilter.ALL, WatchedTitlesMode.DIM.collectionWatchedFilter())
    }
}
