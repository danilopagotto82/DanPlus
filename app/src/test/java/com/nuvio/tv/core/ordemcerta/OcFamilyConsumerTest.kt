package com.nuvio.tv.core.ordemcerta

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

/** Synthetic wire fixtures for the client boundary. */
class OcFamilyConsumerTest {
    private val profile = OcFamilyProfile("fixture-profile", 4, 9)
    private val version = "a".repeat(64)
    private val source = "b".repeat(64)
    private val universe = "fixture-universe"
    private val variant = "r0:fixture"
    private val journey = """{"variantId":"$variant","parentUniverseId":"$universe","title":"Fixture journey","total":1}"""
    private val entry = """{"entryId":"fixture-occurrence","contentId":"fixture-content","title":"Fixture item","position":1,"type":"movie","precision":"title","ids":{"imdb":"tt0000000"},"navigation":null,"reason":"Fixture reason"}"""
    private val lookup = OcQuery(OcKind.LOOKUP, provider = "imdb", type = "movie", id = "tt0000000")

    private fun grant() = OcFamilyGrant(
        "fixture-principal", profile.id, profile.revision, 1000, version, source, setOf(universe)
    )

    private class FixtureProvider(initial: OcFamilyGrant?) : OcFamilyProvider {
        override val activeGrant = MutableStateFlow(initial)
        var calls = 0
        lateinit var page: (OcKind, String?, Map<String, String>) -> OcResponse
        override fun get(grant: OcFamilyGrant, kind: OcKind, variantId: String?, parameters: Map<String, String>): OcResponse {
            assertSame(activeGrant.value, grant)
            calls++
            return page(kind, variantId, parameters)
        }
    }

    private fun page(kind: OcKind, edition: String = version, approved: Boolean = false,
        parent: String = universe, sourceVersion: String = source): OcResponse {
        val rows = when (kind) {
            OcKind.GROUPS -> """{"id":"$parent","title":"Fixture group","journeyIds":["$variant"]}"""
            OcKind.JOURNEYS -> journey
            OcKind.DETAIL -> entry
            OcKind.LOOKUP -> """{"variantId":"$variant","parentUniverseId":"$parent","title":"Fixture journey","current":$entry,"defaultForDetails":true}"""
        }
        val detail = journey.replace(universe, parent)
        val chronology = if (kind == OcKind.DETAIL) ""","chronology":$detail""" else ""
        return OcResponse(200, "application/json", """{"schemaVersion":2,"distributionApproved":$approved,"version":"$edition","sourceVersion":"$sourceVersion","total":1,"offset":0,"limit":20,"nextOffset":null,"items":[$rows],"attribution":{"name":"TMDB","notice":"Fixture only"}$chronology}""")
    }

    @Test fun missingGrantMismatchedProfileRevisionAndExpiryNeverCallTransport() {
        val issued = grant()
        val provider = FixtureProvider(null)
        var scope = profile
        var now = 0L
        val reader = OcFamilyConsumer(provider, issued, profile, { scope }, { now })
        assertNull(reader.catalog())
        provider.activeGrant.value = issued
        scope = profile.copy(revision = 5)
        assertNull(reader.catalog())
        scope = profile
        now = 1000
        assertNull(reader.catalog())
        assertEquals(0, provider.calls)
    }

    @Test fun scopedPrivateEditionReusesRoutesAndCacheWhileGrantIsLive() {
        val issued = grant()
        val provider = FixtureProvider(issued)
        provider.page = { kind, id, params ->
            assertEquals(version, params["version"])
            if (kind == OcKind.DETAIL) assertEquals(variant, id)
            page(kind)
        }
        val reader = OcFamilyConsumer(provider, issued, profile, { profile }, { 0 })
        val catalog = requireNotNull(reader.catalog())
        val selected = requireNotNull(reader.lookup(catalog, lookup))
        assertEquals(OcPage.Journey(universe, variant),
            ocEntryState(true, profile.id, profile.revision, profile.historyGeneration, selected,
                "detail", "tt0000000", "movie")?.page)
        assertNull(catalog.catalog.entries(OcPage.Journey(universe, variant)).single().navigation)
        provider.page = { _, _, _ -> OcResponse(503, "application/json", "{}") }
        assertNotNull(reader.catalog())
        provider.activeGrant.value = grant()
        assertNull(reader.catalog())
        assertNull(ocProtectedRouteState(true, profile.id, profile.revision, profile.historyGeneration, selected))
    }

    @Test fun rejectsOtherEditionSourcePublicDistributionAndForeignScope() {
        fun invalid(kind: OcKind, response: OcResponse) {
            val issued = grant()
            val provider = FixtureProvider(issued)
            provider.page = { requested, _, _ -> if (requested == kind) response else page(requested) }
            val reader = OcFamilyConsumer(provider, issued, profile, { profile }, { 0 })
            assertNull(reader.catalog())
        }
        invalid(OcKind.GROUPS, page(OcKind.GROUPS, edition = "c".repeat(64)))
        invalid(OcKind.GROUPS, page(OcKind.GROUPS, sourceVersion = "c".repeat(64)))
        invalid(OcKind.GROUPS, page(OcKind.GROUPS, approved = true))
        invalid(OcKind.GROUPS, page(OcKind.GROUPS, parent = "fixture-other"))
        invalid(OcKind.DETAIL, page(OcKind.DETAIL, parent = "fixture-other"))
        invalid(OcKind.GROUPS, page(OcKind.GROUPS).let {
            it.copy(body = it.body.replace("\"schemaVersion\":2", "\"schemaVersion\":1"))
        })
    }

    @Test fun redirectRevokesExistingPresentationWithoutReusingCachedCatalog() {
        val issued = grant()
        val provider = FixtureProvider(issued)
        provider.page = { kind, _, _ -> page(kind) }
        val reader = OcFamilyConsumer(provider, issued, profile, { profile }, { 0 })
        val session = requireNotNull(reader.catalog())
        provider.page = { _, _, _ -> OcResponse(302, "text/html", "<html>fixture login</html>") }
        assertNull(reader.lookup(session, lookup))
        assertTrue(reader.revocations.value)
        assertFalse(session.authorizedNow())
        val calls = provider.calls
        assertNull(reader.catalog())
        assertEquals(calls, provider.calls)
    }

    @Test fun revocationMidPageAnd409CannotPublishAMixedEdition() {
        val issued = grant()
        val provider = FixtureProvider(issued)
        val reader = OcFamilyConsumer(provider, issued, profile, { profile }, { 0 })
        provider.page = { _, _, _ -> OcResponse(409, "application/json", "{}") }
        assertNull(reader.catalog())
        assertEquals(2, provider.calls)
        provider.page = { kind, _, _ ->
            provider.activeGrant.value = null
            page(kind)
        }
        assertNull(reader.catalog())
        assertEquals(3, provider.calls)
    }
}
