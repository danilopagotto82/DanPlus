package com.nuvio.tv.core.ordemcerta

import okhttp3.HttpUrl.Companion.toHttpUrl
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class OcConventionalCatalogTest {
    @Test fun conventionalBearerRoutesOnly() {
        val origin = OcCompactRemoteBinding.origin
        val root = origin.toString().trimEnd('/') + OC_COMPACT_FAMILY_PATH
        val version = "a".repeat(64)
        assertTrue(ocFamilyCatalogUrl((root + "/manifest.json").toHttpUrl(), origin))
        assertTrue(ocFamilyCatalogUrl((root + "/catalog/all/oc.family." + version + ".r18:bond:official/skip=20.json").toHttpUrl(), origin))
        assertFalse(ocFamilyCatalogUrl((root + "/snapshot").toHttpUrl(), origin))
        assertFalse(ocFamilyCatalogUrl((root + "/manifest.json?x=1").toHttpUrl(), origin))
        assertFalse(ocFamilyCatalogUrl("https://example.invalid/family/api/oc-compact/v1/manifest.json".toHttpUrl(), origin))
        assertFalse(ocFamilyCatalogUrl(origin.resolve("/admin/api/r27-native")!!, origin))
    }

    @Test fun anonymousUrlsDoNotAcceptCredentialsAdminOrOtherHosts() {
        val m = requireNotNull(ocAnonymousManifestUrl(OC_ANONYMOUS_CANDIDATE))
        assertTrue(ocAnonymousReadUrl(m,m))
        assertFalse(ocAnonymousReadUrl(m.resolve("/admin/api/r27-native")!!,m))
        assertFalse(ocAnonymousReadUrl("https://other.invalid/addon/oc/v1/manifest.json".toHttpUrl(),m))
        assertNull(ocAnonymousManifestUrl(OC_ANONYMOUS_CANDIDATE + "?token=x"))
        assertNull(ocAnonymousManifestUrl(OC_ANONYMOUS_CANDIDATE.replace("https:","http:")))
    }

    @Test fun manifestKeepsEditorialIdentitiesAndRejectsHomeExposure() {
        val v = "a".repeat(64)
        val src = OcCompactRemoteBinding.sourceHash
        val raw = """{"id":"br.danplus.ordemcerta.family","version":"0.5.0-rc.1","resources":["catalog"],"catalogs":[{"id":"oc.family.$v.r18:fixture:main","type":"all","pageSize":20,"showInHome":false,"oc":{"universeId":"fixture","variantId":"r18:fixture:main","total":2}}],"oc":{"contract":"oc-r28-family-addon-v1","schemaVersion":2,"version":"$v","sourceVersion":"$src","distributionApproved":false,"visibility":"private","metadataPolicy":"resolve-in-danplus","counts":{"universes":1,"journeys":1,"positions":2},"universes":[{"id":"fixture","title":"Fixture","journeyIds":["r18:fixture:main"]}],"journeys":[{"variantId":"r18:fixture:main","parentUniverseId":"fixture","title":"Fixture journey","total":2}],"attribution":{"name":"TMDB","notice":"Fixture","additional":[{"name":"TVmaze"}]}}}"""
        val m = ocReadConventionalManifest(raw, v)
        val anonymous = raw.replace("\"visibility\":\"private\"","\"visibility\":\"anonymous-read\"")
        assertEquals(m.catalogIds, ocReadConventionalManifest(anonymous,v,anonymous=true).catalogIds)
        assertTrue(runCatching { ocReadConventionalManifest(anonymous,v) }.isFailure)
        assertTrue(runCatching { ocReadConventionalManifest(raw,v,anonymous=true) }.isFailure)
        assertEquals(1, m.catalogIds.size)
        assertEquals(2, m.totals["r18:fixture:main"])
        assertTrue(runCatching { ocReadConventionalManifest(raw.replace("\"showInHome\":false","\"showInHome\":true"),v) }.isFailure)
        assertTrue(runCatching { ocReadConventionalManifest(raw,"b".repeat(64)) }.isFailure)
        val catalog = OcIsolatedCatalog("fixture",m.groups,m.journeys,emptyMap(),alwaysOverview=true)
        val page = OcPage.Journey("fixture","r18:fixture:main")
        assertFalse(catalog.hasJourney(page.variantId))
        val entries = (1..2).map { n -> JsonParser.parseString(
            """{"entryId":"ep$n","contentId":"ep$n","title":"Fixture episode","position":$n,"type":"episode","precision":"episode","ids":{"imdb":"tt12345","tmdb":42},"season":1,"episode":$n,"reason":"Fixture reason","navigation":{"type":"series","id":"tt12345","season":1,"episode":$n}}"""
        ).asJsonObject }
        val chronology = JsonParser.parseString("""{"variantId":"r18:fixture:main","parentUniverseId":"fixture","total":2}""").asJsonObject
        val detail = OcSnapshot(v,src,m.groups.attribution,entries,chronology)
        OcContractConsumer({ _,_,_,_,_ -> OcResponse(403,"","") }).validateSnapshot(OcQuery(OcKind.DETAIL,page.variantId),detail)
        val firstPage = JsonParser.parseString(
            """{"skip":0,"nextSkip":null,"total":2,"navigableTotal":2}"""
        ).asJsonObject
        val complete = ocCompleteArtworkPage(m, page, firstPage, chronology, entries, 2)
        assertNotNull(complete)
        assertNull(ocCompleteArtworkPage(m, page, firstPage, chronology, entries.take(1), 1))
        val partial = firstPage.deepCopy().apply { addProperty("nextSkip", 1) }
        assertNull(ocCompleteArtworkPage(m, page, partial, chronology, entries, 2))
        assertNull(ocCompleteArtworkPage(m, page.copy(universeId = "other"), firstPage, chronology, entries, 2))
        assertTrue(catalog.acceptJourney("fixture",page.variantId,requireNotNull(complete)))
        assertEquals(listOf(1,2),catalog.entries(page).map { it.navigation?.episode })
        assertEquals(listOf("ep1","ep2"),catalog.entries(page).map { it.id })
    }
}
