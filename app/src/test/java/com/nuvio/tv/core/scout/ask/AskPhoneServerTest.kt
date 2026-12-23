package com.nuvio.tv.core.scout.ask

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertNull

private const val TOKEN = "good-token"
private const val KEY = "sk-phone-SECRET-987"

class AskPhoneServerTest {
    private val keys = mutableListOf<AskConfig>()
    private val questions = mutableListOf<String>()
    private val state = AskPhoneState(
        AskProvider.GROQ,
        AskProvider.GROQ,
        listOf(AskPhoneKeyStatus(AskProvider.GROQ, true, "")),
        "The key works.",
        true
    )
    private val server = AskPhoneServer.startOnAvailablePort(
        token = TOKEN,
        page = { "<html>page</html>" },
        state = { state },
        onKey = { keys += it; true },
        onQuestion = { questions += it },
        startPort = java.net.ServerSocket(0).use { it.localPort }
    )!!

    @After
    fun stop() = server.stop()

    private fun call(path: String, token: String? = null, body: String? = null): Pair<Int, String> {
        val connection = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
        token?.let { connection.setRequestProperty("x-ask-token", it) }
        if (body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = connection.responseCode
        val stream = if (code < 400) connection.inputStream else connection.errorStream
        return code to stream.bufferedReader().readText()
    }

    @Test
    fun `the page needs the code from the QR`() {
        assertEquals(403, call("/").first)
        assertEquals(403, call("/?t=wrong").first)
        val (code, body) = call("/?t=$TOKEN")
        assertEquals(200, code)
        assertFalse(body.contains("<input"))
        assertFalse(body.contains("/api/key"))
        assertFalse(body.contains(KEY))
    }

    @Test
    fun `nothing can be read or sent without the code`() {
        assertEquals(403, call("/api/state").first)
        assertEquals(403, call("/api/key", body = """{"provider":"groq","key":"$KEY"}""").first)
        assertEquals(403, call("/api/key", "wrong", """{"provider":"groq","key":"$KEY"}""").first)
        assertEquals(403, call("/api/question", body = """{"question":"hello"}""").first)
        assertTrue(keys.isEmpty())
        assertTrue(questions.isEmpty())
    }

    @Test
    fun `http refuses even a valid token for key and profile state`() {
        assertEquals(403, call("/api/key", TOKEN, """{"provider":"groq","key":"$KEY","model":"","baseUrl":""}""").first)
        assertTrue(keys.isEmpty())
        val (code, body) = call("/api/state", TOKEN)
        assertEquals(403, code)
        assertFalse(body.contains(KEY))
        assertFalse(body.contains("The key works."))
    }

    @Test
    fun `http refuses questions and malformed input before callbacks`() {
        assertEquals(403, call("/api/question", TOKEN, """{"question":"  Filme wie Inception  "}""").first)
        assertEquals(403, call("/api/question", TOKEN, """{"question":"   "}""").first)
        assertEquals(403, call("/api/question", TOKEN, "not json").first)
        assertEquals(403, call("/api/key", TOKEN, """{"provider":"groq","key":"bad key"}""").first)
        assertEquals(403, call("/api/other", TOKEN).first)
        assertTrue(keys.isEmpty())
        assertTrue(questions.isEmpty())
    }

    @Test
    fun `the phone page holds the code, every service and no key`() {
        val prefs = mockk<SharedPreferences>()
        every { prefs.getString(any(), any()) } returns null
        val resources = mockk<Resources>(relaxed = true)
        every { resources.configuration } returns mockk<Configuration>(relaxed = true)
        val context = mockk<Context>()
        every { context.getSharedPreferences(any(), any()) } returns prefs
        every { context.resources } returns resources
        every { context.getString(any()) } returns "text </script> \"quoted\""
        every { context.getString(any(), *anyVararg()) } returns "text with arg"
        val html = AskPhonePage.html(context, TOKEN, startOnKey = true)
        assertTrue(html.contains(TOKEN))
        AskProvider.entries.forEach { assertTrue(html.contains("\"${it.id}\"")) }
        assertFalse(html.contains(KEY))
        val script = html.substringAfter("<script>").substringBefore("</script>")
        assertFalse(script.contains("</script"))
        System.getenv("ASK_PAGE_DUMP")?.let { File(it).writeText(html) }
    }
}

/** Isolated fixtures; no real keys, HTTP routes, vault writes or provider requests. */
class AskPhonePairingSessionTest {
    private val owner = AskKeyOwner(1, 7L, "fixture-profile", 3L)
    private val provider = AskProvider.GROQ
    private val now = 1_000L
    private val nonce = ByteArray(12) { it.toByte() }

    private fun issue() = requireNotNull(AskPhonePairingSession.issue(owner, provider, now))

    private fun encrypt(offer: AskPhonePairingOffer, payload: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(offer.keyMaterial, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(askPhonePairingAad(offer.sessionId, offer.provider))
        return cipher.doFinal(payload.toByteArray(Charsets.UTF_8))
    }

    @Test fun approvedSelectedProviderIsAcceptedExactlyOnce() {
        val session = issue()
        val offer = requireNotNull(session.offer(owner, now))
        val sealed = encrypt(offer, """{"provider":"groq","key":"fixture-key"}""")
        offer.keyMaterial.fill(0)
        assertNull(session.accept(owner, now, false, offer.sessionId, nonce, sealed))
        assertEquals("fixture-key", session.accept(owner, now, true, offer.sessionId, nonce, sealed)?.key)
        assertNull(session.accept(owner, now, true, offer.sessionId, nonce, sealed))
        assertNull(session.offer(owner, now))
    }

    @Test fun expiryProfileChangeAndRevocationFailClosed() {
        val expired = issue()
        assertNull(expired.offer(owner, now + AskPhonePairingSession.TTL_MS))
        val different = issue()
        assertNull(different.offer(owner.copy(revision = 8L), now))
        assertNull(different.offer(owner, now))
        val revoked = issue()
        revoked.revoke()
        assertNull(revoked.offer(owner, now))
        assertNull(AskPhonePairingSession.issue(owner, AskProvider.OTHER, now))
    }

    @Test fun tamperingIsRejectedAndConsumesTheAttempt() {
        val session = issue()
        val offer = requireNotNull(session.offer(owner, now))
        val sealed = encrypt(offer, """{"provider":"groq","key":"fixture-key"}""")
        offer.keyMaterial.fill(0)
        sealed[0] = (sealed[0].toInt() xor 1).toByte()
        assertNull(session.accept(owner, now, true, offer.sessionId, nonce, sealed))
        assertNull(session.offer(owner, now))
    }

    @Test fun wrongProviderAndUnexpectedFieldsNeverReachTheVault() {
        for (payload in listOf(
            """{"provider":"gemini","key":"fixture-key"}""",
            """{"provider":"groq","key":"fixture-key","question":"unexpected"}"""
        )) {
            val session = issue()
            val offer = requireNotNull(session.offer(owner, now))
            val sealed = encrypt(offer, payload)
            offer.keyMaterial.fill(0)
            assertNull(session.accept(owner, now, true, offer.sessionId, nonce, sealed))
            assertNull(session.offer(owner, now))
        }
    }

    @Test fun portalIsExplicitHttpsAndReplyRequiresTvApproval() {
        for (url in listOf("http://danplus.example/ask-pairing", "https://nuvio.tv/ask-pairing",
            "https://danplus.example/ask-pairing?x=1", "https://danplus.example/link",
            "https://user@danplus.example/ask-pairing", "https://127.0.0.1/ask-pairing")) {
            assertNull(approvedAskPairingPortal(url))
        }
        val session = issue()
        val offer = requireNotNull(session.offer(owner, now))
        val portal = "https://danplus.example/ask-pairing"
        assertTrue(requireNotNull(offer.portalQr(portal)).startsWith("$portal#dp1.${offer.sessionId}.groq."))
        val sealed = encrypt(offer, """{"provider":"groq","key":"fixture-key"}""")
        offer.keyMaterial.fill(0)
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        val reply = "dp1.${offer.sessionId}.${hex(nonce)}.${hex(sealed)}"
        assertNull(session.acceptReply(owner, now, false, reply))
        assertEquals("fixture-key", session.acceptReply(owner, now, true, reply)?.key)
        assertNull(session.acceptReply(owner, now, true, reply))
    }

    @Test fun malformedUiReplyRevokesWithoutSaving() {
        val session = issue()
        assertNull(session.acceptReply(owner, now, true, "dp1.bad"))
        assertNull(session.offer(owner, now))
    }

    @Test fun sessionBindingAndOwnerCheckRejectOtherOffers() {
        val first = issue()
        val second = issue()
        val offer = requireNotNull(first.offer(owner, now))
        val secondOffer = requireNotNull(second.offer(owner, now))
        val sealed = encrypt(offer, """{"provider":"groq","key":"fixture-key"}""")
        offer.keyMaterial.fill(0)
        secondOffer.keyMaterial.fill(0)
        assertNull(second.accept(owner, now, true, offer.sessionId, nonce, sealed))
        assertNull(second.accept(owner, now, true, secondOffer.sessionId, nonce, sealed))
        assertNull(first.accept(owner.copy(historyGeneration = 4L), now, true, offer.sessionId, nonce, sealed))
        assertNull(first.offer(owner, now))
    }
}
