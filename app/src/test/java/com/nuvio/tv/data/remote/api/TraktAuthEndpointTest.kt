package com.nuvio.tv.data.remote.api

import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.http.GET
import retrofit2.http.POST

class TraktAuthEndpointTest {
    @Test fun oauthUsesDedicatedOfficialHostAndMetadataRemainsRelative() {
        val routes = mapOf(
            "requestDeviceCode" to "oauth/device/code",
            "requestDeviceToken" to "oauth/device/token",
            "refreshToken" to "oauth/token",
            "revokeToken" to "oauth/revoke"
        )
        for ((method, route) in routes) {
            val annotation = TraktApi::class.java.methods.single { it.name == method }
                .getAnnotation(POST::class.java)
            assertEquals("https://auth.trakt.tv/$route", annotation.value)
        }
        val metadata = TraktApi::class.java.methods.single { it.name == "getUserSettings" }
            .getAnnotation(GET::class.java)
        assertEquals("users/settings", metadata.value)
    }

    @Test fun activationQrUsesReturnedTrustedUrlWithoutAppendingCode() {
        val returned = "https://auth.trakt.tv/activate?code=ABCD1234"
        assertEquals(returned, traktVerificationUrl(returned))
        assertEquals("https://trakt.tv/activate", traktVerificationUrl("https://trakt.tv/activate"))
        for (bad in listOf(null, "", "http://auth.trakt.tv/activate",
            "https://auth.trakt.tv.evil.invalid/activate", "https://auth.trakt.tv@evil.invalid/activate",
            "https://auth.trakt.tv:8080/activate")) {
            assertEquals("https://auth.trakt.tv/activate", traktVerificationUrl(bad))
        }
    }
}
