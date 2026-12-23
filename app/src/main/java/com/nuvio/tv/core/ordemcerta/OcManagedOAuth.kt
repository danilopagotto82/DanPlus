package com.nuvio.tv.core.ordemcerta

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.nuvio.tv.core.network.PrivateAdapterHttp
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** Provisioned from the approved public-client registration. No discovery guesses or client secret. */
internal class OcOAuthRegistration(
    val authorizationEndpoint: HttpUrl,
    val tokenEndpoint: HttpUrl,
    val clientId: String,
    val callbackUri: String,
    val resource: HttpUrl,
    val verifiedPublicClientS256: Boolean
) {
    // Retain the existing HTTPS constructor for the historical schema-2 path.
    constructor(authorizationEndpoint: HttpUrl, tokenEndpoint: HttpUrl, clientId: String,
        callback: HttpUrl, resource: HttpUrl, verifiedPublicClientS256: Boolean) :
        this(authorizationEndpoint, tokenEndpoint, clientId, callback.toString(), resource, verifiedPublicClientS256)

    val isCompactNative: Boolean get() = callbackUri == OcNativeOAuthReturn.URI_EXACT

    private fun callbackUsable(): Boolean = if (isCompactNative) {
        resource.host == "ordem-certa-danplus-lab.danilopagotto2013.workers.dev" &&
            resource.encodedPath == OC_COMPACT_FAMILY_PATH + "/manifest"
    } else {
        callbackUri.toHttpUrlOrNull()?.let { ocCleanHttps(it) && it.toString() == callbackUri } == true &&
            resource.encodedPath in setOf("/", OC_FAMILY_PATH, OC_FAMILY_PATH + "/")
    }

    fun usable(): Boolean = verifiedPublicClientS256 &&
        clientId.matches(Regex("[A-Za-z0-9._~-]{1,256}")) &&
        listOf(authorizationEndpoint, tokenEndpoint, resource).all(::ocCleanHttps) &&
        resource.port == 443 && callbackUsable() &&
        authorizationEndpoint != tokenEndpoint && callbackUri != authorizationEndpoint.toString() && callbackUri != tokenEndpoint.toString()

    fun matchesOrigin(origin: HttpUrl): Boolean =
        usable() && ocCleanHttps(origin) && origin.port == 443 && origin.encodedPath == "/" &&
            resource.scheme == origin.scheme && resource.host == origin.host && resource.port == origin.port

    internal fun authorizationUrl(state: String, challenge: String): HttpUrl =
        authorizationEndpoint.newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", callbackUri)
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", challenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("resource", resource.toString())
            .build()

    internal fun tokenForm(code: String, verifier: String): FormBody =
        FormBody.Builder().add("grant_type", "authorization_code")
            .add("client_id", clientId)
            .add("redirect_uri", callbackUri)
            .add("resource", resource.toString())
            .add("code", code).add("code_verifier", verifier).build()
}

internal const val OC_COMPACT_FAMILY_PATH = "/family/api/oc-compact/v1"

internal fun ocCleanHttps(url: HttpUrl): Boolean = url.isHttps && url.username.isEmpty() &&
    url.password.isEmpty() && url.query == null && url.fragment == null

internal fun JsonObject.ocText(name: String): String? = get(name)?.takeIf {
    it.isJsonPrimitive && it.asJsonPrimitive.isString
}?.asString

internal fun JsonObject.ocLong(name: String): Long? = get(name)?.takeIf {
    it.isJsonPrimitive && it.asJsonPrimitive.isNumber
}?.asString?.toLongOrNull()

internal fun ocJson(raw: String?): JsonObject? {
    if (raw == null) return null
    return try { JsonParser.parseString(raw).asJsonObject } catch (_: RuntimeException) { null }
}

// Cloudflare Managed OAuth documents opaque access tokens prefixed by "oauth:".
internal fun ocOpaqueTokenAllowed(token: String): Boolean =
    token.matches(Regex("(?:oauth:)?[A-Za-z0-9._~+/-]{16,4096}={0,2}")) &&
        !token.removePrefix("oauth:").matches(Regex("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"))

internal class OcOpaqueSession private constructor(private val value: String, val expiresAt: Long, internal val refreshValue: String?) {
    fun authenticate(builder: Request.Builder): Request.Builder = builder.header("Authorization", "Bearer " + value)

    companion object {
        fun fromTokenResponse(body: String?, previousRefresh: String? = null): OcOpaqueSession? {
            val json = ocJson(body) ?: return null
            val token = json.ocText("access_token") ?: return null
            val expiresIn = json.ocLong("expires_in") ?: return null
            if (!"Bearer".equals(json.ocText("token_type"), ignoreCase = true) || expiresIn !in 1..86400 ||
                !ocOpaqueTokenAllowed(token)) return null
            val refresh = if (json.has("refresh_token")) {
                json.ocText("refresh_token")?.takeIf { it.matches(Regex("[!-~]{16,4096}")) } ?: return null
            } else previousRefresh
            return OcOpaqueSession(token, SystemClock.elapsedRealtime() + expiresIn * 1000, refresh)
        }
    }
}

internal class OcManagedOAuth private constructor(
    private val registration: OcOAuthRegistration,
    private val state: String,
    private val verifier: String,
    private val expiresAt: Long
) {
    private val used = AtomicBoolean()

    fun browserIntent(): Intent {
        val challenge = base64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val url = registration.authorizationUrl(state, challenge)
        return Intent(Intent.ACTION_VIEW, Uri.parse(url.toString())).addCategory(Intent.CATEGORY_BROWSABLE)
    }

    suspend fun finish(callback: HttpUrl, current: () -> Boolean): OcOpaqueSession? {
        if (!current() || SystemClock.elapsedRealtime() >= expiresAt || callback.fragment != null ||
            registration.isCompactNative || callback.newBuilder().query(null).build().toString() != registration.callbackUri ||
            callback.queryParameterNames != setOf("state", "code")) return null
        val returnedState = callback.queryParameterValues("state").singleOrNull() ?: return null
        val code = callback.queryParameterValues("code").singleOrNull() ?: return null
        if (!MessageDigest.isEqual(state.toByteArray(), returnedState.toByteArray()) ||
            code.length !in 1..2048 || code.any { it !in '!'..'~' }) return null
        return exchangeCode(code, current)
    }

    fun matchesNativeReturn(raw: String): Boolean = registration.isCompactNative &&
        !used.get() && SystemClock.elapsedRealtime() < expiresAt && OcNativeOAuthReturn.code(raw, state) != null

    suspend fun finishNative(raw: String, current: () -> Boolean): OcOpaqueSession? {
        if (!current() || !matchesNativeReturn(raw)) return null
        val code = OcNativeOAuthReturn.code(raw, state) ?: return null
        return exchangeCode(code, current)
    }

    private suspend fun exchangeCode(code: String, current: () -> Boolean): OcOpaqueSession? {
        if (!current() || SystemClock.elapsedRealtime() >= expiresAt || !used.compareAndSet(false, true)) return null
        val form = registration.tokenForm(code, verifier)
        if (!current()) return null
        val call = PrivateAdapterHttp.call(Request.Builder().url(registration.tokenEndpoint)
            .header("Accept", "application/json").post(form).build())
        val response = PrivateAdapterHttp.exchange(call, 32 * 1024) ?: return null
        return if (current() && response.code == 200) OcOpaqueSession.fromTokenResponse(response.body) else null
    }

    companion object {
        fun begin(registration: OcOAuthRegistration): OcManagedOAuth? {
            if (!registration.usable()) return null
            val random = SecureRandom()
            fun nonce() = base64(ByteArray(32).also(random::nextBytes))
            return OcManagedOAuth(registration, nonce(), nonce(), SystemClock.elapsedRealtime() + 300_000L)
        }

        private fun base64(bytes: ByteArray): String =
            Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
}
