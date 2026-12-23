package com.nuvio.tv.core.player

import org.junit.Assert.*
import org.junit.Test

class AmbientTrailerLeaseTest {
    @Test fun defaultPreservesNormalOwners() {
        val lease = AmbientTrailerLease()
        val owner = Any()
        assertTrue(lease.permits(owner, 1L, false))
        assertFalse(lease.permits(owner, 1L, true))
        assertFalse(lease.isHeld)
    }
    @Test fun busyPoolCannotBeReserved() {
        val lease = AmbientTrailerLease()
        assertFalse(lease.reserve(Any(), 1L, false))
        assertFalse(lease.isHeld)
    }
    @Test fun onlyReservedOwnerMayPlay() {
        val lease = AmbientTrailerLease()
        val owner = Any()
        assertTrue(lease.reserve(owner, 1L, true))
        assertTrue(lease.reserve(owner, 1L, true))
        assertFalse(lease.reserve(Any(), 1L, true))
        assertTrue(lease.permits(owner, 1L, true))
        assertFalse(lease.permits(owner, 1L, false))
        assertFalse(lease.permits(Any(), 1L, true))
    }
    @Test fun identityNotValueEqualityControlsOwnership() {
        data class Token(val id: Int)
        val lease = AmbientTrailerLease()
        val owner = Token(1)
        val other = Token(1)
        assertTrue(lease.reserve(owner, 7L, true))
        assertFalse(lease.belongsTo(other))
        assertFalse(lease.permits(other, 7L, true))
    }
    @Test fun revisionChangeAndRevocationDoNotReuseAdmission() {
        val lease = AmbientTrailerLease()
        val owner = Any()
        lease.reserve(owner, 1L, true)
        assertTrue(lease.isStale(2L))
        assertFalse(lease.permits(owner, 2L, true))
        lease.revoke()
        assertFalse(lease.isHeld)
        assertFalse(lease.permits(owner, 1L, true))
        assertTrue(lease.permits(Any(), 2L, false))
        assertTrue(lease.reserve(owner, 2L, true))
    }
}
