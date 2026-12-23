package com.nuvio.tv.core.player

import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class CinemaStrictSelectionTest {
    private val config = CinemaPreferences(enabled = true, selectionMode = CinemaSelectionMode.AUTOMATIC,
        quality = CinemaQuality.MAXIMUM, allowRemux = true)
    private val inputs = AutoPlaySelection.Inputs(
        mode = StreamAutoPlayMode.QUALITY_RANK, regexPattern = "",
        source = StreamAutoPlaySource.INSTALLED_ADDONS_ONLY, installedAddonNames = setOf("A", "B"),
        selectedAddons = setOf("A"), selectedPlugins = emptySet(), preferredBingeGroup = "old",
        languageChoice = PlaybackLanguageChoice.DUBBED, contentName = "Film")
    private fun stream(name: String, addon: String = "A", cached: Boolean = false) = Stream(
        name = name, title = null, description = null, url = "https://example.test/video", ytId = null,
        infoHash = null, fileIdx = null, externalUrl = null,
        behaviorHints = StreamBehaviorHints(notWebReady = null, bingeGroup = "old",
            countryWhitelist = null, proxyHeaders = null, filename = name), addonName = addon, addonLogo = null,
        debridCacheStatus = if (cached) StreamDebridCacheStatus("p", "Provider", StreamDebridCacheState.CACHED) else null)
    private fun select(streams: List<Stream>, settings: CinemaPreferences = config,
        prefs: DebridStreamPreferences = DebridStreamPreferences(), request: AutoPlaySelection.Inputs = inputs) =
        AutoPlaySelection.selectCinema(streams, request, prefs, settings)

    @Test fun capAndRemuxVetoHoldEvenWithOneCandidate() {
        val high = stream("Film.2160p.REMUX.PT-BR.mkv")
        val remux = stream("Film.1080p.REMUX.PT-BR.mkv")
        val web = stream("Film.1080p.WEB-DL.PT-BR.mkv")
        assertNull(select(listOf(high), config.copy(limitToFullHd = true)))
        assertNull(select(listOf(remux), config.copy(allowRemux = false)))
        assertEquals(web, select(listOf(high, remux, web), config.copy(limitToFullHd = true, allowRemux = false)))
    }

    @Test fun balancedPrefersWebAndEconomyCapsResolution() {
        val remux = stream("Film.2160p.REMUX.PT-BR.mkv")
        val web = stream("Film.2160p.WEB-DL.PT-BR.mkv")
        val lower = stream("Film.1080p.WEB-DL.PT-BR.mkv")
        assertEquals(remux, select(listOf(web, remux)))
        assertEquals(web, select(listOf(remux, web), config.copy(quality = CinemaQuality.BALANCED)))
        assertEquals(lower, select(listOf(web, lower), config.copy(quality = CinemaQuality.ECONOMY)))
    }

    @Test fun confirmedCacheWinsAmongAuthorizedCandidates() {
        val remux = stream("Film.2160p.REMUX.PT-BR.mkv")
        val cached = stream("Film.1080p.WEB-DL.PT-BR.mkv", cached = true)
        val unauthorized = stream("Film.2160p.REMUX.PT-BR.mkv", addon = "B", cached = true)
        assertEquals(cached, select(listOf(remux, unauthorized, cached)))
        assertNull(select(listOf(unauthorized)))
    }

    @Test fun directHttpSurvivesCachePreferenceAndIneligibleTransportDoesNot() {
        val direct = stream("Film.2160p.REMUX.PT-BR.mkv").copy(
            debridCacheStatus = StreamDebridCacheStatus("p", "Provider", StreamDebridCacheState.UNKNOWN))
        val cached = stream("Film.1080p.WEB-DL.PT-BR.mkv", cached = true)
            .copy(url = "https://example.test/cached", infoHash = "a".repeat(40))
        val dependent = direct.copy(infoHash = "b".repeat(40))
        val usenet = direct.copy(name = "Usenet", url = "https://example.test/usenet")
        assertEquals(direct, select(listOf(direct)))
        assertTrue(cinemaRuntimeReady(direct, 2, 3))
        assertEquals(cached, select(listOf(direct, cached)))
        assertEquals(direct, select(listOf(direct, cached), prefs = DebridStreamPreferences(preferConfirmedCache = false)))
        assertNull(select(listOf(dependent, usenet)))
    }

    @Test fun unknownUncachedTorrentWrongLanguageAndDisabledModeDoNotPass() {
        val valid = stream("Film.1080p.WEB-DL.PT-BR.mkv")
        val torrent = valid.copy(url = null, infoHash = "a".repeat(40))
        val english = stream("Film.1080p.WEB-DL.EN.mkv")
        val unknown = stream("Film.PT-BR.mkv")
        assertNull(select(listOf(torrent, english, unknown)))
        assertNull(select(listOf(valid), config.copy(enabled = false)))
        assertNull(select(listOf(valid), request = inputs.copy(languageChoice = PlaybackLanguageChoice.DEFAULT)))
    }

    private fun grant() = CinemaPlayerGrant(1, CinemaPlaybackIntent(CinemaLanguage.DUBBED, 3), "series",
        "series:1:1", "https://example.test/video", config, inputs, DebridStreamPreferences())

    @Test fun runtimeGrantCannotBeClaimedTwiceOrByWrongOwnerOrExpiredRoute() {
        var clock = 0L
        val handoff = CinemaPlayerHandoff { clock }
        val grant = grant()
        fun matches(g: CinemaPlayerGrant, owner: Int = 1, revision: Long = 3) =
            g.matches(owner, owner, revision, true, "series", "series:1:1", PlaybackLanguageChoice.DUBBED, grant.url)
        val token = handoff.offer(grant)
        assertNull(handoff.claim("forged") { true })
        assertNull(handoff.claim(token) { matches(it, owner = 2) })
        assertNull(handoff.claim(token) { true })
        val valid = handoff.offer(grant)
        assertEquals(grant, handoff.claim(valid) { matches(it) })
        assertNull(handoff.claim(valid) { true })
        val expired = handoff.offer(grant)
        clock += 30_000
        assertNull(handoff.claim(expired) { true })
        assertFalse(matches(grant, revision = 4))
        assertFalse(grant.matches(1, 1, 3, false, "series", "series:1:1", PlaybackLanguageChoice.DUBBED, grant.url))
        assertFalse(grant.matches(1, 1, 3, true, "series", "series:1:2", PlaybackLanguageChoice.DUBBED, grant.url))
        assertFalse(grant.matches(1, 1, 3, true, "series", "series:1:1", PlaybackLanguageChoice.SUBTITLED, grant.url))
    }

    @Test fun continuityUsesStrictReadySourcesAndRejectsChangedRules() {
        val grant = grant()
        val good = stream("Film.1080p.WEB-DL.PT-BR.mkv")
        val unauthorized = stream("Film.2160p.REMUX.PT-BR.mkv", addon = "B")
        val unresolved = good.copy(url = null, infoHash = "a".repeat(40))
        val english = stream("Film.2160p.WEB-DL.EN.mkv")
        val pool = listOf(unauthorized, unresolved, english, good)
        fun choose(settings: CinemaPreferences? = config, rules: AutoPlaySelection.Inputs = inputs,
            prefs: DebridStreamPreferences = grant.sourcePreferences, episode: Int? = 2) =
            cinemaReadyEpisodeSource(grant, pool, settings, rules, prefs, 1, episode)
        assertEquals(good, choose())
        assertNull(choose(config.copy(quality = CinemaQuality.ECONOMY)))
        assertNull(choose(rules = inputs.copy(selectedAddons = setOf("B"))))
        assertNull(choose(prefs = DebridStreamPreferences(excludedQualities = listOf(DebridStreamQuality.WEB_DL))))
        assertNull(choose(episode = null))
        assertNull(cinemaReadyEpisodeSource(grant, pool - good, config, inputs, grant.sourcePreferences, 1, 2))
    }

    @Test fun runtimeOriginDoesNotGuessAndBoundsAttempts() {
        val first = stream("Film.2160p.REMUX.PT-BR.mkv").copy(url = "https://example.test/a")
        val second = first.copy(url = "https://example.test/b")
        val third = first.copy(url = "https://example.test/c")
        val fourth = first.copy(url = "https://example.test/d")
        val fifth = first.copy(url = "https://example.test/e")
        val grant = grant().copy(url = first.url!!, origin = first)
        val origin = CinemaRuntimeOrigin(grant)
        assertEquals(first, origin.current(grant.videoId, first.url!!))
        assertNull(origin.current("another", first.url!!))
        assertNull(origin.current(grant.videoId, second.url!!))
        assertFalse(origin.commitFallback(grant.videoId, first.url!!, first))
        assertTrue(origin.commitFallback(grant.videoId, first.url!!, second))
        assertFalse(origin.commitFallback(grant.videoId, second.url!!, first))
        assertTrue(origin.commitFallback(grant.videoId, second.url!!, third))
        assertTrue(origin.commitFallback(grant.videoId, third.url!!, fourth))
        assertFalse(origin.commitFallback(grant.videoId, fourth.url!!, fifth))
        origin.beginEpisode("next", fifth)
        assertTrue(origin.attempted().isEmpty())
        assertEquals(fifth, origin.current("next", fifth.url!!))
        origin.invalidate()
        assertNull(origin.current("next", fifth.url!!))
        assertNull(CinemaRuntimeOrigin(grant.copy(url = second.url!!)).current(grant.videoId, second.url!!))
    }

    @Test fun runtimeResumeRequiresExactHashAndFileAndNoConflict() {
        val first = stream("Film.1080p.WEB-DL.PT-BR.mkv", cached = true)
            .copy(infoHash = "a".repeat(40), fileIdx = 2)
        assertTrue(cinemaSameFile(first, first.copy(url = "https://example.test/other")))
        assertFalse(cinemaSameFile(first, first.copy(fileIdx = 3)))
        assertFalse(cinemaSameFile(first, first.copy(infoHash = null)))
        assertFalse(cinemaSameFile(first.copy(durationMs = 1000), first.copy(durationMs = 2000)))
        assertFalse(cinemaSameFile(first.copy(fileIdx = null), first.copy(fileIdx = null)))
        assertTrue(cinemaRuntimeReady(first, 1, 2))
        assertFalse(cinemaRuntimeReady(first.copy(debridCacheStatus = null), 1, 2))
    }

    @Test fun existingQualityExclusionsAreNeverRelaxed() {
        val remux = stream("Film.1080p.REMUX.PT-BR.mkv")
        val prefs = DebridStreamPreferences(excludedQualities = listOf(DebridStreamQuality.BLURAY_REMUX))
        assertNull(select(listOf(remux), prefs = prefs))
    }
    @Test fun advisoryOnlyPrefersProvenAlternativeInsideStrictSelectionAndCacheTier() {
        fun media(name:String,size:Long,cached:Boolean=false,addon:String="A"): Stream {
            val base=stream(name,addon,cached)
            return base.copy(durationMs=7200000L,behaviorHints=base.behaviorHints!!.copy(videoSize=size))
        }
        val high=media("Film.2160p.REMUX.PT-BR.mkv",20_000_000_000L)
        val low=media("Film.1080p.WEB-DL.PT-BR.mkv",2_000_000_000L)
        val wrong=media("Film.1080p.WEB-DL.PT-BR.mkv",1_000_000_000L,addon="B")
        val tracker=com.nuvio.tv.core.network.DiagnosticNetworkTracker()
        tracker.start();tracker.available("a");tracker.capabilities("a","wifi");tracker.links("a","route")
        val token=tracker.token("a")
        fun scope(host:String)=requireNotNull(tracker.deliveryScope(token,token,1,7,
            com.nuvio.tv.ui.screens.player.PlaybackEndpoint("https",host,443)))
        val one=scope("one.example");val two=scope("two.example")
        fun observation(s:CinemaDeliveryScope)=requireNotNull(CinemaDeliveryObservation.create(s,1000L,3000L,8_000_000.0,3))
        val records=listOf(observation(one),observation(two))
        var now=4000L;var current=true
        fun advice(map:Map<Stream,CinemaDeliveryScope>)=CinemaDeliveryAdvisory(map,records,{now},{current})
        val pool=listOf(high,wrong,low)
        val map=mapOf(high to one,low to two,wrong to two)
        assertEquals(high,select(pool))
        assertEquals(low,AutoPlaySelection.selectCinema(pool,inputs,DebridStreamPreferences(),config,advice(map)))
        assertEquals(high,AutoPlaySelection.selectCinema(listOf(high,wrong),inputs,DebridStreamPreferences(),config,advice(map)))
        assertEquals(high,AutoPlaySelection.selectCinema(pool,inputs,DebridStreamPreferences(),config,advice(mapOf(high to one))))
        val cached=high.copy(debridCacheStatus=stream("cached",cached=true).debridCacheStatus)
        assertEquals(cached,AutoPlaySelection.selectCinema(listOf(cached,low),inputs,DebridStreamPreferences(),config,
            advice(mapOf(cached to one,low to two))))
        val unknown=low.copy(durationMs=null)
        assertEquals(high,AutoPlaySelection.selectCinema(listOf(high,unknown),inputs,DebridStreamPreferences(),config,
            advice(mapOf(high to one,unknown to two))))
        current=false
        assertEquals(high,AutoPlaySelection.selectCinema(pool,inputs,DebridStreamPreferences(),config,advice(map)))
        current=true;now=61001L
        assertEquals(high,AutoPlaySelection.selectCinema(pool,inputs,DebridStreamPreferences(),config,advice(map)))
        now=4000L
        assertEquals(high,AutoPlaySelection.selectCinema(pool,inputs.copy(mode=StreamAutoPlayMode.MANUAL),
            DebridStreamPreferences(),config,advice(map)))
        assertNull(AutoPlaySelection.selectCinema(listOf(wrong),inputs,DebridStreamPreferences(),config,advice(map)))
    }
    @Test fun deliveryLedgerRejectsMalformedAndStaleEvidence() {
        val tracker=com.nuvio.tv.core.network.DiagnosticNetworkTracker()
        tracker.start();tracker.available("a");tracker.capabilities("a","wifi");tracker.links("a","route")
        val token=tracker.token("a")
        val scope=requireNotNull(tracker.deliveryScope(token,token,1,7,
            com.nuvio.tv.ui.screens.player.PlaybackEndpoint("https","example.test",443)))
        assertNull(CinemaDeliveryObservation.create(scope,0L,2000L,Double.NaN,3))
        assertNull(CinemaDeliveryObservation.create(scope,0L,2000L,1000.0,2))
        val entry=requireNotNull(CinemaDeliveryObservation.create(scope,1000L,3000L,8000000.0,3))
        val raw=requireNotNull(CinemaDeliveryLedger.merge(null,entry,4000L))
        assertEquals(entry,CinemaDeliveryLedger.find(raw,scope,4000L))
        assertNull(CinemaDeliveryLedger.merge(raw,entry,5000L))
        assertNull(CinemaDeliveryLedger.find(raw,scope,61001L))
        assertNull(CinemaDeliveryLedger.find(raw,scope,2999L))
        assertTrue(CinemaDeliveryLedger.decode(raw+"\ninvalid").isEmpty())
        assertTrue(CinemaDeliveryLedger.decode(raw.replace(scope.routeId,"https://secret.invalid")).isEmpty())
        assertTrue(CinemaDeliveryLedger.decode("x".repeat(8193)).isEmpty())
    }
}
