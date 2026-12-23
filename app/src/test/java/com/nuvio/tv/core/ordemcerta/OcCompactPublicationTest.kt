package com.nuvio.tv.core.ordemcerta

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class OcCompactPublicationTest {
    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/oc401/FIXTURE_$name.json")).use { it.readBytes() }

    private fun document(name: String) = JsonParser.parseString(fixture(name).decodeToString()).asJsonObject

    private fun markedProduction(doc: JsonObject) = doc.apply {
        addProperty("sourceVersion", "editorial-v1")
        addProperty("fixtureOnly", false)
        addProperty("distributionApproved", true)
    }

    private fun pair(change: (JsonObject) -> Unit = {}): Pair<ByteArray, ByteArray> {
        val body = markedProduction(document("SNAPSHOT"))
        for (element in body.getAsJsonArray("universes")) {
            val universe = element.asJsonObject
            if (!universe["recommendationEvidence"].isJsonNull) {
                universe.addProperty("recommendationEvidence", "approved-editorial-reference")
            }
            for (variant in universe.getAsJsonArray("journeys")) {
                for (row in variant.asJsonObject.getAsJsonArray("entries")) {
                    row.asJsonObject.addProperty("releaseStatus", "released")
                }
            }
        }
        change(body)
        val snapshot = body.toString().encodeToByteArray()
        val hash = ocCompactHash(snapshot)
        val manifest = markedProduction(document("MANIFESTO")).apply {
            addProperty("version", hash)
            addProperty("sha256", hash)
            addProperty("byteLength", snapshot.size)
            addProperty("snapshotFile", "reviewed-snapshot.json")
            addProperty("attribution", "Test attribution for reviewed bytes")
        }.toString().encodeToByteArray()
        return manifest to snapshot
    }

    @Test fun approvalPinsManifestAndFixtureNeverRoutesAsProduction() {
        val (manifest, _) = pair()
        assertTrue(runCatching { OcCompactManifest.read(manifest, emptySet()) }.isFailure)
        val synthetic = fixture("MANIFESTO")
        assertTrue(runCatching { OcCompactManifest.read(synthetic, setOf(ocCompactHash(synthetic))) }.isFailure)
        val approved = setOf(ocCompactHash(manifest))
        val header = OcCompactManifest.read(manifest, approved)
        val source = OcCompactPublication("https://editorial.invalid/oc/manifest.json".toHttpUrl(),
            approved, 5000, 3000)
        assertTrue(source.valid(1000))
        assertFalse(source.valid(5000))
        assertEquals("https://editorial.invalid/oc/reviewed-snapshot.json", source.snapshotUrl(header)?.toString())
        for (bad in listOf("http://editorial.invalid/oc/manifest.json",
            "https://editorial.invalid/oc/manifest.json?key=x", "https://editorial.invalid/family/api/r28-native/manifest.json")) {
            assertFalse(OcCompactPublication(bad.toHttpUrl(), approved, 5000, 3000).valid(1000))
        }
    }

    @Test fun exactBytesCountsAndNeighborsAreRequiredEvenForApprovedManifest() {
        val (manifest, snapshot) = pair()
        val header = OcCompactManifest.read(manifest, setOf(ocCompactHash(manifest)))
        assertTrue(runCatching { OcCompactEditorial.read(header, snapshot + byteArrayOf(10)) }.isFailure)
        val (bad, payload) = pair { doc ->
            doc.getAsJsonArray("universes")[0].asJsonObject.getAsJsonArray("journeys")[0].asJsonObject
                .getAsJsonArray("entries")[0].asJsonObject.addProperty("next", "bad-neighbor")
        }
        assertTrue(runCatching {
            OcCompactEditorial.read(OcCompactManifest.read(bad, setOf(ocCompactHash(bad))), payload)
        }.isFailure)
        val changed = JsonParser.parseString(manifest.decodeToString()).asJsonObject.apply {
            getAsJsonObject("counts").addProperty("positions", 8)
        }.toString().encodeToByteArray()
        assertTrue(runCatching {
            OcCompactEditorial.read(OcCompactManifest.read(changed, setOf(ocCompactHash(changed))), snapshot)
        }.isFailure)
    }

    @Test fun detailAndHistoryUseExactIdentitiesAndOnlyReleasedOccurrencesNavigate() {
        val (manifest, snapshot) = pair { doc ->
            doc.getAsJsonArray("universes")[0].asJsonObject.getAsJsonArray("journeys")[0].asJsonObject
                .getAsJsonArray("entries")[3].asJsonObject.addProperty("releaseStatus", "future")
        }
        val edition = OcCompactEditorial.read(OcCompactManifest.read(manifest, setOf(ocCompactHash(manifest))), snapshot)
        val catalog = edition.catalog("1")
        val route = catalog.openUniverse(OcRouteState("1"), "fixture:alpha")
        val cards = catalog.entries(route.page as OcPage.Journey)
        assertEquals(listOf(1, 2, 3, 4), cards.map { it.position })
        assertEquals(OcNavigation("series", "tt90000000002", 1, 3), cards[1].navigation)
        assertNull(cards[2].navigation)
        assertNull(cards[3].navigation)
        val lookup = checkNotNull(edition.lookup("tmdb:900000001", "movie"))
        assertEquals(cards.take(2), catalog.detailNeighbors(lookup))
        assertNull(edition.lookup("tmdb:900000002", "series"))
        assertEquals(OcPage.Menu, catalog.openLookup(OcRouteState("2"), lookup).page)
    }
    @Test fun privateModeRequiresExactApprovedNonPublicBytesAndRejectsPublicMode() {
        val (publicManifest, publicSnapshot) = pair()
        val snapshot = JsonParser.parseString(publicSnapshot.decodeToString()).asJsonObject.apply {
            addProperty("distributionApproved", false)
            val rows = getAsJsonArray("universes")[0].asJsonObject.getAsJsonArray("journeys")[0].asJsonObject
                .getAsJsonArray("entries")
            rows[0].asJsonObject.addProperty("releaseStatus", "editorial-reference")
            rows[1].asJsonObject.addProperty("releaseStatus", "editorial-reference")
            rows[3].asJsonObject.addProperty("releaseStatus", "future")
        }.toString().encodeToByteArray()
        val digest = ocCompactHash(snapshot)
        val manifest = JsonParser.parseString(publicManifest.decodeToString()).asJsonObject.apply {
            addProperty("distributionApproved", false)
            addProperty("snapshotFile", "SNAPSHOT.json")
            addProperty("version", digest)
            addProperty("sha256", digest)
            addProperty("byteLength", snapshot.size)
        }.toString().encodeToByteArray()
        val allowed = setOf(ocCompactHash(manifest))
        assertTrue(runCatching { OcCompactManifest.read(manifest, allowed) }.isFailure)
        assertTrue(runCatching { OcCompactManifest.read(publicManifest, setOf(ocCompactHash(publicManifest)), privateLocal = true) }.isFailure)
        assertTrue(runCatching { OcCompactManifest.read(manifest, emptySet(), privateLocal = true) }.isFailure)
        val zipBytes = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                for ((name, bytes) in listOf("MANIFESTO.json" to manifest, "SNAPSHOT.json" to snapshot)) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                }
            }
        }.toByteArray()
        val accepted = readOcPrivateArchive(ByteArrayInputStream(zipBytes), allowed)
        assertArrayEquals(manifest, accepted.first)
        assertArrayEquals(snapshot, accepted.second)
        val edition = OcCompactEditorial.read(OcCompactManifest.read(manifest, allowed, privateLocal = true), snapshot)
        val catalog = edition.catalog("1")
        val route = catalog.openUniverse(OcRouteState("1"), "fixture:alpha")
        val cards = catalog.entries(route.page as OcPage.Journey)
        assertNotNull(cards[0].navigation)
        assertNull(cards[1].navigation)
        assertNull(cards[3].navigation)
        assertTrue(runCatching { readOcPrivateArchive(ByteArrayInputStream(zipBytes), emptySet()) }.isFailure)
    }

    @Test fun realPrivateHandoffExactBytesNavigationAndArt() {
        val dir = java.io.File("D:/APK/Evidencias/DanPlus_PosFormatacao_20261209/MEGALOTE_TRES_PRIORIDADES_401_20261213/COMISSIONAMENTO_MINIMO_422/HANDOFF_PRIVADO_ADDON")
        val manifest = java.io.File(dir, "MANIFESTO.json").readBytes()
        val snapshot = java.io.File(dir, "SNAPSHOT.json").readBytes()
        val digest = "2e7d541c2a4546ea4f76018ce073ad03ba52c054924419a2fa52349aa0925157"
        val header = OcCompactManifest.read(manifest, setOf(digest), privateLocal = true)
        assertEquals(30, header.positions)
        assertTrue(runCatching { OcCompactManifest.read(manifest + byteArrayOf(10), setOf(digest), privateLocal = true) }.isFailure)
        assertTrue(runCatching { OcCompactEditorial.read(header, snapshot + byteArrayOf(10)) }.isFailure)
        val edition = OcCompactEditorial.read(header, snapshot)
        val catalog = edition.catalog("1")
        assertEquals(5, catalog.universes().size)
        assertEquals(2, catalog.universes().count { it.artworkReference != null })
        var count = 0
        for (universe in catalog.universes()) {
            val route = catalog.openUniverse(OcRouteState("1"), universe.id)
            val page = route.page as OcPage.Journey
            val cards = catalog.entries(page)
            assertEquals((1..cards.size).toList(), cards.map { it.position })
            assertTrue(cards.all { it.navigation != null })
            assertTrue(cards.all { it.reason == null })
            assertEquals(OcPage.Menu, catalog.openUniverse(OcRouteState("2"), universe.id).page)
            count += cards.size
        }
        assertEquals(30, count)
        val revoked = OcProtectedSession("1", 1, 1, catalog, null, authorizedNow = { false })
        assertNull(ocProtectedRouteState(true, "1", 1, 1, revoked))
        val zip = java.io.File(dir, "ORDEM_CERTA_PRIVADO_1662.zip")
        val (m, b) = zip.inputStream().use { readOcPrivateArchive(it, setOf(digest)) }
        assertArrayEquals(manifest, m); assertArrayEquals(snapshot, b)
    }

    @Test fun fullPrivateR28HandoffExactBytesAndSemantics() {
        val dir = java.io.File("D:/APK/Evidencias/DanPlus_PosFormatacao_20261209/MEGALOTE_TRES_PRIORIDADES_401_20261213/COMISSIONAMENTO_MINIMO_422/HANDOFF_PRIVADO_ADDON_INTEGRAL_R28_RECONCILIADO_20261213")
        val manifest = java.io.File(dir, "MANIFESTO.json").readBytes()
        val snapshot = java.io.File(dir, "SNAPSHOT.json").readBytes()
        val approved = setOf("d00d8ab9728e9bdf692e45074c3ec15335662564443719c6cac527353a3abb32")
        assertEquals(5800959, snapshot.size)
        assertEquals("4744553b7a0db689d44e9f7bc39d7e8df095b999083852b9b0118754a0541555", ocCompactHash(snapshot))
        assertTrue(runCatching { OcCompactManifest.read(manifest, approved) }.isFailure)
        assertTrue(runCatching { OcCompactManifest.read(manifest, emptySet(), privateLocal = true) }.isFailure)
        assertTrue(runCatching { OcCompactManifest.read(manifest + byteArrayOf(10), approved, privateLocal = true) }.isFailure)
        val header = OcCompactManifest.read(manifest, approved, privateLocal = true)
        assertEquals(116, header.universes); assertEquals(417, header.journeys); assertEquals(4884, header.positions)
        assertTrue(runCatching { OcCompactEditorial.read(header, snapshot + byteArrayOf(10)) }.isFailure)
        val edition = OcCompactEditorial.read(header, snapshot)
        val catalog = edition.catalog("1")
        assertEquals(116, catalog.universes().size)
        assertEquals(39, catalog.universes().count { it.artworkReference != null })
        var positions = 0; var navigable = 0; var future = 0; var episodes = 0; var alternatives = 0
        for (u in catalog.universes()) {
            val options = catalog.alternatives(u.id)
            alternatives += options.size
            for (journey in options) {
                val cards = catalog.entries(OcPage.Journey(u.id, journey.id))
                assertTrue(cards.map { it.position } == (1..cards.size).toList())
                assertTrue(cards.all { it.reason == null })
                positions += cards.size
                navigable += cards.count { it.navigation != null }
                episodes += cards.count { it.navigation?.episode != null }
                future += cards.count { it.releaseStatus == "upcoming" && it.navigation == null }
            }
            assertEquals(OcPage.Menu, catalog.openUniverse(OcRouteState("2"), u.id).page)
        }
        assertEquals(417, alternatives); assertEquals(4884, positions)
        assertEquals(4229, navigable); assertEquals(1909, episodes); assertEquals(12, future)
        val session = OcProtectedSession("1", 1, 1, catalog, null, authorizedNow = { false })
        assertNull(ocProtectedRouteState(true, "1", 1, 1, session))
        val zip = java.io.File(dir, "ORDEM_CERTA_PRIVADO_INTEGRAL_1662.zip")
        val (m, b) = zip.inputStream().use { readOcPrivateArchive(it, approved) }
        assertArrayEquals(manifest, m); assertArrayEquals(snapshot, b)
    }

}
