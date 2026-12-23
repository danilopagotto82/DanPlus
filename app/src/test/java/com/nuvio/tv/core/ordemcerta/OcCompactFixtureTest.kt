package com.nuvio.tv.core.ordemcerta

import org.junit.Assert.*
import org.junit.Test

class OcCompactFixtureTest {
    private fun bytes(file: String) = requireNotNull(javaClass.getResourceAsStream("/oc401/$file.json")).use { it.readBytes() }
    private val manifest = bytes("FIXTURE_MANIFESTO")
    private val snapshot = bytes("FIXTURE_SNAPSHOT")
    private val session = OcSession("fixture", true)

    @Test fun isolatedRoutesPreserveOrderReferencesAndExactEpisodes() {
        val fixture = OcCompactFixture.read(session, manifest, snapshot)
        val catalog = fixture.catalog
        val initial = OcRouteState(session.profileId)
        val state = catalog.openUniverse(initial, "fixture:alpha")
        assertEquals(OcPage.Journey("fixture:alpha", "r99:fixture-alpha:path-0"), state.page)
        val cards = catalog.entries(state.page as OcPage.Journey)
        assertEquals(listOf(1, 2, 3, 4), cards.map { it.position })
        assertTrue(cards.all { it.navigation == null && it.poster == null && it.backdrop == null })
        assertEquals(cards.take(2), ocNeighbors(cards, cards.first().id))
        assertEquals(cards.takeLast(3), ocNeighbors(cards, cards[2].id))
        assertEquals(cards.takeLast(2), ocNeighbors(cards, cards.last().id))
        assertNotEquals(cards.first().id, cards.last().id)
        assertEquals(fixture.entries.getValue(cards.first().id)["contentId"], fixture.entries.getValue(cards.last().id)["contentId"])
        assertEquals(2, fixture.occurrences.getValue(OcNavigation("series", "tt90000000002", 1, 3)).size)
        assertNull(fixture.occurrences[OcNavigation("series", "tt90000000002", 1, 4)])
        assertEquals("fixture:alpha", state.back().focusByPage[OcPage.Menu])
        assertNull(catalog.universePlan("fixture:beta")?.defaultJourneyId)
        assertTrue(catalog.alternatives("fixture:beta").single().title.contains("lancamento"))
        assertEquals(OcPage.Menu, catalog.openUniverse(initial.changeProfile("other"), "fixture:alpha").page)
    }

    @Test fun failClosedAndNeverInterpretCompactAsPrivate() {
        val denied = session.copy(authorized = false)
        assertTrue(runCatching { OcCompactFixture.read(denied, manifest, snapshot) }.isFailure)
        assertTrue(runCatching { OcCompactFixture.read(session, manifest, snapshot.copyOf(snapshot.size - 1)) }.isFailure)
        assertTrue(runCatching { OcCompactFixture.read(session, manifest, snapshot.clone().apply { this[3] = 0 }) }.isFailure)
        assertTrue(runCatching { OcCompactFixture.read(session, manifest.clone().apply { this[3] = 0 }, snapshot) }.isFailure)
        val cache = OcMemoryCache()
        val query = OcQuery(OcKind.GROUPS)
        val consumer = OcContractConsumer(OcMockTransport { _, _, _, _, _ ->
            OcResponse(200, "application/json", snapshot.decodeToString())
        }, cache)
        assertEquals(OcResult.AuthRequired, consumer.load(denied, query))
        assertEquals(OcResult.Unavailable, consumer.load(session, query))
        assertNull(cache.read(session.profileId, query))
    }

    @Test fun continuityDoesNotSkipEditorialReferences() {
        val ref = OcCardModel("r", "Reference")
        val movie = OcCardModel("m", "Movie", navigation = OcNavigation("movie", "tt1", null, null))
        val history = OcProfileHistory("fixture", emptyList())
        assertNull(ocJourneyProgress("fixture", history, listOf(ref, movie))!!.next)
    }
}
