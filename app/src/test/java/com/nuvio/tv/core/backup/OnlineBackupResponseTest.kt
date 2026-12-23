package com.nuvio.tv.core.backup

import org.json.JSONObject
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import org.junit.Assert.*
import org.junit.Test

class OnlineBackupResponseTest {
    @Test fun individualExchangeCannotSendTwice() {
        val first = IndividualBackupExchange()
        assertTrue(first.claim())
        assertFalse(first.claim())
        assertTrue(IndividualBackupExchange().claim())
    }

    @Test fun cancellingIndividualRequestCancelsTheHttpCall() = runTest {
        val call = mockk<Call>(relaxed = true)
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            call.awaitIndividualBackup { error("Cancelled request cannot publish a result") }
        }
        job.cancelAndJoin()
        verify(exactly = 1) { call.cancel() }
    }

    @Test fun individualQuotaRefusalIsDistinctAndNeverSuccess() {
        checkIndividualBackupStatus(200)
        assertThrows(OnlineBackupQuotaUnavailable::class.java) { checkIndividualBackupStatus(507) }
        assertThrows(OnlineBackupDenied::class.java) { checkIndividualBackupStatus(403) }
        assertThrows(OnlineBackupChanged::class.java) { checkIndividualBackupStatus(409) }
        assertThrows(OnlineBackupTooLarge::class.java) { checkIndividualBackupStatus(413) }
        assertThrows(java.io.IOException::class.java) { checkIndividualBackupStatus(503) }
    }

    @Test fun onlyExplicitNullMetaMeansEmpty() {
        assertNull(readIndividualBackupResponse(JSONObject("""{"backup":null}"""), "meta"))
        assertThrows(OnlineBackupDamaged::class.java) { readIndividualBackupResponse(JSONObject(), "meta") }
        for (op in listOf("save","current","previous")) {
            assertThrows(OnlineBackupDamaged::class.java) {
                readIndividualBackupResponse(JSONObject("""{"backup":null}"""), op)
            }
        }
    }
    @Test fun objectRequiredForNonNullBackup() {
        val root = JSONObject("""{"backup":{"revision":"fixture"}}""")
        assertEquals("fixture", readIndividualBackupResponse(root,"current")?.getString("revision"))
        assertThrows(OnlineBackupDamaged::class.java) {
            readIndividualBackupResponse(JSONObject("""{"backup":[]}"""), "meta")
        }
    }
}
