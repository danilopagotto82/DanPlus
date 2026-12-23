package com.nuvio.tv.data.trailer

import com.nuvio.tv.core.network.PrivateAdapterHttp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialTrailerAndroidAdapterTest {
    @Test
    fun onlyCanonicalDiscoveryParametersAreAdmitted() {
        val known = checkNotNull(OfficialTrailerDiscovery.details(listOf("abcdEFGH123")))
        assertEquals(known.parameters, officialTrailerParameters(known))
        assertNull(officialTrailerParameters(known.copy(parameters = known.parameters + ("key" to "synthetic"))))
        assertNull(officialTrailerParameters(known.copy(parameters = known.parameters + ("id" to "abcdEFGH123,abcdEFGH123"))))
        val search = checkNotNull(OfficialTrailerDiscovery.search(OfficialTrailerDiscovery.Work("Á".repeat(100), 2026)))
        assertEquals(search.parameters, officialTrailerParameters(search))
        assertNull(officialTrailerParameters(search.copy(parameters = search.parameters + ("regionCode" to "US"))))
        assertNull(officialTrailerParameters(search.copy(parameters = search.parameters + ("q" to "Synthetic\nbad"))))
        for (query in OfficialTrailerDiscovery.Query.entries) {
            val request = checkNotNull(OfficialTrailerDiscovery.search(OfficialTrailerDiscovery.Work("Fixture", 2020), query))
            assertEquals(request.parameters, officialTrailerParameters(request))
        }
        val unknownYear = checkNotNull(OfficialTrailerDiscovery.search(
            OfficialTrailerDiscovery.Work("Fixture", 0), OfficialTrailerDiscovery.Query.MAKING_OF))
        assertEquals(unknownYear.parameters, officialTrailerParameters(unknownYear))
        assertNull(officialTrailerParameters(search.copy(parameters = search.parameters + ("q" to "Fixture 2020 arbitrary"))))
    }

    @Test
    fun connectivityProofRequiresOfficialResponseNotPlayback() {
        assertTrue(officialTrailerConnectionAccepted("""{"kind":"youtube#videoListResponse","items":[]}"""))
        assertTrue(!officialTrailerConnectionAccepted("""{"kind":"youtube#videoListResponse","items":[],"error":{}}"""))
        assertTrue(!officialTrailerConnectionAccepted("""{"items":[]}"""))
        assertTrue(!officialTrailerConnectionAccepted("invalid"))
    }

    @Test
    fun boundedTransportUsesBytesAndPreservesTerminalStatuses() = runBlocking {
        val body = """{"value":"é"}"""
        val bytes = body.toByteArray(Charsets.UTF_8).size
        assertEquals(body, PrivateAdapterHttp.exchange(syntheticResponse(200, body), bytes)?.body)
        assertNull(PrivateAdapterHttp.exchange(syntheticResponse(200, body), bytes - 1)?.body)
        assertNull(PrivateAdapterHttp.exchange(syntheticResponse(200, "<html/>", "text/html"), 64)?.body)
        for (status in listOf(302, 401, 403, 429)) {
            val result = PrivateAdapterHttp.exchange(syntheticResponse(status, body), 64)
            assertEquals(status, result?.code)
            assertNull(result?.body)
        }
    }

    @Test
    fun youtubeErrorReasonIsSeparateFromCredentialRejection() = runBlocking {
        val quota = """{"error":{"errors":[{"reason":"quotaExceeded"}]}}"""
        val error = PrivateAdapterHttp.exchange(syntheticResponse(403, quota), 8192, errorJsonLimit = 8192)
        assertEquals(OfficialYoutubeOutcome.DAILY_QUOTA, officialYoutubeOutcome(403,error?.body))
        assertEquals(OfficialYoutubeOutcome.RATE_LIMIT, officialYoutubeOutcome(429,null))
        assertEquals(OfficialYoutubeOutcome.INVALID_KEY, officialYoutubeOutcome(400,"""{"error":{"details":[{"reason":"API_KEY_INVALID"}]}}"""))
        assertEquals(OfficialYoutubeOutcome.RESTRICTION, officialYoutubeOutcome(403,"""{"error":{"details":[{"reason":"API_KEY_ANDROID_APP_BLOCKED"}]}}"""))
        assertEquals(OfficialYoutubeOutcome.FORBIDDEN, officialYoutubeOutcome(403,null))
        assertEquals(OfficialYoutubeOutcome.NETWORK, officialYoutubeOutcome(0,null))
        assertEquals(OfficialYoutubeOutcome.BAD_RESPONSE, officialYoutubeOutcome(200,"{}"))
        assertNull(PrivateAdapterHttp.exchange(syntheticResponse(403, quota), 8192)?.body)
    }

    @Test
    fun cancellingCoroutineCancelsItsCall() = runBlocking {
        val call = object : Call by OkHttpClient.Builder().build().newCall(fixture) {
            private var cancelled = false
            override fun request() = fixture
            override fun execute(): Response = error("Async only")
            override fun enqueue(responseCallback: Callback) = Unit
            override fun cancel() { cancelled = true }
            override fun isExecuted() = true
            override fun isCanceled() = cancelled
            override fun timeout() = Timeout.NONE
            override fun clone(): Call = error("No retries")
        }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { PrivateAdapterHttp.exchange(call, 64) }
        job.cancelAndJoin()
        assertTrue(call.isCanceled())
    }

    private val fixture = Request.Builder().url("https://offline-fixture.invalid/").build()

    private fun syntheticResponse(code: Int, body: String, mime: String = "application/json"): Call =
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code)
                .message("Synthetic response").body(body.toResponseBody(mime.toMediaType())).build()
        }.build().newCall(fixture)
}
