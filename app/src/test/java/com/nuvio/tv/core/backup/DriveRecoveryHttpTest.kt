package com.nuvio.tv.core.backup

import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveRecoveryHttpTest {
    private val identity = DriveRecoveryIdentity("owner", "owner", "permission-id", "client", DRIVE_RECOVERY_OAUTH_SCOPE, "device")
    private val receipt = "A".repeat(43)
    private val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private var actor = "owner"
    private val nonces = mutableSetOf<String>()

    @Test
    fun receiverUsesSignedReadOnlyAdapterAndStopsWhenSessionChanges() = runBlocking {
        val envelope = "encrypted-fixture"
        val revision = recoveryDigest(envelope)
        val operations = mutableListOf<String>()
        val http = client { request ->
            operations += request.getString("operation")
            assertEquals(receipt, request.getString("receipt"))
            when (operations.last()) {
                "verify" -> consentJson(DriveRecoveryRole.RECEIVER)
                "discover" -> JSONObject().put("revision", revision)
                "read" -> JSONObject().put("envelope", envelope)
                else -> error("Unexpected operation")
            }
        }
        val access = http.access(receipt).authorize(DriveRecoveryRole.RECEIVER)
        val reader = http.reader(receipt)
        assertFalse(reader is DriveRecoveryWriter)
        assertEquals(revision, reader.head(access))
        assertEquals(envelope, reader.read(access, revision))
        assertTrue(runCatching { http.writer(receipt).confirm(access, null, revision) }.isFailure)
        actor = "different-owner"
        assertTrue(runCatching { reader.head(access) }.isFailure)
        assertEquals(listOf("verify", "discover", "read"), operations)
        assertEquals(operations.size, nonces.size)
    }

    @Test
    fun publisherSendsExpectedHeadAndRejectsWrongDigestOnReadback() = runBlocking {
        val envelope = "encrypted-fixture"
        val revision = recoveryDigest(envelope)
        val parent = recoveryDigest("head")
        val operations = mutableListOf<String>()
        val http = client { request ->
            operations += request.getString("operation")
            when (operations.last()) {
                "consent" -> {
                    assertEquals(DRIVE_RECOVERY_PURPOSE, request.getString("purpose"))
                    JSONObject().put("receipt", receipt)
                }
                "verify" -> consentJson(DriveRecoveryRole.PUBLISHER)
                "discover" -> JSONObject().put("revision", JSONObject.NULL)
                "create" -> {
                    assertEquals(parent, request.getString("expectedHead"))
                    assertEquals(envelope, request.getString("envelope"))
                    JSONObject().put("ok", true)
                }
                "read" -> JSONObject().put("envelope", "corrupted")
                "revoke" -> JSONObject().put("revoked", true)
                else -> error("Unexpected operation")
            }
        }
        assertEquals(receipt, http.consent("B".repeat(43)))
        val access = http.access(receipt).authorize(DriveRecoveryRole.PUBLISHER)
        val writer = http.writer(receipt)
        assertNull(writer.head(access))
        writer.create(access, parent, revision, envelope)
        assertTrue(runCatching { writer.read(access, revision) }.isFailure)
        http.revoke(receipt)
        assertEquals(listOf("consent", "verify", "discover", "create", "read", "revoke"), operations)
    }

    private fun consentJson(role: DriveRecoveryRole) = JSONObject()
        .put("purpose", DRIVE_RECOVERY_PURPOSE)
        .put("identity", JSONObject().put("actor", identity.actor).put("owner", identity.owner)
            .put("googleAccount", identity.googleAccount).put("oauthClient", identity.oauthClient)
            .put("oauthScope", identity.oauthScope).put("device", identity.device))
        .put("role", role.name).put("profiles", JSONArray(listOf("stable-profile")))
        .put("publisherDevice", if (role == DriveRecoveryRole.PUBLISHER) identity.device else "publisher")
        .put("expiresAtMs", 101)

    private fun client(respond: (JSONObject) -> JSONObject): DriveRecoveryHttp {
        val mock = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer synthetic-session", request.header("Authorization"))
            val raw = Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8()
            val nonce = checkNotNull(request.header("X-Recovery-Nonce"))
            assertTrue(nonces.add(nonce))
            val signature = Base64.getUrlDecoder().decode(request.header("X-Recovery-Proof"))
            val message = listOf(DRIVE_RECOVERY_PURPOSE, request.header("X-Recovery-Device"),
                request.header("X-Recovery-Time"), nonce, raw).joinToString("\n")
            assertTrue(Signature.getInstance("SHA256withRSA").run {
                initVerify(key.public)
                update(message.toByteArray(Charsets.UTF_8))
                verify(signature)
            })
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(respond(JSONObject(raw)).toString().toResponseBody()).build()
        }.build()
        return DriveRecoveryHttp("https://fixture.invalid/recovery".toHttpUrl(), identity,
            { DriveRecoverySession(actor, "synthetic-session", "fixture-pub", "fixture-nuvio") },
            { bytes ->
                Signature.getInstance("SHA256withRSA").run {
                    initSign(key.private)
                    update(bytes)
                    sign()
                }
            }, { 100 }, mock)
    }
}
