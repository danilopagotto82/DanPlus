package com.nuvio.tv.ui.components

import org.junit.Assert.*
import org.junit.Test

class FocusMarqueePolicyTest {
    @Test fun focusAndPositiveMotionRequired() {
        assertTrue(marqueeAllowed(true, 1f))
        assertFalse(marqueeAllowed(false, 1f))
        assertFalse(marqueeAllowed(true, 0f))
        assertFalse(marqueeAllowed(true, -1f))
        assertFalse(marqueeAllowed(true, Float.NaN))
        assertFalse(marqueeAllowed(true, Float.POSITIVE_INFINITY))
    }
}
