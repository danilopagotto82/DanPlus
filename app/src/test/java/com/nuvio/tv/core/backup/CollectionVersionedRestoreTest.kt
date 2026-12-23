package com.nuvio.tv.core.backup

import org.junit.Assert.*
import org.junit.Test

class CollectionVersionedRestoreTest {
    private val before = """[{"id":"c","folders":[{"id":"f"}]}]"""
    private val after = """[{"id":"c","folders":[{"id":"f","manualTitles":[{"future":true}]}]}]"""
    private val base = CollectionVersionedRestore.Snapshot.capture("owner", 4, before)
    private val incoming = CollectionVersionedRestore.Snapshot.capture("owner", 5, after)

    @Test fun exactBaseOwnerAndConsentRequired() {
        val proposal = requireNotNull(CollectionVersionedRestore.Proposal.prepare(1, base, incoming))
        assertEquals(after, proposal.confirmedReplacement(base, "owner", true))
        assertNull(proposal.confirmedReplacement(base, "owner", false))
        assertNull(proposal.confirmedReplacement(base, "other", true))
        assertNull(proposal.confirmedReplacement(base.copy(revision = 6), "owner", true))
        assertNull(proposal.confirmedReplacement(CollectionVersionedRestore.Snapshot.capture("owner", 4, "[]"), "owner", true))
    }

    @Test fun rejectsWrongVersionOwnerRevisionAndDigest() {
        assertNull(CollectionVersionedRestore.Proposal.prepare(2, base, incoming))
        assertNull(CollectionVersionedRestore.Proposal.prepare(1, base, incoming.copy(owner = "other")))
        assertNull(CollectionVersionedRestore.Proposal.prepare(1, base, incoming.copy(revision = 4)))
        assertNull(CollectionVersionedRestore.Proposal.prepare(1, base, incoming.copy(json = before)))
        assertNull(CollectionVersionedRestore.Proposal.prepare(1, base, base.copy(revision = 5)))
    }

    @Test fun rejectsMalformedAndAmbiguousSnapshots() {
        for (bad in listOf("{}", """[{"id":"c","folders":[{"id":"f"},{"id":"f"}]}]""",
            """[{"id":"c","folders":[]},{"id":"c","folders":[]}]""")) {
            assertTrue(runCatching { CollectionVersionedRestore.Snapshot.capture("owner", 1, bad) }.isFailure)
        }
    }
}
