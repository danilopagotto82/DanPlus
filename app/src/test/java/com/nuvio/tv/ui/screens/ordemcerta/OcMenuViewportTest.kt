package com.nuvio.tv.ui.screens.ordemcerta

import org.junit.Assert.assertTrue
import org.junit.Test

class OcMenuViewportTest {
    @Test fun shieldAndScaledCanvasReserveShelfAndMoveSearchUp() {
        for (viewport in listOf(486f, 666f, 720f)) {
            val cardWidth = 126f * 1.24f * 1.34f
            val search = 56f
            val hero = ocMenuHeroHeight(viewport, search, cardWidth, 1f)
            val old = minOf(viewport * .59f, viewport - 190f)
            assertTrue(hero < old)
            assertTrue(viewport - hero - search >= cardWidth / 1.77f + 74f)
        }
    }

    @Test fun largerCardsOrSearchNeverStealShelfSpaceFromHeroBudget() {
        assertTrue(ocMenuHeroHeight(540f, 80f, 300f, 1.2f) <=
            ocMenuHeroHeight(540f, 56f, 210f, 1f))
        assertTrue(ocMenuHeroHeight(0f, 64f, 210f, 1f) == 0f)
    }
}
