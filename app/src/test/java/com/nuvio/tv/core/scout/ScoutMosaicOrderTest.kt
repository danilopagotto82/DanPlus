package com.nuvio.tv.core.scout

import org.junit.Assert.*
import org.junit.Test

class ScoutMosaicOrderTest {
    @Test fun defaultAndExplicitEmptyAreDifferent() {
        assertEquals(ScoutSlices.homeTiles, ScoutMosaicOrder.effective(null))
        assertTrue(ScoutMosaicOrder.effective(emptyList()).isEmpty())
    }
    @Test fun existingThemesOnlyInUserOrder() {
        val all = ScoutSlices.all.map { it.id }
        val chosen = all.reversed()
        assertTrue(ScoutMosaicOrder.accepted(chosen))
        assertEquals(chosen, ScoutMosaicOrder.effective(chosen))
        assertFalse(ScoutMosaicOrder.accepted(chosen + chosen.first()))
        assertFalse(ScoutMosaicOrder.accepted(listOf("collection_cycle")))
        assertEquals(listOf(chosen.first()), ScoutMosaicOrder.effective(listOf(chosen.first(), "missing", chosen.first())))
    }
    @Test fun moveAndToggleDoNotChangeDefault() {
        val original = ScoutSlices.homeTiles.toList()
        val id = original[1]
        val moved = ScoutMosaicOrder.earlier(original, id)
        assertEquals(id, moved.first())
        assertFalse(id in ScoutMosaicOrder.toggle(moved, id))
        assertEquals(original, ScoutSlices.homeTiles)
    }
}
