package com.nuvio.tv.data.trailer

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialTrailerAutoCatalogConsentTest {
    @Test
    fun authorizedAccessWithGeneralConsentEnablesAutomaticDiscoveryAndRespectsExpiry() = runBlocking {
        val searchBody = """
            {
              "items": [
                {
                  "id": { "videoId": "abcDEF12345" },
                  "snippet": {
                    "title": "Fixture Movie Official Trailer",
                    "channelId": "UC1234567890123456789012",
                    "channelTitle": "Official Studio"
                  }
                }
              ]
            }
        """.trimIndent()
        val detailsBody = """
            {
              "kind": "youtube#videoListResponse",
              "items": [
                {
                  "id": "abcDEF12345",
                  "snippet": {
                    "title": "Fixture Movie Official Trailer",
                    "channelId": "UC1234567890123456789012",
                    "channelTitle": "Official Studio",
                    "defaultAudioLanguage": "pt-BR",
                    "liveBroadcastContent": "none"
                  },
                  "status": {
                    "embeddable": true,
                    "privacyStatus": "public",
                    "madeForKids": false,
                    "uploadStatus": "processed"
                  },
                  "contentDetails": {
                    "duration": "PT2M15S"
                  }
                }
              ]
            }
        """.trimIndent()

        val client = OfficialTrailerApiClient { req ->
            when (req.endpoint) {
                OfficialTrailerDiscovery.Endpoint.SEARCH -> searchBody
                OfficialTrailerDiscovery.Endpoint.VIDEOS -> detailsBody
            }
        }
        val access = OfficialTrailerAccess(
            profileId = "1",
            profileRevision = 7L,
            expiresAtElapsedMs = 60_000L,
            approvedChannels = emptySet(),
            textSearchAllowed = true,
            client = client,
            generalConsent = true
        )
        assertTrue(access.generalConsent)
        assertTrue(access.textSearchAllowed)

        val owner = OfficialTrailerUiOwner("1", 7L, "tt1234567", 1L, "movie")
        assertTrue(access.admits(owner, 10_000L))
        assertFalse(access.admits(owner, 60_000L))
        assertFalse(access.admits(owner.copy(profileId = "2"), 10_000L))

        val found = access.searchGeneral(
            work = OfficialTrailerDiscovery.Work("Fixture Movie", 2026),
            query = OfficialTrailerDiscovery.Query.TRAILER,
            authorized = { true },
            reserve = { true }
        )
        assertNotNull(found)
        assertEquals(1, found!!.size)
        assertEquals("abcDEF12345", found.first().id)

        // When quota reserve refuses, searchGeneral returns null without crashing
        val denied = access.searchGeneral(
            work = OfficialTrailerDiscovery.Work("Another Movie", 2026),
            query = OfficialTrailerDiscovery.Query.TEASER,
            authorized = { true },
            reserve = { false }
        )
        assertNull(denied)
    }
}
