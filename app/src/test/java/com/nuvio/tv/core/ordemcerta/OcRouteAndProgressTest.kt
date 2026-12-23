package com.nuvio.tv.core.ordemcerta

import com.google.gson.JsonParser
import com.nuvio.tv.domain.model.WatchedItem
import org.junit.Assert.*
import org.junit.Test

class OcRouteAndProgressTest {
    @Test fun narrativeDetailPreviewNeverChoosesReleaseAndUsesLongestProvenEditorial() {
        val g = snap("""{"id":"g","title":"G","journeyIds":["release","long","short"]}""")
        val js = snap(
            """{"variantId":"release","title":"Release","parentUniverseId":"g","basis":"release"}""",
            """{"variantId":"long","title":"Long","parentUniverseId":"g","basis":"editorial"}""",
            """{"variantId":"short","title":"Short","parentUniverseId":"g","basis":"editorial"}""")
        val c = OcIsolatedCatalog("a", g, js, emptyMap())
        fun hit(id: String, total: Int) = com.google.gson.JsonObject().apply {
            addProperty("variantId", id); addProperty("parentUniverseId", "g"); addProperty("total", total)
            add("current", com.google.gson.JsonObject().apply { addProperty("entryId", "entry"); addProperty("position", 1) })
        }
        val release = hit("release", 13)
        val long = hit("long", 5)
        val short = hit("short", 3)
        assertEquals(long, ocNarrativeDetailChoice(c, listOf(release, short, long)))
        assertNull(ocNarrativeDetailChoice(c, listOf(release)))
        assertNull(ocNarrativeDetailChoice(c, listOf(long, hit("short", 5))))
        assertNull(ocNarrativeDetailChoice(c, listOf(hit("long", 0))))
    }

    @Test fun cinematecaFilterPreservesVisibleShelfOrderAndIdentity() {
        val first = OcCardModel("a", "A M\u00famia")
        val second = OcCardModel("b", "007")
        val shelves = listOf(OcShelf("recommended:0", "Cronologias", listOf(first, second)))
        assertEquals(shelves, ocFilterMenuShelves(shelves, " ", emptyMap()))
        assertEquals(listOf(first), ocFilterMenuShelves(shelves, "mumia", emptyMap()).single().cards)
        assertEquals(listOf(second), ocFilterMenuShelves(shelves, "ordem de lancamento",
            mapOf("b" to listOf("Ordem de lan\u00e7amento"))).single().cards)
        assertTrue(ocFilterMenuShelves(shelves, "hidden", mapOf("foreign" to listOf("hidden"))).isEmpty())
        assertEquals("recommended:0", ocFilterMenuShelves(shelves, "007", emptyMap()).single().id)
    }

    @Test fun searchRequiresAnExplicitIndexAndCurrentSession() {
        val closed = OcProtectedSession("a",7L,3L,catalog(),null)
        val session = closed.copy(searchableUniverseIds = setOf("g"))
        assertEquals(0, closed.searchUniverses("G").size)
        assertEquals(0, session.searchUniverses(" ").size)
        assertEquals("g", session.searchUniverses("g").single().id)
        assertNull(ocEntryState(true, "a",7L,3L,closed,"search","g"))
        assertNull(ocEntryState(false, "a",7L,3L,session,"search","g"))
        assertNull(ocEntryState(true, "a",7L,4L,session,"search","g"))
        assertEquals(OcPage.Universe("g"), ocEntryState(true, "a",7L,3L,session,"search","g")?.page)
    }

    private fun obj(s:String)=JsonParser.parseString(s).asJsonObject
    private val v="a".repeat(64)
    private val s="b".repeat(64)
    private fun snap(vararg items:String)=OcSnapshot(v,s,obj("""{"name":"TMDB"}"""),items.map(::obj),null)
    private val groups=snap("""{"id":"g","title":"G","journeyIds":["j1","j2"]}""")
    private val journeys=snap("""{"variantId":"j1","title":"One","parentUniverseId":"g"}""",
        """{"variantId":"j2","title":"Two","parentUniverseId":"g"}""")
    private val detail=snap("""{"entryId":"e1","title":"Film","position":1}""").copy(chronology=obj("""{"variantId":"j1"}"""))
    private fun catalog()=OcIsolatedCatalog("a",groups,journeys,mapOf("j1" to detail))
    @Test fun representativeArtworkUsesFirstNavigableReleasedEntry() {
        val future = OcCardModel("future", "Future", navigation = OcNavigation("movie", "tt1", null, null), releaseStatus = "upcoming")
        val reference = OcCardModel("ref", "Reference")
        val film = OcCardModel("film", "Film", navigation = OcNavigation("movie", "tt2", null, null))
        assertEquals(film, ocArtworkRepresentative(sequenceOf(future, reference, film)))
        assertNull(ocArtworkRepresentative(sequenceOf(future, reference)))
    }
    @Test fun representativePrefersMemberWithValidLandscape() {
        val film = OcCardModel("first", "First", navigation = OcNavigation("movie", "tt1", null, null))
        val art = film.copy(id = "second", backdrop = "https://image.tmdb.org/t/p/w780/valid.jpg")
        val wrong = film.copy(id = "invalid", backdrop = "https://invalid.example/foreign.jpg")
        assertEquals(art, ocArtworkRepresentative(sequenceOf(film, wrong, art)))
    }
    @Test fun themeAndDurationUseOnlyAvailableEvidence() {
            val a = OcCardModel("a", "A", reason = "Uma saga de espionagem.")
            val b = OcCardModel("b", "B", reason = "Uma história.")
            assertEquals("Espionagem", ocEditorialTheme(a))
            assertEquals("Outros universos", ocEditorialTheme(b))
            assertNull(ocRuntimeTotal(listOf(a, b), mapOf("a" to 90)))
            assertEquals(200L, ocRuntimeTotal(listOf(a, b), mapOf("a" to 90, "b" to 110)))
            assertEquals(110L, ocRuntimeTotal(listOf(a, b), mapOf("b" to 110), setOf("a")))
        }
        @Test fun indexedPlansPreserveSingleLookupAndRejectDuplicates() {
        val indexed = ocUniversePlans(groups, journeys)
        assertEquals(ocUniversePlan(groups, journeys, "g"), indexed["g"])
        assertTrue(ocUniversePlans(groups.copy(items = groups.items + groups.items), journeys).isEmpty())
        assertTrue(ocUniversePlans(groups, journeys.copy(items = journeys.items + journeys.items)).isEmpty())
        assertTrue(ocUniversePlans(groups, journeys.copy(version = "c".repeat(64))).isEmpty())
    }
    @Test fun sameCatalogReusesDerivedModelsWithoutCrossProfileState() {
        val first = catalog()
        assertSame(first.universes(), first.universes())
        assertSame(first.signatureShelves(), first.signatureShelves())
        assertSame(first.universePlan("g"), first.universePlan("g"))
        val second = OcIsolatedCatalog("b", groups, journeys, emptyMap())
        assertNotSame(first.universes(), second.universes())
        assertTrue(second.entries(OcPage.Journey("g", "j1")).isEmpty())
    }
    @Test fun routePreservesFocusAndRejectsForeignVariant() {
        val c=catalog();val initial=OcRouteState("a")
        val u=c.openUniverse(initial,"g")
        assertEquals(OcPage.Universe("g"),u.page)
        assertEquals(u,c.openJourney(u,"foreign"))
        val j=c.openJourney(u,"j1")
        assertEquals("e1",c.entries(j.page as OcPage.Journey).single().id)
        assertEquals("j1",j.back().focusByPage[j.back().page])
        assertEquals("g",j.back().back().focusByPage[OcPage.Menu])
        assertEquals(OcRouteState("b"),j.changeProfile("b"))
    }
    @Test fun lookupOnlyExplicitOccurrence() {
        val c=catalog()
        val hit=snap("""{"variantId":"j1","parentUniverseId":"g","defaultForDetails":true,"current":{"entryId":"e1"}}""")
        val r=c.openLookup(OcRouteState("a"),hit)
        assertEquals(OcPage.Journey("g","j1"),r.page)
        assertEquals("e1",r.focusByPage[r.page])
        assertEquals(OcPage.Menu,c.openLookup(OcRouteState("a"),hit.copy(version="c".repeat(64))).page)
        assertEquals(OcPage.Menu,c.openLookup(OcRouteState("b"),hit).page)
    }
    @Test fun conflictingContentCannotReuseAnOccurrence() {
        val target = detail.detached()
        target.items.single().addProperty("contentId","one")
        val c = OcIsolatedCatalog("a",groups,journeys,mapOf("j1" to target))
        val hit = snap("""{"variantId":"j1","parentUniverseId":"g","defaultForDetails":true,"current":{"entryId":"e1","contentId":"two","position":1}}""")
        assertTrue(c.detailNeighbors(hit).isEmpty())
        hit.items.single().getAsJsonObject("current").addProperty("contentId","one")
        assertEquals(listOf("e1"), c.detailNeighbors(hit).map { it.id })
    }

    @Test fun staleOrForeignJourneyRejected() {
        assertTrue(catalog().entries(OcPage.Journey("other","j1")).isEmpty())
        val c=OcIsolatedCatalog("a",groups,journeys,mapOf("j1" to detail.copy(version="c".repeat(64))))
        assertTrue(c.entries(OcPage.Journey("g","j1")).isEmpty())
    }
    @Test fun progressIsExactAndProfileScoped() {
        val ep=OcCardModel("ep","Episode",navigation=OcNavigation("series","tt1",1,2))
        val film=OcCardModel("film","Film",navigation=OcNavigation("movie","tt2",null,null))
        val season=OcCardModel("season","Season",navigation=OcNavigation("series","tt1",1,null))
        val ref=OcCardModel("ref","Reference")
        val history=OcProfileHistory("a",listOf(WatchedItem("tt1","series","Wrong episode",1,1,1),
            WatchedItem("tt2","movie","Film",watchedAt=1)))
        val cards=listOf(film,ep,season,ref)
        val p=ocJourneyProgress("a",history,cards)!!
        assertEquals(1,p.completed);assertEquals(2,p.trackable);assertEquals(4,p.total)
        assertEquals(ep,p.next)
        assertEquals(setOf("film"),p.watchedEntries)
        assertEquals(setOf("film","repeat"),ocJourneyProgress("a",history,cards + film.copy(id="repeat"))?.watchedEntries)
        assertNull(ocJourneyProgress("b",history,cards))
        assertNull(ocDetailIntent(ref))
    }
    @Test fun protectedRouteRejectsDisabledMissingAndStaleSessions() {
        val session = OcProtectedSession("a", 7L, 3L, catalog(), null)
        assertNull(ocProtectedRouteState(false, "a", 7L, 3L, session))
        assertNull(ocProtectedRouteState(true, "a", 7L, 3L, null))
        assertNull(ocProtectedRouteState(true, "b", 7L, 3L, session))
        assertNull(ocProtectedRouteState(true, "a", 8L, 3L, session))
        assertNull(ocProtectedRouteState(true, "a", 7L, 4L, session))
        assertNull(ocProtectedRouteState(true, "a", 7L, 3L,
            session.copy(history = OcProfileHistory("b", emptyList()))))
        assertEquals(OcRouteState("a"), ocProtectedRouteState(true, "a", 7L, 3L, session))
    }
    @Test fun protectedRouteRestoresExplicitLookupOnly() {
        val hit=snap("""{"variantId":"j1","parentUniverseId":"g","defaultForDetails":true,"current":{"entryId":"e1"}}""")
        val session=OcProtectedSession("a",7L,3L,catalog(),OcProfileHistory("a",emptyList()),hit)
        val route=ocProtectedRouteState(true,"a",7L,3L,session)!!
        assertEquals(OcPage.Journey("g","j1"),route.page)
        assertEquals("e1",route.focusByPage[route.page])
        assertEquals(OcPage.Menu,ocProtectedRouteState(true,"a",7L,3L,
            session.copy(lookup=hit.copy(version="c".repeat(64))))!!.page)
    }
    @Test fun singleJourneyReturnsDirectlyToMenu() {
        val g=snap("""{"id":"g","title":"G","journeyIds":["j1"]}""")
        val c=OcIsolatedCatalog("a",g,journeys,mapOf("j1" to detail))
        val j=c.openUniverse(OcRouteState("a"),"g")
        assertEquals(OcPage.Journey("g","j1"),j.page)
        assertEquals(OcPage.Menu,j.back().page)
    }
    @Test fun explicitEntryNeverUsesForeignLookupOrFeaturedUniverse() {
        val g=snap("""{"id":"g","title":"G","journeyIds":["j1"]}""")
        val c=OcIsolatedCatalog("a",g,journeys,mapOf("j1" to detail))
        val hit=snap("""{"variantId":"j1","parentUniverseId":"g","defaultForDetails":true,"current":{"entryId":"e1","type":"movie","ids":{"imdb":"tt123","tmdb":42}}}""")
        val s=OcProtectedSession("a",2,3,c,null,hit,"g")
        assertEquals(OcPage.Menu,ocEntryState(true,"a",2,3,s,"menu")?.page)
        assertEquals(OcPage.Journey("g","j1"),ocEntryState(true,"a",2,3,s,"home","g")?.page)
        assertEquals(OcPage.Journey("g","j1"),ocEntryState(true,"a",2,3,s,"detail","tt123","movie")?.page)
        assertEquals(OcPage.Journey("g","j1"),ocEntryState(true,"a",2,3,s,"detail","tmdb:42","movie")?.page)
        assertNull(ocEntryState(true,"a",2,3,s,"detail","tt999","movie"))
        assertNull(ocEntryState(true,"a",2,3,s,"detail","tt123","series"))
        assertNull(ocEntryState(true,"a",2,3,s,"home","other"))
        assertNull(ocEntryState(false,"a",2,3,s,"menu"))
        assertNull(ocEntryState(true,"b",2,3,s,"menu"))
        assertNull(ocEntryState(true,"a",3,3,s,"menu"))
        assertNull(ocEntryState(true,"a",2,4,s,"menu"))
    }
    @Test fun malformedLookupNeverMovesOrThrows() {
        val c=catalog()
        val state=OcRouteState("a").rememberFocus("prior")
        for (parent in listOf("null","[]","{}","42","[\"g\"]")) {
            val hit=snap("""{"variantId":"j1","parentUniverseId":$parent,"defaultForDetails":true,"current":{"entryId":"e1"}}""")
            assertEquals(state,c.openLookup(state,hit))
        }
        val malformed=snap("""{"variantId":"j1","parentUniverseId":"g","defaultForDetails":true,"current":[]}""")
        assertEquals(state,c.openLookup(state,malformed))
        val invalidId=snap("""{"variantId":"j1","parentUniverseId":"g","defaultForDetails":true,"current":{"entryId":"e1","type":"movie","ids":{"imdb":["tt123"]}}}""")
        assertNull(ocEntryState(true,"a",2,3,OcProtectedSession("a",2,3,c,null,invalidId),"detail","tt123","movie"))
    }
}

/** Synthetic R28 metadata fixtures; no private catalog or network. */
class OcR28EditorialProjectionTest {
    private fun obj(s: String) = JsonParser.parseString(s).asJsonObject
    private fun snap(vararg items: String) = OcSnapshot("a".repeat(64), "b".repeat(64),
        obj("""{"name":"TMDB","notice":"fixture"}"""), items.map(::obj), null)
    private val journeys = snap(
        """{"variantId":"j1","title":"Release order","parentUniverseId":"g","context":"Alternative context"}""",
        """{"variantId":"j2","title":"Main journey","parentUniverseId":"g"}""")
    private fun group(extra: String = "", ids: String = """["j1","j2"]""") = snap(
        """{"id":"g","title":"Universe","context":"Universe context","journeyIds":$ids$extra}""")

    @Test fun explicitPrimaryDoesNotBecomeDefaultAndKeepsUniverseContext() {
        val g = group(""","primaryVariantId":"j2","defaultPolicy":"choose-journey","defaultVariantId":null""")
        val p = requireNotNull(ocUniversePlan(g, journeys, "g"))
        assertEquals(listOf("j2","j1"), p.journeys.map { it.id })
        assertEquals("j2", p.primaryJourneyId)
        assertNull(p.defaultJourneyId)
        assertNull(p.defaultLabel)
        assertEquals("Universe", p.universe.title)
        assertEquals("Universe context", p.universe.reason)
        assertEquals("Alternative context", p.journeys.last().reason)
        val c = OcIsolatedCatalog("a", g, journeys, emptyMap())
        assertEquals(OcPage.Universe("g"), c.openUniverse(OcRouteState("a"), "g").page)
    }

    @Test fun alternativesReuseOnlyTheirVerifiedUniverseArtworkWithoutChangingIdentity() {
        val g = group(""","landscapeReference":{"provider":"tmdb","type":"movie","id":123}""")
        val plan = requireNotNull(ocUniversePlan(g, journeys, "g"))
        assertEquals(listOf("j1", "j2"), plan.journeys.map { it.id })
        assertEquals(OcArtworkReference(123, "movie"), plan.universe.artworkReference)
        assertEquals(plan.universe.artworkReference, plan.journeys.first().artworkReference)
        assertEquals(plan.universe.artworkReference, plan.journeys.last().artworkReference)
        assertNull(plan.defaultJourneyId)
        val own = journeys.copy(items = listOf(
            obj("""{"variantId":"j1","title":"Release order","parentUniverseId":"g","art":{"backdrop":"https://image.tmdb.org/t/p/w780/own.jpg"}}"""),
            journeys.items.last()))
        val ownPlan = requireNotNull(ocUniversePlan(g, own, "g"))
        assertEquals("https://image.tmdb.org/t/p/w780/own.jpg", ownPlan.journeys.first().backdrop)
        assertNull(ownPlan.journeys.first().artworkReference)
        val missing = requireNotNull(ocUniversePlan(group(), journeys, "g"))
        assertNull(missing.journeys.first().artworkReference)
    }

    @Test fun signatureShelvesPartitionUniversesAndJourneysWithoutInventingDefaults() {
        val base = requireNotNull(ocUniversePlan(group(), journeys, "g"))
        val single = base.copy(universe = base.universe.copy(id = "one"), journeys = base.journeys.take(1))
        val recommended = base.copy(universe = base.universe.copy(id = "rec"))
        val rows = ocUniverseShelves(listOf(base, single, recommended), mapOf("rec" to "j1", "g" to "missing"))
        assertEquals(listOf("recommended:0", "single:0", "multiple:0"), rows.map { it.id })
        assertEquals(setOf("g", "one", "rec"), rows.flatMap { it.cards }.map { it.id }.toSet())
        val release = base.copy(journeys = base.journeys.map { if (it.id == "j1") it.copy(orderKind = "release") else it })
        val parts = ocJourneyShelves(release, null)
        assertEquals(listOf("alternatives", "release"), parts.map { it.id })
        assertEquals(listOf("j2", "j1"), parts.flatMap { it.cards }.map { it.id })
        val primary = ocJourneyShelves(release.copy(primaryJourneyId = "j2"), null)
        assertEquals(listOf("main", "release"), primary.map { it.id })
        assertNull(base.defaultJourneyId)
        val c = OcIsolatedCatalog("a", group(), journeys, emptyMap(), mapOf("g" to "j1"))
        assertEquals(OcPage.Universe("g"), c.openUniverseOverview(OcRouteState("a"), "g").page)
        assertEquals(OcPage.Journey("g", "j1"), c.openUniverse(OcRouteState("a"), "g").page)
        assertEquals(OcPage.Menu, c.openUniverseOverview(OcRouteState("other"), "g").page)
    }

    @Test fun explicitBoundedReleaseLabelIsNeverRelabelledChronology() {
        val g = group(""","primaryVariantId":"j2","defaultVariantId":"j1","defaultPolicy":"curated-bounded","defaultOrderKind":"release","defaultLabel":"Release order within scope"""")
        val p = requireNotNull(ocUniversePlan(g, journeys, "g"))
        assertEquals("j2", p.primaryJourneyId)
        assertEquals("j1", p.defaultJourneyId)
        assertEquals("release", p.defaultOrderKind)
        assertEquals("Release order within scope", p.defaultLabel)
        val c = OcIsolatedCatalog("a", g, journeys, emptyMap())
        assertEquals(OcPage.Universe("g"), c.openUniverse(OcRouteState("a"), "g").page)
    }

    @Test fun noGuessOnMissingInvalidOrManualDefaults() {
        for (extra in listOf("", ""","primaryVariantId":"foreign","defaultVariantId":"j1","defaultPolicy":"choose-journey","defaultLabel":"X","defaultOrderKind":"release"""",
            ""","defaultVariantId":"foreign","defaultPolicy":"curated-bounded","defaultLabel":"X","defaultOrderKind":"editorial"""",
            ""","defaultVariantId":"j1","defaultPolicy":"curated-bounded","defaultOrderKind":"release"""")) {
            val p = requireNotNull(ocUniversePlan(group(extra), journeys, "g"))
            assertNull(p.defaultJourneyId)
            assertNull(p.defaultLabel)
            assertNull(p.primaryJourneyId)
        }
    }

    @Test fun incompleteMixedVersionOrDuplicateMembershipCannotBecomeSimpleRoute() {
        val g = group()
        for (bad in listOf(journeys.copy(items = journeys.items.take(1)),
            journeys.copy(version = "c".repeat(64)), journeys.copy(items = journeys.items + journeys.items.first()),
            journeys.copy(items = listOf(journeys.items.first(), obj("""{"variantId":"j2","title":"Wrong","parentUniverseId":"other"}"""))))) {
            assertNull(ocUniversePlan(g, bad, "g"))
            assertEquals(OcPage.Menu, OcIsolatedCatalog("a", g, bad, emptyMap()).openUniverse(OcRouteState("a"), "g").page)
        }
        assertNull(ocUniversePlan(group(ids = """["j1","j1"]"""), journeys, "g"))
        assertNull(ocUniversePlan(group(ids = """["j1",42]"""), journeys, "g"))
    }
}
