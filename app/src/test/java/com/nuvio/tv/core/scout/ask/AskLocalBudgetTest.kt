package com.nuvio.tv.core.scout.ask

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AskLocalBudgetTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun initializesZeroAndNeverQuotesProviderCost() {
        val root = temp.newFolder()
        val result = AskLocalBudget(root).diagnostic("abc")
        assertTrue(result.ledgerAvailable)
        assertEquals(0L, result.committedTokens)
        assertEquals(3, result.inputCharacters)
        assertEquals(0L, result.authorizedTokens)
        assertNull(result.estimatedCost)
        assertNull(result.providerQuota)
        assertFalse(result.allowed)
        assertTrue(AskLocalBudget(root).diagnostic("").ledgerAvailable)
    }

    @Test fun deletedLedgerDoesNotReinitialize() {
        val root = temp.newFolder()
        assertTrue(AskLocalBudget(root).diagnostic("").ledgerAvailable)
        assertTrue(File(root, "scout_ai_ledger_v1").deleteRecursively())
        val result = AskLocalBudget(root).diagnostic("test")
        assertFalse(result.ledgerAvailable)
        assertNull(result.committedTokens)
        assertFalse(result.allowed)
        assertFalse(File(root, "scout_ai_ledger_v1").exists())
    }

    @Test fun corruptJournalRemainsUnavailable() {
        val root = temp.newFolder()
        assertTrue(AskLocalBudget(root).diagnostic("").ledgerAvailable)
        File(root, "scout_ai_ledger_v1/ledger.v1").appendText("corrupt")
        assertFalse(AskLocalBudget(root).diagnostic("").ledgerAvailable)
    }

    @Test fun existingUnmarkedStateIsNotAdopted() {
        val root = temp.newFolder()
        AskDurableLedger.initializeBlocked(File(root, "scout_ai_ledger_v1"))
        assertFalse(AskLocalBudget(root).diagnostic("").ledgerAvailable)
    }

    @Test fun interruptedProvisioningRemainsBlocked() {
        val root = temp.newFolder()
        File(root, "scout_ai_ledger_v1.provisioned").createNewFile()
        assertFalse(AskLocalBudget(root).diagnostic("").ledgerAvailable)
        assertFalse(File(root, "scout_ai_ledger_v1").exists())
    }

    @Test fun concurrentInitializationNeverEnablesRequests() {
        val root = temp.newFolder()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val results = (1..16).map {
                pool.submit<AskBudgetDiagnostic> { AskLocalBudget(root).diagnostic("test") }
            }.map { it.get(10, TimeUnit.SECONDS) }
            assertTrue(results.all { it.ledgerAvailable && !it.allowed && it.committedTokens == 0L })
        } finally { pool.shutdownNow() }
    }
}
