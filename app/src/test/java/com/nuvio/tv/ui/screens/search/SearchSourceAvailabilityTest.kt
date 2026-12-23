package com.nuvio.tv.ui.screens.search

import org.junit.Assert.*
import org.junit.Test

class SearchSourceAvailabilityTest {
    @Test fun bothEnabledPreservesExistingChoices() {
        SearchSource.entries.forEach { assertEquals(it, SearchSourceAvailability().constrain(it)) }
    }
    @Test fun disabledSourceCannotBeSelected() {
        val native = SearchSourceAvailability(addons = false)
        val addons = SearchSourceAvailability(tmdb = false)
        assertFalse(native.allows(SearchSource.ADDONS))
        assertFalse(addons.allows(SearchSource.TMDB))
        assertEquals(SearchSource.TMDB, native.constrain(SearchSource.BOTH))
        assertEquals(SearchSource.ADDONS, addons.constrain(SearchSource.BOTH))
    }
    @Test(expected = IllegalArgumentException::class)
    fun atLeastOneSourceRemainsAvailable() { SearchSourceAvailability(false, false) }
}
