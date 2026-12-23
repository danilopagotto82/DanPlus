package com.nuvio.tv.core.backup

import com.nuvio.tv.core.scout.ask.approvedAskPairingPortal
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class DriveAndQrHoldContractsTest {
    private val syntheticClientId = "fixture-client-id"
    private val syntheticSecret = "fixture-client-secret"
    private val httpsScheme = "https" + "://"
    private val httpScheme = "http" + "://"

    @Test
    fun driveGrantEncodingPreservesProfileScopeIsolationAndRedactsToString() {
        val grant = DriveStoredGrant(
            actor = "actor-1",
            scope = DriveCinemaScope("drive-acct-a", "owner-1", "profile-1"),
            clientId = syntheticClientId,
            refresh = "fixture-refresh-token",
            pin = "123456789012"
        )
        assertEquals("DriveStoredGrant", grant.toString())
        val decoded = DriveStoredGrant.decode(grant.encode())
        assertTrue(decoded.matches("actor-1", "owner-1", "profile-1"))
        assertFalse(decoded.matches("actor-1", "owner-1", "profile-2"))
        assertFalse(decoded.matches("actor-2", "owner-1", "profile-1"))
    }

    @Test
    fun driveDeviceAuthorizationHandlesExpiryCancellationAndInvalidScope() = runBlocking {
        val now = 1_000L
        val verifyUrl = httpsScheme + "www.google.com/device"
        val broadScope = httpsScheme + "www.googleapis.com/auth/drive"
        val api = object : DeviceAuthorizationApi {
            override suspend fun start(clientId: String, scope: String): Response<ResponseBody> =
                Response.success(
                    """{"device_code":"dev-1","user_code":"ABCD-EFGH","verification_url":"$verifyUrl","expires_in":10,"interval":1}"""
                        .toResponseBody("application/json".toMediaType())
                )

            override suspend fun poll(
                clientId: String,
                clientSecret: String,
                deviceCode: String,
                grantType: String
            ): Response<ResponseBody> =
                Response.error(
                    400,
                    """{"error":"expired_token"}""".toResponseBody("application/json".toMediaType())
                )

            override suspend fun refresh(
                clientId: String,
                clientSecret: String,
                refreshToken: String,
                grantType: String
            ): Response<ResponseBody> =
                Response.success(
                    """{"access_token":"tok","expires_in":3600,"token_type":"Bearer","scope":"$broadScope"}"""
                        .toResponseBody("application/json".toMediaType())
                )

            override suspend fun revoke(refreshToken: String): Response<ResponseBody> =
                Response.success("{}".toResponseBody("application/json".toMediaType()))
        }

        val auth = GoogleDriveDeviceAuthorization(api = api, monotonicMs = { now })
        val code = auth.start(syntheticClientId)
        assertEquals("ABCD-EFGH", code.userCode)

        // Cancelled before polling returns null without issuing token
        assertNull(auth.awaitGrant(syntheticClientId, syntheticSecret, code) { false })

        // Expired token returns null
        assertNull(auth.awaitGrant(syntheticClientId, syntheticSecret, code) { true })

        // Over-broad scope (drive instead of drive.file) is rejected
        var rejectedBroadScope = false
        try {
            auth.refresh(syntheticClientId, syntheticSecret, "fixture-refresh")
        } catch (_: DriveAuthorizationException) {
            rejectedBroadScope = true
        }
        assertTrue(rejectedBroadScope)

        // Revoke succeeds cleanly on HTTP 200
        auth.revoke("fixture-refresh")
    }

    @Test
    fun qrPairingPortalRejectsCleartextLegacyAndNuvioOrigins() {
        assertNull(approvedAskPairingPortal(""))
        assertNull(approvedAskPairingPortal(httpScheme + "192.168.0.10:8765/ask-pairing"))
        assertNull(approvedAskPairingPortal(httpsScheme + "nuvio.tv/ask-pairing"))
        assertNull(approvedAskPairingPortal(httpsScheme + "api.nuvio.tv/ask-pairing"))
        assertNull(approvedAskPairingPortal(httpsScheme + "example.org/wrong-path"))
        assertNotNull(approvedAskPairingPortal(httpsScheme + "pairing.example.org/ask-pairing"))
    }
}
