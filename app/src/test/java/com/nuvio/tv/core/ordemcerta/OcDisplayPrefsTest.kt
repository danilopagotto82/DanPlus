package com.nuvio.tv.core.ordemcerta

import org.junit.Assert.*
import org.junit.Test

class OcDisplayPrefsTest {
    private fun shelf(id: String) = OcShelf(id, id, emptyList())

    @Test fun defaultPreservesAllAndMainIsAlwaysVisible() {
        val all = listOf(shelf("recommended:0"), shelf("single:0"), shelf("multiple:1"),
            shelf("main"), shelf("alternatives"), shelf("release"))
        assertEquals(all, OcDisplayPrefs().visibleShelves(all))
        assertEquals(listOf(shelf("single:0"), shelf("main")), OcDisplayPrefs(
            recommended = false, multiple = false, alternatives = false, release = false).visibleShelves(all))
    }

    @Test fun aValidPageNeverBecomesEmptyThroughPresentationOnly() {
        val all = listOf(shelf("multiple:1"))
        assertEquals(all, OcDisplayPrefs(multiple = false).visibleShelves(all))
        assertTrue(OcDisplayPrefs().visibleShelves(emptyList()).isEmpty())
    }

    @Test fun personalJourneyMovesOnlyPresentationAndResetsOnMissingId() {
        val one = OcCardModel("one", "One")
        val two = OcCardModel("two", "Two", orderKind = "release")
        val original = listOf(OcShelf("main", "Main", listOf(one)), OcShelf("release", "Release", listOf(two)))
        val chosen = ocPersonalJourneyShelves(original, "two")
        assertEquals(listOf(two, one), chosen.single().cards)
        assertEquals(original, ocPersonalJourneyShelves(original, null))
        assertEquals(original, ocPersonalJourneyShelves(original, "removed"))
        assertEquals(listOf(one), original.first().cards)
    }

    @Test fun realCountsOnlyAndIndeterminateWithoutDenominator() {
        assertNull(OcAddonLoadProgress("loading").fraction)
        assertNull(OcAddonLoadProgress("loading", 0, 0).fraction)
        assertEquals(.5f, OcAddonLoadProgress("organizing", 2, 4).fraction!!, 0f)
    }
}
