package com.nuvio.tv.ui.screens.home

import org.junit.Assert.*
import org.junit.Test

class SignatureTapArbiterTest {
    private val a = HomeSignatureReactionOwner(1, 10, 20)
    private val b = HomeSignatureReactionOwner(2, 11, 20)
    @Test fun singleFiresExactlyOnce() {
        val p = SignatureTapArbiter()
        p.down(a, 10); assertEquals(false, p.up(50)?.double)
        assertTrue(p.takeSingle(a)); assertFalse(p.takeSingle(a))
    }
    @Test fun doubleCancelsSingle() {
        val p = SignatureTapArbiter()
        p.down(a, 10); p.up(50); p.down(a, 200)
        assertFalse(p.takeSingle(a))
        assertEquals(true, p.up(240)?.double)
        assertFalse(p.takeSingle(a))
    }
    @Test fun ownerChangeCannotDouble() {
        val p = SignatureTapArbiter()
        p.down(a, 10); p.up(50); p.down(b, 100)
        assertEquals(false, p.up(150)?.double)
        assertFalse(p.takeSingle(a)); assertTrue(p.takeSingle(b))
    }
    @Test fun longOrFocusCancelCannotFire() {
        val p = SignatureTapArbiter()
        p.down(a, 10); p.cancel(); assertNull(p.up(600))
        p.down(a, 700); p.up(740); p.cancel(); assertFalse(p.takeSingle(a))
    }
}
