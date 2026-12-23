package com.nuvio.tv.ui.screens.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastReadingPhaseTest {
    @Test fun unknownOrOverflowingNameHasPriority() {
        val phase = CastReadingPhase.WAITING
        assertTrue(phase.readName(true))
        assertFalse(phase.readCharacter(true, null))
        assertFalse(phase.readCharacter(true, true))
        assertTrue(phase.readCharacter(true, false))
    }

    @Test fun initialFalseCallbackDoesNotCompleteName() {
        assertEquals(CastReadingPhase.WAITING, CastReadingPhase.WAITING.onHoldChanged(true, false))
    }

    @Test fun firstPassHandsOffWithoutCompetingAnimation() {
        val reading = CastReadingPhase.WAITING.onHoldChanged(true, true)
        assertEquals(CastReadingPhase.READING_NAME, reading)
        assertTrue(reading.readName(true))
        assertFalse(reading.readCharacter(true, false))
        val complete = reading.onHoldChanged(true, false)
        assertEquals(CastReadingPhase.NAME_READ, complete)
        assertFalse(complete.readName(true))
        assertTrue(complete.readCharacter(true, true))
        assertEquals(complete, complete.onHoldChanged(true, true))
    }

    @Test fun unfocusedCardDoesNotAnimateOrAcceptLateCallback() {
        CastReadingPhase.entries.forEach { phase ->
            assertFalse(phase.readName(false))
            assertFalse(phase.readCharacter(false, false))
            assertEquals(phase, phase.onHoldChanged(false, true))
            assertEquals(phase, phase.onHoldChanged(false, false))
        }
    }
}
