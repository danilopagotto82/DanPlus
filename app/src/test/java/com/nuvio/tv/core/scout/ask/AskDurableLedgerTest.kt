package com.nuvio.tv.core.scout.ask

import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AskDurableLedgerTest {
    @get:Rule val temp = TemporaryFolder()
    private fun directory() = File(temp.root, UUID.randomUUID().toString())
    private val provider = AskProvider.GEMINI
    private val reserved = AskDurableLedger.Decision.RESERVED
    private val blocked = AskDurableLedger.Decision.BLOCKED
    private val unavailable = AskDurableLedger.Decision.UNAVAILABLE

    @Test fun zeroCeilingAndUnknownCostBlock() {
        val ledger = AskDurableLedger.initializeBlocked(directory())
        assertEquals(blocked, ledger.reserve(UUID.randomUUID(), provider, 1))
        assertEquals(blocked, ledger.reserve(UUID.randomUUID(), provider, null))
        assertTrue(ledger.snapshot()!!.entries.isEmpty())
    }

    @Test fun reserveBeforeRestartAndKeepAmbiguousCharge() {
        val dir = directory()
        val ledger = AskDurableLedger.initializeFixture(dir, 10)
        val id = UUID.randomUUID()
        assertEquals(reserved, ledger.reserve(id, provider, 7))
        val reopened = AskDurableLedger.open(dir)
        assertEquals(7L, reopened.snapshot()!!.committed)
        assertTrue(reopened.markUnknown(id))
        assertTrue(reopened.markUnknown(id))
        assertEquals(AskDurableLedger.State.UNKNOWN, AskDurableLedger.open(dir).snapshot()!!.entries[id]!!.state)
        assertEquals(blocked, reopened.reserve(UUID.randomUUID(), AskProvider.GROQ, 4))
    }

    @Test fun duplicateAndConflictingRequestsDoNotSpendTwice() {
        val ledger = AskDurableLedger.initializeFixture(directory(), 10)
        val id = UUID.randomUUID()
        assertEquals(reserved, ledger.reserve(id, provider, 5))
        assertEquals(AskDurableLedger.Decision.DUPLICATE, ledger.reserve(id, provider, 5))
        assertEquals(AskDurableLedger.Decision.CONFLICT, ledger.reserve(id, AskProvider.GROQ, 5))
        assertEquals(AskDurableLedger.Decision.CONFLICT, ledger.reserve(id, provider, 6))
        assertEquals(5L, ledger.snapshot()!!.committed)
    }

    @Test fun settlementIsIdempotentAndDoesNotReleaseUnprovenBalance() {
        val ledger = AskDurableLedger.initializeFixture(directory(), 10)
        val id = UUID.randomUUID()
        assertEquals(reserved, ledger.reserve(id, provider, 6))
        assertFalse(ledger.settle(id, null))
        assertFalse(ledger.settle(id, -1))
        assertTrue(ledger.settle(id, 3))
        assertTrue(ledger.settle(id, 3))
        assertFalse(ledger.settle(id, 4))
        assertEquals(6L, ledger.snapshot()!!.committed)
    }

    @Test fun measuredOverrunBlocksOtherReservations() {
        val ledger = AskDurableLedger.initializeFixture(directory(), 10)
        val id = UUID.randomUUID()
        assertEquals(reserved, ledger.reserve(id, provider, 5))
        assertTrue(ledger.settle(id, 12))
        assertEquals(12L, ledger.snapshot()!!.committed)
        assertEquals(blocked, ledger.reserve(UUID.randomUUID(), AskProvider.GROQ, 1))
    }

    @Test fun tornRecordFailsClosed() {
        val dir = directory()
        val ledger = AskDurableLedger.initializeFixture(dir, 10)
        assertEquals(reserved, ledger.reserve(UUID.randomUUID(), provider, 5))
        File(dir, "ledger.v1").appendText("R|broken")
        assertNull(AskDurableLedger.open(dir).snapshot())
        assertEquals(unavailable, ledger.reserve(UUID.randomUUID(), provider, 1))
    }

    @Test fun checksumMismatchFailsClosed() {
        val dir = directory()
        val ledger = AskDurableLedger.initializeFixture(dir, 10)
        val file = File(dir, "ledger.v1")
        file.writeText(file.readText().replace("V1|10", "V1|90"))
        assertNull(ledger.snapshot())
        assertEquals(unavailable, ledger.reserve(UUID.randomUUID(), provider, 1))
    }

    @Test fun missingJournalCannotBeSilentlyReinitialized() {
        val dir = directory()
        val ledger = AskDurableLedger.initializeBlocked(dir)
        assertTrue(File(dir, "ledger.v1").delete())
        assertEquals(unavailable, ledger.reserve(UUID.randomUUID(), provider, 1))
        assertTrue(runCatching { AskDurableLedger.initializeBlocked(dir) }.isFailure)
    }

    @Test fun concurrentInstancesShareOneCeiling() {
        val dir = directory()
        AskDurableLedger.initializeFixture(dir, 10)
        val executor = Executors.newFixedThreadPool(4)
        try {
            val results = (1..20).map {
                executor.submit<AskDurableLedger.Decision> {
                    AskDurableLedger.open(dir).reserve(UUID.randomUUID(), provider, 1)
                }
            }.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(10, results.count { it == reserved })
            assertEquals(10, results.count { it == blocked })
            assertEquals(10L, AskDurableLedger.open(dir).snapshot()!!.committed)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun completeRecordTruncationFailsClosed() {
        val dir = directory()
        val ledger = AskDurableLedger.initializeFixture(dir, 10)
        val journal = File(dir, "ledger.v1")
        val prefix = journal.readBytes()
        assertEquals(reserved, ledger.reserve(UUID.randomUUID(), provider, 7))
        journal.writeBytes(prefix)
        assertNull(AskDurableLedger.open(dir).snapshot())
        assertEquals(unavailable, ledger.reserve(UUID.randomUUID(), provider, 1))
    }

    @Test fun missingOrInterruptedSealFailsClosed() {
        val dir = directory()
        val ledger = AskDurableLedger.initializeFixture(dir, 10)
        val seal = File(dir, "ledger.seal")
        val before = seal.readBytes()
        assertEquals(reserved, ledger.reserve(UUID.randomUUID(), provider, 7))
        seal.writeBytes(before)
        assertNull(ledger.snapshot())
        seal.writeBytes(byteArrayOf(1))
        assertEquals(unavailable, ledger.reserve(UUID.randomUUID(), provider, 1))
        assertTrue(seal.delete())
        assertNull(ledger.snapshot())
    }

    @Test fun overflowDoesNotReleaseBudget() {
        val ledger = AskDurableLedger.initializeFixture(directory(), Long.MAX_VALUE)
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        assertEquals(reserved, ledger.reserve(first, provider, Long.MAX_VALUE - 1))
        assertEquals(reserved, ledger.reserve(second, provider, 1))
        assertFalse(ledger.settle(second, 2))
        assertEquals(Long.MAX_VALUE, ledger.snapshot()!!.committed)
        assertEquals(blocked, ledger.reserve(UUID.randomUUID(), provider, 1))
    }
}
