package com.nuvio.tv.data.trailer

import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class OfficialTrailerDiscoveryTest {
    private val work = OfficialTrailerDiscovery.Work("Obra de Teste",2020)
    private val id = "abcdefghijk"
    private val channels = setOf("UC_TEST_APPROVED")
    private val search = """{"items":[{"id":{"videoId":"abcdefghijk"}}]}"""
    private val good = """{"items":[{"id":"abcdefghijk","snippet":{"title":"Obra de Teste 2020 trailer","channelId":"UC_TEST_APPROVED","defaultAudioLanguage":"pt-BR","liveBroadcastContent":"none"},"contentDetails":{},"status":{"embeddable":true,"privacyStatus":"public","madeForKids":false,"uploadStatus":"processed"}}]}"""
    @Test fun extrasRequireExistingTypedReferenceAndAccessWithoutInventingContent() {
        val clip = com.nuvio.tv.domain.model.MetaTrailer(source = "TMDB", type = "Clip",
            name = "Fixture", ytId = id, lang = "en")
        val input = listOf(clip, clip.copy(name = "duplicate"), clip.copy(source = "Other"),
            clip.copy(type = "Movie"), clip.copy(ytId = "invalid"),
            clip.copy(type = "Behind the Scenes", ytId = "ABCDEFGHIJK"))
        assertTrue(simplifiedExtraReferences(input, false).isEmpty())
        assertEquals(listOf(clip, input.last()), simplifiedExtraReferences(input, true))
        assertTrue(simplifiedExtraReferences(emptyList(), true).isEmpty())
    }

    @Test fun extrasGroupOnlyKnownReferencesAndKeepOfficialThumbnail() {
        val teaser = com.nuvio.tv.domain.model.MetaTrailer("TMDB", "Teaser", "T", "ABCDEFGHIJK")
        val behind = teaser.copy(type = "Behind the Scenes", ytId = "12345678901")
        val interview = teaser.copy(type = "Interview", ytId = "98765432101")
        val input = listOf(teaser, interview, behind, teaser, teaser.copy(type = "Trailer", ytId = "ZZZZZZZZZZZ"))
        assertEquals(listOf(behind, teaser, interview), groupedOfficialExtras(input, true))
        assertTrue(groupedOfficialExtras(input, false).isEmpty())
        assertEquals("https://img.youtube.com/vi/ABCDEFGHIJK/hqdefault.jpg", officialTrailerThumbnail(teaser.ytId))
        assertEquals(null, officialTrailerThumbnail("https://invalid.test"))
    }

    @Test fun cinetabRetryOnlyForTransientFailureAfterCooldown() {
        assertFalse(CinetabPublicReferences.canRetry(false, 60_000L))
        assertFalse(CinetabPublicReferences.canRetry(true, -1L))
        assertFalse(CinetabPublicReferences.canRetry(true, 29_999L))
        assertTrue(CinetabPublicReferences.canRetry(true, 30_000L))
    }

    @Test fun cinetabPortugueseCategoryReferencesKeepWorkIdentity() {
        val work = CinetabPublicReferences.Work("fixture-2020","film","Fixture","Fixture",2020,null)
        val html = """<script type="application/ld+json">{"@type":"Movie","sameAs":"https://www.themoviedb.org/movie/123","url":"https://cinetab.tv/film/fixture-2020","datePublished":"2020"}</script>
            <h2>3 Foco</h2><a href="/video?id=fixture-2020--MgRbW3JvzEI">Bastidores</a>
            <h2>Entrevistas 1</h2><a href="/video?id=fixture-2020--lglalEeYcec">Entrevista</a>
            <a href="/film/fixture-2020/featurettes?lang=pt">Foco 3</a>
            <a href="/video?id=other--lxwjS-3nEI8">Wrong work</a>"""
        val rows = CinetabPublicReferences.parse(html,work,123)
        assertEquals(listOf("Featurettes","Entrevistas"),rows.map { it.type })
        assertEquals(listOf("MgRbW3JvzEI","lglalEeYcec"),rows.map { it.ytId })
        assertEquals(mapOf("/film/fixture-2020/featurettes?lang=pt" to "Featurettes"),
            CinetabPublicReferences.categoryPages(html,work))
        assertTrue(CinetabPublicReferences.parse(html,work,124).isEmpty())
    }

    @Test fun cinetabCatalogueMatchesPosterOrExactTitleAndRejectsWrongWork() {
        val catalogue = """{"rows":[["the-matrix-1999","film","The Matrix","The Matrix",1999,"/poster.jpg",["en"]],["breaking-bad-2008","series","Breaking Bad","Breaking Bad",2008,null,["en"]]]}"""
        val works = CinetabPublicReferences.parseCatalogue(catalogue)
        assertEquals(2, works.size)
        val movie = CinetabPublicReferences.candidates(works,"Matrix",1999,"film",
            "https://image.tmdb.org/t/p/w500/poster.jpg").single()
        assertEquals("the-matrix-1999", movie.slug)
        assertTrue(CinetabPublicReferences.candidates(works,"The Matrix",2000,"film",null).isEmpty())
        val series = CinetabPublicReferences.candidates(works,"Breaking Bad",2008,"series",null).single()
        val html = """<script type="application/ld+json">{"@graph":[{"@type":"Movie","sameAs":"https://www.themoviedb.org/movie/603","url":"https://cinetab.tv/film/the-matrix-1999","datePublished":"1999"}]}</script>
            <a href="/video?id=the-matrix-1999--MgRbW3JvzEI">Extra</a>
            <a href="/video?id=the-matrix-1999--MgRbW3JvzEI">Duplicate</a>
            <a href="/video?id=another-film--lglalEeYcec">Other</a>"""
        assertEquals(listOf("MgRbW3JvzEI"), CinetabPublicReferences.parse(html,movie,603).map { it.ytId })
        assertTrue(CinetabPublicReferences.parse(html,movie,604).isEmpty())
        assertTrue(CinetabPublicReferences.parse(html,series,603).isEmpty())
        val tv = """<script type="application/ld+json">{"@graph":[{"@type":"TVSeries","sameAs":"https://www.themoviedb.org/tv/1396","url":"https://cinetab.tv/series/breaking-bad-2008","datePublished":"2008"}]}</script><a href="/video?id=breaking-bad-2008--lxwjS-3nEI8">Extra</a>"""
        assertEquals(listOf("lxwjS-3nEI8"), CinetabPublicReferences.parse(tv,series,1396).map { it.ytId })
        assertTrue(CinetabPublicReferences.parse(tv,series,1397).isEmpty())
    }

    @Test fun catalogueRefreshPreservesKnownRowsAndDoesNotRegressUpdatedWorks() {
        val old = CinetabPublicReferences.parseCatalogue("""{"rows":[["a","film","A","A",2000,null,["pt","en"],"2026-12-14"],["b","series","B","B",2001,null,["ja"],"2026-12-14"]]}""")
        val newer = CinetabPublicReferences.parseCatalogue("""{"cols":["slug","type","title","original_title","year","poster_path","langs","updated"],"rows":[["a","film","A","A",2000,null,["pt"],"2026-12-13"],["b","series","B","B",2001,null,["ja","en"],"2026-12-15"],["c","film","C","C",2002,null,["en"],"2026-12-15"]]}""")
        assertEquals(old,CinetabPublicReferences.mergeCatalogue(old,emptyList()))
        assertEquals(old,CinetabPublicReferences.mergeCatalogue(old,newer.take(1)))
        val merged=CinetabPublicReferences.mergeCatalogue(old,newer)
        assertEquals(3,merged.size)
        assertEquals(listOf("pt","en"),merged.first{it.slug=="a"}.languages)
        assertEquals(listOf("ja","en"),merged.first{it.slug=="b"}.languages)
    }

    @Test fun categoryLinksStayInsideVerifiedWorkAndLabelsDoNotProveAudio() {
        val work=CinetabPublicReferences.Work("example-2000","film","Example","Example",2000,null)
        val html="""<script type="application/ld+json">{"@graph":[{"@type":"Movie","sameAs":"https://www.themoviedb.org/movie/42","url":"https://cinetab.tv/film/example-2000"}]}</script>
        <a href="/film/example-2000/featurettes">Featurettes 4</a><a href="/film/other-2000/featurettes">Featurettes 4</a>
        <a href="https://other.test/film/example-2000/featurettes">Featurettes 4</a>
        <h2>Making-of 2</h2><a href="/video?id=example-2000--abcdefghijk">Making of Example</a>"""
        assertEquals(mapOf("/film/example-2000/featurettes" to "Featurettes"),CinetabPublicReferences.categoryPages(html,work))
        val item=CinetabPublicReferences.parse(html,work,42).single()
        assertEquals("Making-of",item.type)
        assertEquals("Making of Example",item.name)
        assertNull(item.lang)
        assertTrue(CinetabPublicReferences.parse(html,work,43).isEmpty())
    }

    @Test fun officialRequestsNoSecret() {
        val req = requireNotNull(OfficialTrailerDiscovery.search(work))
        assertEquals("/youtube/v3/search",req.path)
        assertEquals("BR",req.parameters["regionCode"])
        assertEquals("true",req.parameters["videoEmbeddable"])
        assertFalse(req.parameters.containsKey("key"))
        assertNull(OfficialTrailerDiscovery.details(listOf("invalid")))
    }
    @Test fun wrongIdentityChannelOrStatusRejected() {
        val bad = listOf(good.replace("2020","2021"),good.replace("UC_TEST_APPROVED","other"),
            good.replace("\"embeddable\":true","\"embeddable\":false"),good.replace("\"madeForKids\":false","\"madeForKids\":true"),
            good.replace("\"contentDetails\":{}","\"contentDetails\":{\"regionRestriction\":{\"blocked\":[\"BR\"]}}"))
        for (body in bad) assertTrue(requireNotNull(OfficialTrailerDiscovery.candidates(body,work,setOf(id),channels)).isEmpty())
    }
    @Test fun malformedRestrictionsAndFullLengthContentNeverAuthorizePlayback() {
        val malformed = listOf(
            """{"regionRestriction":{"allowed":["BR",17]}}""",
            """{"contentRating":"invalid"}""",
            """{"contentRating":{"ytRating":true}}""",
            """{"contentRating":{"ytRating":"ytAgeRestricted"}}"""
        )
        for (restriction in malformed) {
            val body = good.replace("{}", restriction)
            assertTrue(requireNotNull(OfficialTrailerDiscovery.candidates(body,work,setOf(id),channels)).isEmpty())
        }
        for (label in listOf("full movie", "full episode", "filme completo", "episodio completo")) {
            val body = good.replace("2020 trailer", "2020 trailer $label")
            assertTrue(requireNotNull(OfficialTrailerDiscovery.candidates(body,work,setOf(id),channels,
                listOf(OfficialTrailerDiscovery.Reference(id)))).isEmpty())
        }
        val valid = good.replace("{}", """{"regionRestriction":{"allowed":["BR","US"]},"contentRating":{"ytRating":"ytUnrated"}}""")
        assertEquals(id, OfficialTrailerDiscovery.candidates(valid,work,setOf(id),channels)?.single()?.id)
    }

    @Test fun noDubbingInferenceFromTitle() {
        val body = good.replace("pt-BR","pt").replace("2020 trailer","2020 trailer dublado")
        val result = requireNotNull(OfficialTrailerDiscovery.candidates(body,work,setOf(id),channels)).single()
        assertEquals(OfficialTrailerDiscovery.Language.UNKNOWN,result.language)
    }
    @Test fun noGrantNoRequest() = runTest {
        var calls = 0
        assertNull(OfficialTrailerDiscovery.discover(work,channels,{false},{true}) { calls++; search })
        assertEquals(0,calls)
    }
    @Test fun revokedBeforeDetails() = runTest {
        var active = true
        var calls = 0
        assertNull(OfficialTrailerDiscovery.discover(work,channels,{active},{true}) { calls++; active=false; search })
        assertEquals(1,calls)
    }
    @Test fun generalSearchDoesNotRequireChannelAndRespectsOptionalRestriction() {
        assertEquals(id, OfficialTrailerDiscovery.candidates(good, work, setOf(id), emptySet(),
            query = OfficialTrailerDiscovery.Query.TRAILER)?.single()?.id)
        assertTrue(requireNotNull(OfficialTrailerDiscovery.candidates(good, work, setOf(id), setOf("other"),
            query = OfficialTrailerDiscovery.Query.TRAILER)).isEmpty())
        val unknownYear = good.replace("2020 trailer", "trailer")
        val uncertain = requireNotNull(OfficialTrailerDiscovery.candidates(unknownYear, work, setOf(id), emptySet(),
            query = OfficialTrailerDiscovery.Query.TRAILER)).single()
        assertFalse(uncertain.canAutoPlay)
        assertTrue(requireNotNull(OfficialTrailerDiscovery.candidates(good.replace("2020", "2021"),
            work, setOf(id), emptySet(), query = OfficialTrailerDiscovery.Query.TRAILER)).isEmpty())
    }
    @Test fun titleYearDoesNotBecomeReleaseYearAndDubbingLabelIsOnlyAHint() {
        val numeric = OfficialTrailerDiscovery.Work("2001 Obra", 1968)
        val body = good.replace("Obra de Teste 2020 trailer", "2001 Obra trailer")
            .replace("pt-BR", "pt")
        val result = requireNotNull(OfficialTrailerDiscovery.candidates(body, numeric, setOf(id), emptySet(),
            query = OfficialTrailerDiscovery.Query.TRAILER)).single()
        assertFalse(result.yearConfirmed)
        val dubbed = good.replace("2020 trailer", "2020 trailer dublado").replace("pt-BR", "pt")
        val hint = requireNotNull(OfficialTrailerDiscovery.candidates(dubbed, work, setOf(id), emptySet(),
            query = OfficialTrailerDiscovery.Query.DUBBED)).single()
        assertEquals(OfficialTrailerDiscovery.Language.UNKNOWN, hint.language)
        assertTrue(hint.dubbedHint)
        assertTrue(hint.canAutoPlay)
        val conflictingAudio = dubbed.replace("\"pt\"", "\"en\"")
        val conflict = requireNotNull(OfficialTrailerDiscovery.candidates(conflictingAudio, work, setOf(id), emptySet(),
            query = OfficialTrailerDiscovery.Query.DUBBED)).single()
        assertFalse(conflict.dubbedHint)
        assertFalse(conflict.canAutoPlay)
    }
    @Test fun extrasAreTypedAndDoNotRequireMetadataProvider() = runTest {
        var calls = 0
        val result = OfficialTrailerDiscovery.discoverGeneral(work, OfficialTrailerDiscovery.Query.MAKING_OF,
            emptySet(), { true }, { true }) {
            calls++
            if (it.endpoint == OfficialTrailerDiscovery.Endpoint.SEARCH) search
            else good.replace("2020 trailer", "making of")
        }
        assertEquals(2, calls)
        assertEquals(id, result?.single()?.id)
        assertFalse(result!!.single().canAutoPlay)
        assertTrue(requireNotNull(OfficialTrailerDiscovery.candidates(good, work, setOf(id), emptySet(),
            query = OfficialTrailerDiscovery.Query.INTERVIEW)).isEmpty())
    }
    @Test fun preferredTrailerStopsAfterConfirmedLanguageAndIdentity() = runTest {
        val calls = mutableListOf<OfficialTrailerDiscovery.Request>()
        val result = OfficialTrailerDiscovery.discoverGeneral(work, OfficialTrailerDiscovery.Query.TRAILER,
            emptySet(), { true }, { true }) {
            calls.add(it)
            if (it.endpoint == OfficialTrailerDiscovery.Endpoint.SEARCH) search else good
        }
        assertEquals(2, calls.size)
        assertTrue(calls.first().parameters.getValue("q").endsWith("trailer dublado"))
        assertTrue(result!!.single().canAutoPlay)
    }
    @Test fun explicitTrailerCatalogContinuesAcrossAllThreeQueries() = runTest {
        val calls = mutableListOf<OfficialTrailerDiscovery.Request>()
        val result = OfficialTrailerDiscovery.discoverGeneral(work, OfficialTrailerDiscovery.Query.TRAILER,
            emptySet(), { true }, { true }, collectAllTrailerVariants = true) {
            calls.add(it)
            if (it.endpoint == OfficialTrailerDiscovery.Endpoint.SEARCH) search else good
        }
        val searches = calls.filter { it.endpoint == OfficialTrailerDiscovery.Endpoint.SEARCH }
        assertEquals(3, searches.size)
        assertTrue(searches[0].parameters.getValue("q").endsWith("trailer dublado"))
        assertTrue(searches[1].parameters.getValue("q").endsWith("trailer legendado"))
        assertTrue(searches[2].parameters.getValue("q").endsWith("trailer"))
        assertEquals(listOf(id), result?.map { it.id })
    }

    @Test fun catalogMergesBothProvidersDeduplicatesIdsAndPrioritizesBrazilianMetadata() {
        val tmdb = com.nuvio.tv.domain.model.MetaTrailer("TMDB", "Trailer", "Original", id, "en")
        val duplicate = tmdb.copy(source = "YouTube", name = "Duplicate")
        val brazilian = tmdb.copy(source = "YouTube", ytId = "ABCDEFGHIJK", lang = "pt-BR")
        val merged = mergeOfficialTrailerCatalog(listOf(tmdb), listOf(duplicate, brazilian))
        assertEquals(listOf(brazilian, tmdb), merged)
    }

    @Test fun catalogMetadataValidationRetainsBothBrazilianAndOtherReferences() = runTest {
        val other = "ABCDEFGHIJK"
        val known = OfficialTrailerKnownReferences(listOf(OfficialTrailerDiscovery.Reference(id, true),
            OfficialTrailerDiscovery.Reference(other)), true)
        val first = good.removePrefix("{\"items\":[").removeSuffix("]}")
        val second = first.replace(id, other).replace("pt-BR", "en")
        val body = "{\"items\":[$first,$second]}"
        val result = resolveTmdbCatalogReferences(work, known, channels, { true }, { true }, { body })
        assertEquals(setOf(id, other), result?.map { it.first.id }?.toSet())
        assertEquals(true, result?.firstOrNull { it.first.id == id }?.first?.brazilianLocale)
        assertNull(resolveTmdbCatalogReferences(work, known, channels, { false }, { true }, { body }))
    }

    @Test fun missingKidsStatusAndInvalidNumericIdentityFailClosed() {
        val body = good.replace("\"madeForKids\":false,", "")
        assertTrue(requireNotNull(OfficialTrailerDiscovery.candidates(body, work, setOf(id), emptySet(),
            query = OfficialTrailerDiscovery.Query.TRAILER)).isEmpty())
        val numeric = OfficialTrailerDiscovery.search(OfficialTrailerDiscovery.Work("1917", 0),
            OfficialTrailerDiscovery.Query.TRAILER)!!
        assertEquals(numeric, OfficialTrailerDiscovery.canonicalSearch(numeric.parameters.getValue("q")))
    }
    @Test fun dubbedSearchDoesNotStopOnSubtitleOnly() = runTest {
        val calls = mutableListOf<OfficialTrailerDiscovery.Request>()
        val result = OfficialTrailerDiscovery.discoverGeneral(work, OfficialTrailerDiscovery.Query.TRAILER,
            emptySet(), { true }, { true }) {
            calls.add(it)
            if (it.endpoint == OfficialTrailerDiscovery.Endpoint.SEARCH) search
            else good.replace("pt-BR", "en").replace("2020 trailer", "2020 trailer legendado")
        }
        assertEquals(3, calls.size)
        assertTrue(calls.last().parameters.getValue("q").endsWith("trailer legendado"))
        assertEquals(id, result?.single()?.id)
    }
    @Test fun partialResultsStayBoundedAndSortedWhenLastQueryFails() = runTest {
        val a = (0..9).map { "firstId000" + it }
        val b = (0..9).map { "otherId000" + it }
        fun ids(values: List<String>) = values.joinToString(",", "{\"items\":[", "]}") {
            "{\"id\":{\"videoId\":\"$it\"}}"
        }
        fun details(values: List<String>, preferred: Boolean) =
            values.joinToString(",", "{\"items\":[", "]}") {
                good.removePrefix("{\"items\":[").removeSuffix("]}")
                    .replace(id, it).replace("2020 trailer", if (preferred) "trailer dublado" else "trailer")
                    .replace("pt-BR", if (preferred) "pt" else "en")
            }
        var incomplete = false
        var step = 0
        val result = OfficialTrailerDiscovery.discoverGeneral(work, OfficialTrailerDiscovery.Query.TRAILER,
            emptySet(), { true }, { true }, onIncomplete = { incomplete = true }) {
            when (++step) {
                1 -> ids(a)
                2 -> details(a, false)
                3 -> ids(b)
                4 -> details(b, true)
                else -> null
            }
        }
        assertTrue(incomplete)
        assertEquals(5, step)
        assertEquals(b, result?.map { it.id })
        assertTrue(result!!.all { !it.canAutoPlay })
    }

    @Test fun confirmedTrailerSurvivesTenLanguagePreferredUnconfirmedResults() = runTest {
        val ambiguous = (0..9).map { "firstId000" + it }
        val confirmed = "confirmed01"
        fun ids(values: List<String>) = values.joinToString(",", "{\"items\":[", "]}") {
            "{\"id\":{\"videoId\":\"$it\"}}"
        }
        fun details(values: List<String>, knownYear: Boolean) =
            values.joinToString(",", "{\"items\":[", "]}") {
                good.removePrefix("{\"items\":[").removeSuffix("]}")
                    .replace(id, it)
                    .replace("2020 trailer", if (knownYear) "2020 trailer legendado" else "trailer dublado")
                    .replace("pt-BR", if (knownYear) "en" else "pt-BR")
            }
        var step = 0
        val result = OfficialTrailerDiscovery.discoverGeneral(work, OfficialTrailerDiscovery.Query.TRAILER,
            emptySet(), { true }, { true }) {
            when (++step) {
                1 -> ids(ambiguous)
                2 -> details(ambiguous, false)
                3 -> ids(listOf(confirmed))
                4 -> details(listOf(confirmed), true)
                else -> error("Unexpected additional request")
            }
        }
        assertEquals(4, step)
        assertEquals(10, result?.size)
        assertEquals(confirmed, result?.firstOrNull()?.id)
        assertTrue(result!!.first().canAutoPlay)
        assertTrue(result.drop(1).all { !it.canAutoPlay })
    }

    @Test fun partialSearchIsNotCachedAsComplete() = runTest {
        var calls = 0
        var recover = false
        val access = OfficialTrailerAccess("1", 1L, Long.MAX_VALUE, emptySet(), true,
            OfficialTrailerApiClient { request ->
                calls++
                if (recover) {
                    if (request.endpoint == OfficialTrailerDiscovery.Endpoint.SEARCH) search else good
                } else when (calls) {
                    1 -> search
                    2 -> good.replace("pt-BR", "en")
                    else -> null
                }
            })
        val query = OfficialTrailerDiscovery.Query.TRAILER
        assertFalse(access.searchGeneral(work, query, { true }, { true })!!.single().canAutoPlay)
        assertEquals(3, calls)
        recover = true
        assertTrue(access.searchGeneral(work, query, { true }, { true })!!.single().canAutoPlay)
        assertEquals(5, calls)
        assertTrue(access.searchGeneral(work, query, { true }, { true })!!.single().canAutoPlay)
        assertEquals(5, calls)
    }

    @Test fun concurrentSearchReusesCompleteResultAndRechecksAuthorization() = runTest {
        var calls = 0
        var authorized = true
        val access = OfficialTrailerAccess("1", 1L, Long.MAX_VALUE, emptySet(), true,
            OfficialTrailerApiClient { request ->
                calls++
                yield()
                if (request.endpoint == OfficialTrailerDiscovery.Endpoint.SEARCH) search else good
            })
        val query = OfficialTrailerDiscovery.Query.TRAILER
        val first = async { access.searchGeneral(work, query, { true }, { true }) }
        val second = async { access.searchGeneral(work, query, { authorized }, { true }) }
        assertEquals(first.await(), second.await())
        assertEquals(2, calls)
        authorized = false
        assertNull(access.searchGeneral(work, query, { authorized }, { true }))
        assertEquals(2, calls)
    }

    @Test fun twoBoundedRequests() = runTest {
        var calls=0
        val result = OfficialTrailerDiscovery.discover(work,channels,{true},{true}) {
            calls++; if(it.path.endsWith("/search")) search else good
        }
        assertEquals(2,calls)
        assertEquals(id,result!!.single().id)
    }
}
