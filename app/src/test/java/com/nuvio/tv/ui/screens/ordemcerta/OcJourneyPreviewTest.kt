package com.nuvio.tv.ui.screens.ordemcerta

import org.junit.Assert.*
import org.junit.Test

class OcJourneyPreviewTest {
    private val ids = listOf("complete", "xmen", "shield")
    @Test fun focusedJourneyOverridesFeatured() {
        assertEquals("xmen", ocJourneyPreviewId(ids, "xmen", "complete"))
        assertEquals("shield", ocJourneyPreviewId(ids, "shield", "complete"))
        assertEquals("complete", ocJourneyPreviewId(ids, "complete", "xmen"))
    }
    @Test fun defaultAndRestoredFocus() {
        assertEquals("shield", ocJourneyPreviewId(ids, null, "shield"))
        assertEquals("shield", ocJourneyPreviewId(ids, "removed", "shield"))
        assertEquals("xmen", ocJourneyPreviewId(ids, "xmen", "shield"))
    }
    @Test fun hiddenOrEmptyJourneysDoNotLeak() {
        assertEquals("complete", ocJourneyPreviewId(ids, "hidden", "also-hidden"))
        assertNull(ocJourneyPreviewId(emptyList(), "xmen", "complete"))
    }
}
