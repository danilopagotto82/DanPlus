package com.nuvio.tv.core.backup

import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

internal class DriveRecoveryHttp(
    private val endpoint: HttpUrl,
    private val identity: DriveRecoveryIdentity,
    private val session: () -> DriveRecoverySession?,
    private val sign: (ByteArray) -> ByteArray,
    private val now: () -> Long = System::currentTimeMillis,
    client: OkHttpClient = OkHttpClient()
) {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(30, TimeUnit.SECONDS).build()
    private val random = SecureRandom()

    init {
        require(endpoint.isHttps && endpoint.username.isEmpty() && endpoint.password.isEmpty() &&
            endpoint.fragment == null && endpoint.query == null)
        require(identity.actor == identity.owner && identity.oauthScope == DRIVE_RECOVERY_OAUTH_SCOPE)
        require(identity.device.matches(Regex("[A-Za-z0-9_-]{1,256}")))
    }

    suspend fun consent(approval: String): String {
        require(validReceipt(approval))
        val response = call(JSONObject().put("operation", "consent").put("purpose", DRIVE_RECOVERY_PURPOSE)
            .put("approval", approval))
        check(response.length() == 1)
        return response.getString("receipt").also { check(validReceipt(it)) }
    }

    suspend fun revoke(receipt: String) {
        check(call(body("revoke", receipt)).get("revoked") == true)
    }

    fun access(receipt: String) = DriveRecoveryAccess(receipt, { identity.takeIf { current() != null } }, { token ->
        val json = call(body("verify", token))
        check(json.length() == 6)
        val verified = json.getJSONObject("identity")
        check(verified.length() == 6)
        val profiles = json.getJSONArray("profiles")
        check(profiles.length() in 1..32)
        val ids = (0 until profiles.length()).map { profiles.get(it) as String }.toSet()
        check(ids.size == profiles.length())
        DriveRecoveryConsent(
            json.get("purpose") as String,
            DriveRecoveryIdentity(
                verified.get("actor") as String, verified.get("owner") as String, verified.get("googleAccount") as String,
                verified.get("oauthClient") as String, verified.get("oauthScope") as String, verified.get("device") as String
            ),
            ids, DriveRecoveryRole.valueOf(json.get("role") as String),
            json.get("publisherDevice") as String, (json.get("expiresAtMs") as Number).toLong()
        )
    }, now)

    fun reader(receipt: String): DriveRecoveryReader = readerFor(receipt, DriveRecoveryRole.RECEIVER)

    fun writer(receipt: String): DriveRecoveryWriter = object : DriveRecoveryWriter,
        DriveRecoveryReader by readerFor(receipt, DriveRecoveryRole.PUBLISHER) {
        override suspend fun create(consent: DriveRecoveryConsent, expectedHead: String?, revision: String, envelope: String) {
            require(envelope.toByteArray(Charsets.UTF_8).size <= PortableBackupEnvelope.MAX_FILE_BYTES)
            mutation("create", consent, expectedHead, revision) { put("envelope", envelope) }
        }

        override suspend fun confirm(consent: DriveRecoveryConsent, expectedHead: String?, revision: String) {
            mutation("confirm", consent, expectedHead, revision) {}
        }

        private suspend fun mutation(
            operation: String, consent: DriveRecoveryConsent, expectedHead: String?, revision: String,
            fill: JSONObject.() -> Unit
        ) {
            checkBinding(consent, DriveRecoveryRole.PUBLISHER)
            require(expectedHead == null || recoveryRevisionId.matches(expectedHead))
            val request = body(operation, receipt).put("revision", checkedRevision(revision))
                .put("expectedHead", expectedHead ?: JSONObject.NULL).apply(fill)
            check(call(request).get("ok") == true)
        }
    }

    private fun readerFor(receipt: String, role: DriveRecoveryRole): DriveRecoveryReader {
        require(validReceipt(receipt))
        return object : DriveRecoveryReader {
            override suspend fun head(consent: DriveRecoveryConsent): String? {
                checkBinding(consent, role)
                val json = call(body("discover", receipt))
                val head = json.get("revision")
                return if (head == JSONObject.NULL) null else checkedRevision(head as String)
            }

            override suspend fun read(consent: DriveRecoveryConsent, revision: String): String {
                checkBinding(consent, role)
                val response = call(body("read", receipt).put("revision", checkedRevision(revision)), MAX_RESPONSE)
                val envelope = response.get("envelope") as String
                check(envelope.toByteArray(Charsets.UTF_8).size <= PortableBackupEnvelope.MAX_FILE_BYTES &&
                    recoveryDigest(envelope) == revision)
                return envelope
            }
        }
    }

    private fun checkBinding(consent: DriveRecoveryConsent, role: DriveRecoveryRole) {
        require(consent.identity == identity && consent.role == role && consent.expiresAtMs > now())
    }

    private fun body(operation: String, receipt: String): JSONObject {
        require(validReceipt(receipt))
        return JSONObject().put("operation", operation).put("receipt", receipt)
    }

    private fun validReceipt(value: String) = value.matches(Regex("[A-Za-z0-9_-]{43}"))
    private fun checkedRevision(value: String) = value.also { require(recoveryRevisionId.matches(it)) }
    private fun current() = session()?.takeIf { it.actor == identity.actor }

    private suspend fun call(body: JSONObject, maxBytes: Long = 16_384L): JSONObject = withContext(Dispatchers.IO) {
        val auth = checkNotNull(current())
        val raw = body.toString()
        val timestamp = now().toString()
        val nonce = ByteArray(32).also(random::nextBytes).toByteString().base64Url().trimEnd('=')
        val message = listOf(DRIVE_RECOVERY_PURPOSE, identity.device, timestamp, nonce, raw).joinToString("\n")
        val proof = sign(message.toByteArray(Charsets.UTF_8))
        check(proof.size == 256)
        val request = Request.Builder().url(endpoint).header("Authorization", "Bearer " + auth.bearer)
            .header("apikey", auth.publishable).header("X-Nuvio-Publishable-Key", auth.nuvioKey)
            .header("X-Recovery-Device", identity.device).header("X-Recovery-Time", timestamp)
            .header("X-Recovery-Nonce", nonce).header("X-Recovery-Proof", proof.toByteString().base64Url().trimEnd('='))
            .post(raw.toRequestBody("application/json".toMediaType())).build()
        http.newCall(request).execute().use { response ->
            check(auth.matches(current()) && response.isSuccessful)
            val source = checkNotNull(response.body).source()
            check(!source.request(maxBytes + 1))
            JSONObject(source.readUtf8())
        }
    }

    private companion object {
        const val MAX_RESPONSE = PortableBackupEnvelope.MAX_FILE_BYTES + 16_384L
    }
}

internal class DriveRecoverySession(
    val actor: String, val bearer: String, val publishable: String, val nuvioKey: String
) {
    fun matches(other: DriveRecoverySession?) =
        other != null && actor == other.actor && bearer == other.bearer &&
            publishable == other.publishable && nuvioKey == other.nuvioKey
}
