package com.nuvio.tv.ui.screens.home

import org.junit.Assert.*
import org.junit.Test

class HomeRowOwnerTest {
    @Test fun aDraftCannotSurviveProfileSelectionOrDataRetirement() {
        val target = HomeRowTarget(2 to 5L, 9L, "row", "theme")
        assertTrue(target.current(2, 5L, 9L, true))
        assertFalse(target.current(1, 5L, 9L, true))
        assertFalse(target.current(2, 6L, 9L, true))
        assertFalse(target.current(2, 5L, 10L, true))
        assertFalse(target.current(2, 5L, 9L, false))
    }
}
