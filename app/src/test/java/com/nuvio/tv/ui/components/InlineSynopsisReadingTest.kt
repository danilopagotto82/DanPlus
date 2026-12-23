package com.nuvio.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class InlineSynopsisReadingTest {
    @Test fun movesByRequestedStepInBothDirections() {
        assertEquals(48, inlineSynopsisScrollDelta(100, 300, 1, 48))
        assertEquals(-48, inlineSynopsisScrollDelta(100, 300, -1, 48))
    }
    @Test fun clampsAtBothEdges() {
        assertEquals(5, inlineSynopsisScrollDelta(95, 100, 1, 48))
        assertEquals(-5, inlineSynopsisScrollDelta(5, 100, -1, 48))
        assertEquals(0, inlineSynopsisScrollDelta(100, 100, 1, 48))
        assertEquals(0, inlineSynopsisScrollDelta(0, 100, -1, 48))
    }
    @Test fun ignoresUnmeasuredAndInvalidInputs() {
        assertEquals(0, inlineSynopsisScrollDelta(0, Int.MAX_VALUE, 1, 48))
        assertEquals(0, inlineSynopsisScrollDelta(0, 0, 1, 48))
        assertEquals(0, inlineSynopsisScrollDelta(-1, 100, 1, 48))
        assertEquals(0, inlineSynopsisScrollDelta(5, 100, 0, 48))
        assertEquals(0, inlineSynopsisScrollDelta(5, 100, 1, -1))
    }
    @Test fun largeStepCannotOverflow() {
        assertEquals(10, inlineSynopsisScrollDelta(100, 110, 1, Int.MAX_VALUE))
        assertEquals(-100, inlineSynopsisScrollDelta(100, 110, -1, Int.MAX_VALUE))
    }
}
