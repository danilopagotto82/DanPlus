package com.nuvio.tv.core.scout.ask

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AskUsageAccountingTest {
    @Test fun openAiSubsetsAreNotDoubleCounted() {
        val usage = AskUsageAccounting.parse(AskFormat.OPENAI, """{"usage":{"prompt_tokens":100,"completion_tokens":50,"total_tokens":150,"prompt_tokens_details":{"cached_tokens":30},"completion_tokens_details":{"reasoning_tokens":20}}}""")
        assertEquals(AskMeasuredUsage(100,50,150,30,20), usage)
    }
    @Test fun geminiThoughtsAndCacheReconcileTotal() {
        val usage = AskUsageAccounting.parse(AskFormat.GEMINI, """{"usageMetadata":{"promptTokenCount":100,"candidatesTokenCount":50,"thoughtsTokenCount":20,"cachedContentTokenCount":30,"totalTokenCount":170}}""")
        assertEquals(AskMeasuredUsage(100,70,170,30,20), usage)
    }
    @Test fun claudeCacheCategoriesAreSeparateAndMissingIsUnknown() {
        val usage = AskUsageAccounting.parse(AskFormat.CLAUDE, """{"usage":{"input_tokens":10,"output_tokens":5,"cache_read_input_tokens":20,"cache_creation_input_tokens":30}}""")
        assertEquals(AskMeasuredUsage(60,5,65,20,cacheWrite=30), usage)
        assertNull(AskUsageAccounting.parse(AskFormat.CLAUDE, """{"usage":{"input_tokens":10,"output_tokens":5}}""")?.total)
    }
    @Test fun malformedNegativeInconsistentOverflowAndMissingAreUnknown() {
        for (body in listOf("{}", """{"usage":{"prompt_tokens":-1,"completion_tokens":2,"total_tokens":1}}""",
            """{"usage":{"prompt_tokens":"1","completion_tokens":2,"total_tokens":3}}""",
            """{"usage":{"prompt_tokens":1,"completion_tokens":2,"total_tokens":4}}""",
            """{"usage":{"prompt_tokens":9223372036854775807,"completion_tokens":2,"total_tokens":0}}""",
            """{"usage":{"prompt_tokens":1,"completion_tokens":2,"total_tokens":3,"prompt_tokens_details":{"cached_tokens":2}}}""")) {
            assertNull(AskUsageAccounting.parse(AskFormat.OPENAI, body))
        }
    }
    @Test fun unknownUsageIsNotZeroAndProvidersAreSeparate() {
        val meter = AskUsageMeter()
        meter.record(AskProvider.GROQ, AskMeasuredUsage(2,3,5))
        meter.record(AskProvider.GROQ, null)
        meter.record(AskProvider.GEMINI, AskMeasuredUsage(4,3,7))
        assertEquals(AskUsageTotals(1,1,5), meter.snapshot()[AskProvider.GROQ])
        assertEquals(AskUsageTotals(1,0,7), meter.snapshot()[AskProvider.GEMINI])
    }
    @Test fun transportNeverSendsWithoutFinancialProof() = runTest {
        val transport = OkHttpAskTransport()
        for (body in listOf(null,"{}")) {
            val failure = runCatching { transport.send(AskHttpRequest("https://invalid.invalid/never", emptyMap(), body)) }.exceptionOrNull()
            assertNotNull(failure)
            assertTrue(failure is AskBudgetBlockedException || failure is java.io.IOException)
        }
    }
    @Test fun blockedEngineDoesNotRetryOrLookUpTitles() = runTest {
        var requests = 0
        val transport = object : AskTransport {
            override suspend fun send(request: AskHttpRequest): AskHttpResponse {
                requests++
                throw AskBudgetBlockedException()
            }
        }
        val lookup = object : AskTitleLookup {
            override suspend fun lookup(pick: AskPick): com.nuvio.tv.domain.model.MetaPreview? = error("No lookup")
        }
        val engine = AskEngine(transport, lookup)
        val config = AskConfig(AskProvider.GROQ, "fake")
        assertEquals(AskOutcome.Failed(AskFailure.BUDGET_BLOCKED), engine.ask(config, "q", AskTaste(), "English"))
        assertEquals(1, requests)
        assertEquals(AskKeyTest.Failed(AskFailure.BUDGET_BLOCKED), engine.testKey(config))
        assertEquals(2, requests)
    }
    @Test fun diagnosticStringsDoNotExposeSecrets() {
        val secret = "fake-secret"
        assertFalse(AskHttpRequest("https://example.invalid/?token=$secret", mapOf("Authorization" to secret), secret).toString().contains(secret))
        assertFalse(AskHttpResponse(400, secret).toString().contains(secret))
        assertFalse(AskConfig(AskProvider.OTHER, secret, secret, secret).toString().contains(secret))
    }
}
