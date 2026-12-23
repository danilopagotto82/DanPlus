package com.nuvio.tv.data.trailer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class OfficialTrailerReferenceLookupTest {
    private val work = OfficialTrailerDiscovery.Work("Obra fixture", 2020)
    private val id = "abcdefghijk"
    private val batch = OfficialTrailerKnownReferences(listOf(OfficialTrailerDiscovery.Reference(id)), complete = true)
    private val available = """{"items":[{"id":"$id","snippet":{"title":"Referência sem ano","channelId":"TEST","liveBroadcastContent":"none"},"status":{"embeddable":true,"privacyStatus":"public","madeForKids":false,"uploadStatus":"processed"},"contentDetails":{}}]}"""

    @Test fun unknownLanguageAllowsConsentedSearchAndKeepsTheKnownReference() = runTest {
        val calls = mutableListOf<OfficialTrailerDiscovery.Endpoint>()
        val result = lookupOfficialTrailerReference(work, { batch }, setOf("TEST"), { true }, { true }, {
            calls.add(it.endpoint)
            if (it.endpoint == OfficialTrailerDiscovery.Endpoint.SEARCH) """{"items":[]}""" else available
        }, allowTextSearch = true)
        assertEquals(id, result?.id)
        assertEquals(OfficialTrailerDiscovery.Language.UNKNOWN, result?.language)
        assertEquals(listOf(OfficialTrailerDiscovery.Endpoint.VIDEOS, OfficialTrailerDiscovery.Endpoint.SEARCH), calls)
    }

    @Test fun verifiedBrazilianAudioSuppressesTextSearch() = runTest {
        val calls = mutableListOf<OfficialTrailerDiscovery.Endpoint>()
        val known = batch.copy(references = listOf(OfficialTrailerDiscovery.Reference(id, brazilianLocale = true)))
        val result = lookupOfficialTrailerReference(work, { known }, setOf("TEST"), { true }, { true }, {
            calls.add(it.endpoint)
            available.replace("\"channelId\"", "\"defaultAudioLanguage\":\"pt-BR\",\"channelId\"")
        }, allowTextSearch = true)
        assertEquals(id, result?.id)
        assertEquals(OfficialTrailerDiscovery.Language.BR_AUDIO_METADATA, result?.language)
        assertEquals(listOf(OfficialTrailerDiscovery.Endpoint.VIDEOS), calls)
    }

    @Test fun localeWithoutAudioProofDoesNotBlockConsentedSearch() = runTest {
        val calls = mutableListOf<OfficialTrailerDiscovery.Endpoint>()
        val known = batch.copy(references = listOf(OfficialTrailerDiscovery.Reference(id, brazilianLocale = true)))
        val result = lookupOfficialTrailerReference(work, { known }, setOf("TEST"), { true }, { true }, {
            calls.add(it.endpoint)
            if (it.endpoint == OfficialTrailerDiscovery.Endpoint.SEARCH) """{"items":[]}""" else available
        }, allowTextSearch = true)
        assertEquals(id, result?.id)
        assertEquals(OfficialTrailerDiscovery.Language.UNKNOWN, result?.language)
        assertEquals(listOf(OfficialTrailerDiscovery.Endpoint.VIDEOS, OfficialTrailerDiscovery.Endpoint.SEARCH), calls)
    }

    @Test fun onlyCompleteKnownMissAndOptInCanSpendSearchQuota() = runTest {
        for (body in listOf(null, "{", """{"items":[{}]}""", """{"items":[]}""")) {
            for (complete in listOf(true, false)) {
                for (optIn in listOf(true, false)) {
                    val calls = mutableListOf<OfficialTrailerDiscovery.Endpoint>()
                    lookupOfficialTrailerReference(work, { batch.copy(complete = complete) }, setOf("TEST"),
                        { true }, { true }, {
                            calls.add(it.endpoint)
                            body
                        }, allowTextSearch = optIn)
                    val search = complete && optIn && body == """{"items":[]}"""
                    assertEquals(if (search) 2 else 1, calls.size)
                    if (search) assertEquals(OfficialTrailerDiscovery.Endpoint.SEARCH, calls.last())
                }
            }
        }
    }

    @Test fun cancellationPropagatesAndRevocationPreventsPublication() = runTest {
        var current = true
        val revoked = lookupOfficialTrailerReference(work, { batch }, setOf("TEST"), { current }, { true }, {
            current = false
            available
        }, allowTextSearch = true)
        assertNull(revoked)
        current = true
        try {
            lookupOfficialTrailerReference(work, { batch }, setOf("TEST"), { current }, { true }, {
                throw CancellationException("fixture")
            }, allowTextSearch = true)
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            // Cancellation belongs to the caller.
        }
    }

    @Test fun automaticCatalogPrioritizesValidBrazilianReferenceEvenWithoutAudioMetadata() = runTest {
        val known = batch.copy(references = listOf(OfficialTrailerDiscovery.Reference(id, brazilianLocale = true)))
        var searches = 0
        val calls = mutableListOf<OfficialTrailerDiscovery.Endpoint>()
        val result = brazilianFirstTrailerCatalog(work, { known }, setOf("TEST"),
            { true }, { true }, { calls.add(it.endpoint); available },
            { searches++; emptyList() })
        assertEquals(listOf(id), result?.map { it.id })
        assertEquals(OfficialTrailerDiscovery.Language.UNKNOWN, result?.single()?.language)
        assertEquals(listOf(OfficialTrailerDiscovery.Endpoint.VIDEOS), calls)
        assertEquals(0, searches)
    }

    @Test fun automaticCatalogSearchesOnlyAfterCompletedBrazilianMiss() = runTest {
        val local = batch.copy(references = listOf(OfficialTrailerDiscovery.Reference(id, brazilianLocale = true)))
        for (body in listOf(null, "{", """{"items":[]}""", available)) {
            for (complete in listOf(true, false)) {
                var searches = 0
                brazilianFirstTrailerCatalog(work, { local.copy(complete = complete) }, setOf("TEST"),
                    { true }, { true }, { body }, { searches++; emptyList() })
                assertEquals(if (complete && body == """{"items":[]}""") 1 else 0, searches)
            }
        }
        var fallbackCalls = 0
        val noBrazilian = batch.copy(references = listOf(OfficialTrailerDiscovery.Reference(id)))
        brazilianFirstTrailerCatalog(work, { noBrazilian }, setOf("TEST"), { true },
            { fail("No details necessary without Brazilian refs"); false }, { null },
            { fallbackCalls++; emptyList() })
        assertEquals(1, fallbackCalls)
        brazilianFirstTrailerCatalog(work, { noBrazilian.copy(complete = false) }, setOf("TEST"),
            { true }, { false }, { null }, { fallbackCalls++; emptyList() })
        assertEquals(1, fallbackCalls)
    }

    @Test fun automaticCatalogDoesNotSearchOrPublishAfterRevocation() = runTest {
        var active = true
        val local = batch.copy(references = listOf(OfficialTrailerDiscovery.Reference(id, brazilianLocale = true)))
        val result = brazilianFirstTrailerCatalog(work, { local }, setOf("TEST"),
            { active }, { true }, { active = false; available },
            { fail("Revoked scope cannot search"); emptyList() })
        assertNull(result)
    }

    @Test fun dailyQuotaDoesNotRefundOrResetOnClockRollback() {
        val start = 1_800_000_000_000L
        val full = (1..100).fold("") { previous, _ ->
            requireNotNull(OfficialTrailerQuota.nextReservation(previous, start, OfficialTrailerQuota.SEARCH_LIMIT))
        }
        assertNull(OfficialTrailerQuota.nextReservation(full, start + 1, 100))
        val partial = requireNotNull(OfficialTrailerQuota.nextReservation("", start, 100))
        assertNull(OfficialTrailerQuota.nextReservation(partial, start - 1, 100))
        assertNull(OfficialTrailerQuota.nextReservation("invalid", start, 100))
        val reset = OfficialTrailerQuota.resetAt(start)
        assertNull(OfficialTrailerQuota.nextReservation(full, reset - 1, 100))
        val first = requireNotNull(OfficialTrailerQuota.nextReservation(full, reset, 100))
        assertEquals(1, OfficialTrailerQuota.count(first, reset, 100))
        assertEquals(2, OfficialTrailerQuota.count("$start,$start", start, 100))
        assertEquals(10_000, OfficialTrailerQuota.DETAILS_LIMIT)
    }
}
