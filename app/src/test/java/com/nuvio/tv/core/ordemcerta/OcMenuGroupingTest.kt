package com.nuvio.tv.core.ordemcerta

import org.junit.Assert.*
import org.junit.Test

class OcMenuGroupingTest {
    private fun plan(id: String, count: Int): OcUniversePlan =
        OcUniversePlan(OcCardModel(id, id), (1..count).map { OcCardModel("j$it", "Journey $it") },
            null, null, null, null)

    @Test fun displayMergesGenresOnlyAfterExistingFilters() {
        val plans = listOf(plan("fast-furious", 2), plan("john-wick", 1), plan("marvel", 3))
        val raw = ocUniverseShelves(plans, mapOf("fast-furious" to "j1", "marvel" to "j1"))
        val merged = ocMergeMenuShelves(raw)
        assertEquals(listOf("Cronologias", "Universos e continuidades"), merged.map { it.sectionTitle })
        assertEquals(setOf("fast-furious", "john-wick"), merged.first().cards.map { it.id }.toSet())
        assertEquals(listOf("marvel"), merged.last().cards.map { it.id })
        assertEquals(3, merged.flatMap { it.cards }.size)
        assertTrue(merged.all { !it.subtitle.isNullOrBlank() && !it.sectionSubtitle.isNullOrBlank() })
        val filtered = ocMergeMenuShelves(OcDisplayPrefs(single = false).visibleShelves(raw))
        assertEquals(setOf("fast-furious", "marvel"), filtered.flatMap { it.cards }.map { it.id }.toSet())
        assertEquals(merged.first().id, filtered.first().id)
        assertEquals(listOf("marvel"), ocFilterMenuShelves(merged, "marvel", emptyMap()).flatMap { it.cards }.map { it.id })
    }

    @Test fun unknownIdentityIsNeverDroppedAndNoDuplicateCardIsRendered() {
        val p = plan("unclassified-new-catalog", 2)
        val rows = ocMergeMenuShelves(ocUniverseShelves(listOf(p,p), emptyMap()))
        assertEquals("A classificar", rows.single().title)
        assertEquals("unclassified-new-catalog", rows.single().cards.single().id)
    }
}
