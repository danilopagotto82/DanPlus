package com.nuvio.tv.core.scout.ask

import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.net.URI
import java.security.SecureRandom

private const val MAX_BODY_BYTES = 16 * 1024
private const val TOKEN_HEADER = "x-ask-token"

data class AskPhoneKeyStatus(val provider: AskProvider, val hasKey: Boolean, val model: String)

data class AskPhoneState(
    val selected: AskProvider,
    val active: AskProvider?,
    val providers: List<AskPhoneKeyStatus>,
    val testMessage: String?,
    val testGood: Boolean
)

internal fun newAskPhoneToken(): String {
    val bytes = ByteArray(16).also(SecureRandom()::nextBytes)
    return bytes.joinToString("") { "%02x".format(it) }
}

/**
 * VN03B session offer. Only a specifically approved first-party HTTPS portal may
 * receive this visual QR fragment. The sealed reply is entered locally on the TV;
 * the legacy HTTP endpoint remains blocked.
 */
internal class AskPhonePairingOffer(
    val sessionId: String,
    val provider: AskProvider,
    val keyMaterial: ByteArray
) {
    override fun toString(): String = "AskPhonePairingOffer(redacted)"
}

internal const val ASK_PAIRING_MAX_REPLY = 4608

/** No implicit Nuvio/login fallback, cleartext, query parameters or certificate exceptions. */
internal fun approvedAskPairingPortal(raw: String): String? {
    return runCatching {
    val uri = URI(raw.trim())
    val host = uri.host ?: return@runCatching null
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.rawQuery != null ||
        uri.rawFragment != null || uri.rawPath != "/ask-pairing" || uri.port !in listOf(-1, 443) ||
        !host.matches(Regex("[A-Za-z0-9-]+(?:[.][A-Za-z0-9-]+)+")) ||
        host.substringAfterLast('.').all { it.isDigit() } ||
        host.equals("nuvio.tv", true) || host.endsWith(".nuvio.tv", true)) return@runCatching null
    uri.toASCIIString()
    }.getOrNull()
}

private fun ByteArray.pairingHex(): String = joinToString("") { "%02x".format(it) }
internal fun AskPhonePairingOffer.portalQr(approvedPortal: String): String? {
    val portal = approvedAskPairingPortal(approvedPortal) ?: return null
    return "$portal#dp1.$sessionId.${provider.id}.${keyMaterial.pairingHex()}"
}

internal fun askPhonePairingAad(sessionId: String, provider: AskProvider): ByteArray =
    credentialPairingAad(sessionId, provider.id)

/** Compatibility wrapper: same owner, provider, expiry and confirmation contract. */
internal class AskPhonePairingSession private constructor(
    private val provider: AskProvider,
    private val shared: CredentialPairingSession
) {
    fun offer(currentOwner: AskKeyOwner?, nowMs: Long): AskPhonePairingOffer? =
        shared.offer(currentOwner,nowMs)?.let { AskPhonePairingOffer(it.sessionId,provider,it.keyMaterial) }
    fun accept(currentOwner: AskKeyOwner?, nowMs: Long, approvedOnTv: Boolean,
               offeredSessionId: String, nonce: ByteArray, ciphertext: ByteArray): AskConfig? =
        shared.accept(currentOwner,nowMs,approvedOnTv,offeredSessionId,nonce,ciphertext)?.let { AskConfig(provider,it) }
    fun acceptReply(currentOwner: AskKeyOwner?, nowMs: Long, approvedOnTv: Boolean, reply: String): AskConfig? =
        shared.acceptReply(currentOwner,nowMs,approvedOnTv,reply)?.let { AskConfig(provider,it) }
    fun revoke() = shared.revoke()
    companion object {
        internal const val TTL_MS = CredentialPairingSession.TTL_MS
        fun issue(owner: AskKeyOwner, provider: AskProvider, nowMs: Long): AskPhonePairingSession? {
            val target = CredentialPairingTarget.forAsk(provider) ?: return null
            return CredentialPairingSession.issue(owner,target,nowMs)?.let { AskPhonePairingSession(provider,it) }
        }
    }
}

/**
 * Runs only while the Ask screen is open. The code in the QR is needed for every request, so another
 * device on the network cannot add a key or a question; a stored key is never sent back out.
 */
class AskPhoneServer(
    private val token: String,
    private val page: () -> String,
    private val state: () -> AskPhoneState,
    private val onKey: (AskConfig) -> Boolean,
    private val onQuestion: (String) -> Unit,
    private val logo: () -> ByteArray?,
    port: Int
) : NanoHTTPD(port) {
    private val json = Json { ignoreUnknownKeys = true }

    override fun serve(session: IHTTPSession): Response {
        // Legacy HTTP is not an authenticated encrypted channel. Never expose forms,
        // accept secrets/questions, or disclose profile state on it.
        if (session.method == Method.GET && session.uri == "/") {
            return if (session.parameters["t"]?.firstOrNull() == token)
                html("<!doctype html><meta charset=utf-8><p>Secure pairing unavailable. Use the TV.</p>").closing()
            else forbidden()
        }
        return forbidden()
    }

    @Suppress("unused")
    private fun serveLegacy(session: IHTTPSession): Response {
        if (session.method == Method.GET && session.uri == "/") {
            return if (session.parameters["t"]?.firstOrNull() == token) html(page()) else forbidden()
        }
        if (session.method == Method.GET && session.uri == "/logo.png") {
            if (session.parameters["t"]?.firstOrNull() != token) return forbidden()
            val bytes = logo() ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found").closing()
            return newFixedLengthResponse(Response.Status.OK, "image/png", ByteArrayInputStream(bytes), bytes.size.toLong())
        }
        if (session.headers[TOKEN_HEADER] != token) return forbidden()
        return when {
            session.method == Method.GET && session.uri == "/api/state" -> ok(stateJson(state()).toString())
            session.method == Method.POST && session.uri == "/api/key" -> handleKey(session)
            session.method == Method.POST && session.uri == "/api/question" -> handleQuestion(session)
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found").closing()
        }
    }

    private fun handleKey(session: IHTTPSession): Response {
        val body = readBody(session) ?: return badRequest()
        val config = parseAskPhoneKey(body) ?: return badRequest()
        return if (onKey(config)) ok("""{"status":"saved"}""") else badRequest()
    }

    private fun handleQuestion(session: IHTTPSession): Response {
        val body = readBody(session) ?: return badRequest()
        val question = body.text("question")?.trim()?.take(ASK_MAX_QUESTION).orEmpty()
        if (question.isEmpty()) return badRequest()
        onQuestion(question)
        return ok("""{"status":"asked"}""")
    }

    private fun readBody(session: IHTTPSession): JsonObject? {
        val length = session.headers["content-length"]?.toIntOrNull() ?: return null
        if (length !in 1..MAX_BODY_BYTES) return null
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = session.inputStream.read(buffer, offset, length - offset)
            if (read <= 0) break
            offset += read
        }
        if (offset != length) return null
        return runCatching {
            json.parseToJsonElement(String(buffer, 0, offset, StandardCharsets.UTF_8)).jsonObject
        }.getOrNull()
    }

    private fun html(body: String) = newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", body)
    private fun ok(body: String) = newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", body)
    private fun forbidden() = newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Scan the code on the TV again").closing()
    private fun badRequest() = newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json; charset=utf-8", """{"error":"bad request"}""").closing()

    /** A refused request's body may be unread, and would be taken for the next request on the same connection. */
    private fun Response.closing(): Response = apply {
        addHeader("connection", "close")
        addHeader("Cache-Control", "no-store")
        addHeader("Referrer-Policy", "no-referrer")
    }

    companion object {
        fun startOnAvailablePort(
            token: String,
            page: () -> String,
            state: () -> AskPhoneState,
            onKey: (AskConfig) -> Boolean,
            onQuestion: (String) -> Unit,
            logo: () -> ByteArray? = { null },
            startPort: Int = 8103,
            maxAttempts: Int = 10
        ): AskPhoneServer? {
            for (port in startPort until startPort + maxAttempts) {
                try {
                    return AskPhoneServer(token, page, state, onKey, onQuestion, logo, port).also { it.start(SOCKET_READ_TIMEOUT, false) }
                } catch (_: Exception) {
                }
            }
            return null
        }
    }
}

private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

internal fun parseAskPhoneKey(body: JsonObject): AskConfig? {
    val provider = AskProvider.fromId(body.text("provider")) ?: return null
    val key = body.text("key")?.trim().orEmpty()
    if (key.isEmpty() || key.length > 1024 || key.any { it.code !in 33..126 }) return null
    if (provider != AskProvider.OTHER) return AskConfig(provider, key)
    val model = body.text("model")?.trim().orEmpty().take(200)
    val baseUrl = body.text("baseUrl")?.trim().orEmpty().take(500)
    if (model.isEmpty() || !isAllowedAskBase(baseUrl)) return null
    return AskConfig(provider, key, model, baseUrl)
}

internal fun stateJson(state: AskPhoneState): JsonObject = buildJsonObject {
    put("selected", state.selected.id)
    state.active?.let { put("active", it.id) }
    state.testMessage?.let { put("test", it) }
    put("testGood", state.testGood)
    putJsonArray("providers") {
        state.providers.forEach {
            addJsonObject {
                put("id", it.provider.id)
                put("hasKey", it.hasKey)
                put("model", it.model)
            }
        }
    }
}
