package com.nuvio.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeroCarouselIndexTest {
    @Test fun `shrinking list clamps immediately`() {
        assertEquals(0, currentHeroIndex(9, 1))
        assertEquals(2, currentHeroIndex(9, 3))
    }

    @Test fun `empty list has no valid index or direction`() {
        assertEquals(-1, currentHeroIndex(9, 0))
        assertNull(adjacentHeroIndex(9, 0, -1))
        assertNull(adjacentHeroIndex(9, 0, 1))
    }

    @Test fun `repopulated list starts at a valid item`() {
        assertEquals(0, currentHeroIndex(-1, 4))
        assertEquals(1, adjacentHeroIndex(-1, 4, 1))
    }

    @Test fun `direction uses the clamped current index and respects edges`() {
        assertEquals(1, adjacentHeroIndex(9, 3, -1))
        assertNull(adjacentHeroIndex(9, 3, 1))
        assertNull(adjacentHeroIndex(0, 3, -1))
        assertEquals(2, adjacentHeroIndex(1, 3, 1))
    }
}
