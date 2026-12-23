package com.nuvio.tv.core.player

import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.domain.model.*
import com.nuvio.tv.ui.screens.player.SourceFailoverSelection
import org.junit.Assert.*
import org.junit.Test

class CinemaFallbackPolicyTest {
    private val cinema = CinemaPreferences(enabled = true, selectionMode = CinemaSelectionMode.AUTOMATIC,
        quality = CinemaQuality.MAXIMUM, allowRemux = true, fallback = CinemaFallback.AUTOMATIC)
    private val inputs = AutoPlaySelection.Inputs(
        mode = StreamAutoPlayMode.QUALITY_RANK, regexPattern = "",
        source = StreamAutoPlaySource.INSTALLED_ADDONS_ONLY, installedAddonNames = setOf("A", "B"),
        selectedAddons = setOf("A"), selectedPlugins = emptySet(), preferredBingeGroup = null,
        languageChoice = PlaybackLanguageChoice.DUBBED, contentName = "Film")
    private fun stream(id: String, name: String = "Film.1080p.WEB-DL.PT-BR.mkv", addon: String = "A") = Stream(
        name = name, title = null, description = null, url = "https://example.test/" + id, ytId = null,
        infoHash = null, fileIdx = null, externalUrl = null,
        behaviorHints = StreamBehaviorHints(notWebReady = null, bingeGroup = null,
            countryWhitelist = null, proxyHeaders = null, filename = name), addonName = addon, addonLogo = null)
    private val current = stream("current", "Film.2160p.REMUX.PT-BR.mkv")
    private fun next(pool: List<Stream>, config: CinemaPreferences = cinema,
        attempted: Set<String> = setOf(requireNotNull(SourceFailoverSelection.failoverKey(current))),
        prefs: DebridStreamPreferences = DebridStreamPreferences(), from: Stream = current) =
        AutoPlaySelection.selectCinemaFallback(pool, from, attempted, inputs, prefs, config, null, null, true, 3)

    @Test fun automaticFallbackDoesNotRetryFailedOrUnauthorizedSources() {
        val permitted = stream("ok")
        val wrongAddon = stream("unauthorized", addon = "B")
        val wrongLanguage = stream("en", "Film.1080p.WEB-DL.EN.mkv")
        assertEquals(permitted, next(listOf(current, wrongAddon, wrongLanguage, permitted)))
        assertNull(next(listOf(current, wrongAddon, wrongLanguage)))
    }

    @Test fun manualAndAskNeverTryWithoutConfirmation() {
        val pool = listOf(current, stream("ok"))
        assertNull(next(pool, cinema.copy(fallback = CinemaFallback.MANUAL)))
        assertNull(next(pool, cinema.copy(fallback = CinemaFallback.ASK)))
    }

    @Test fun askProposalRequiresExactConfirmationAndCurrentScope() {
        val ask = cinema.copy(fallback = CinemaFallback.ASK)
        val scope = AutoPlaySelection.CinemaFallbackScope(1, 3, 9)
        val candidate = stream("ok")
        val attempted = setOf(requireNotNull(SourceFailoverSelection.failoverKey(current)))
        val prefs = DebridStreamPreferences()
        val pool = listOf(current, candidate, stream("wrong", addon = "B"))
        val offer = requireNotNull(AutoPlaySelection.proposeCinemaFallback(scope, pool, current, attempted,
            inputs, prefs, ask, null, null, true, 3))
        assertEquals(candidate, offer.candidate)
        fun confirm(accepted: Boolean, owner: AutoPlaySelection.CinemaFallbackScope = scope,
            sources: List<Stream> = pool, tried: Set<String> = attempted, config: CinemaPreferences = ask) =
            AutoPlaySelection.confirmCinemaFallback(offer, accepted, owner, sources, current, tried,
                inputs, prefs, config, null, null, true, 3)
        assertNull(confirm(false))
        assertNull(confirm(true, scope.copy(revision = 4)))
        assertNull(confirm(true, scope.copy(session = 10)))
        assertNull(confirm(true, sources = listOf(stream("different"))))
        assertNull(confirm(true, tried = attempted + "other"))
        assertNull(confirm(true, config = ask.copy(fallback = CinemaFallback.MANUAL)))
        assertEquals(candidate, confirm(true))
        assertNull(next(pool, ask))
        assertNull(AutoPlaySelection.proposeCinemaFallback(scope, pool, current, attempted, inputs, prefs,
            cinema.copy(fallback = CinemaFallback.MANUAL), null, null, true, 3))
    }

    @Test fun fallbackAnswerIsSingleUseAndBoundToExactOffer() = kotlinx.coroutines.test.runTest {
        val ask = cinema.copy(fallback = CinemaFallback.ASK)
        val scope = AutoPlaySelection.CinemaFallbackScope(1, 3, 9)
        val pool = listOf(current, stream("ok"))
        fun offer() = requireNotNull(AutoPlaySelection.proposeCinemaFallback(scope, pool, current, emptySet(),
            inputs, DebridStreamPreferences(), ask, null, null, true, 3))
        val first = offer()
        val answer = AutoPlaySelection.CinemaFallbackAnswer(first)
        assertFalse(answer.respond(offer(), true))
        assertTrue(answer.respond(first, false))
        assertFalse(answer.respond(first, true))
        assertFalse(answer.await())
        val cancelled = AutoPlaySelection.CinemaFallbackAnswer(first)
        cancelled.cancel()
        assertFalse(cancelled.respond(first, true))
        assertFalse(cancelled.await())
    }

    @Test fun attemptedKeysAndBudgetPreventLoops() {
        val other = stream("other")
        assertNull(next(listOf(current, other), attempted = setOf(
            requireNotNull(SourceFailoverSelection.failoverKey(current)), requireNotNull(SourceFailoverSelection.failoverKey(other)))))
        assertNull(next(listOf(stream("ok")), attempted = setOf("a", "b", "c", "d")))
    }

    @Test fun resolutionAndQualityVetoesRemainInForce() {
        val small = stream("small")
        val high = stream("high", "Film.2160p.REMUX.PT-BR.mkv")
        assertEquals(small, next(listOf(high, small), cinema.copy(limitToFullHd = true)))
        assertNull(next(listOf(high), cinema.copy(allowRemux = false)))
        assertNull(next(listOf(high), from = small))
        assertNull(next(listOf(small), prefs = DebridStreamPreferences(excludedQualities = listOf(DebridStreamQuality.WEB_DL))))
    }

    @Test fun downgradeNoticeOnlyForKnownLowerResolution() {
        val prefs = DebridStreamPreferences()
        val fullHd = stream("full")
        val hd = stream("hd", "Film.720p.WEB-DL.PT-BR.mkv")
        val unknown = stream("unknown", "Film.WEB-DL.PT-BR.mkv")
        assertEquals(2160 to 1080, AutoPlaySelection.cinemaResolutionDowngrade(current, fullHd, prefs))
        assertEquals(2160 to 720, AutoPlaySelection.cinemaResolutionDowngrade(current, hd, prefs))
        assertEquals(1080 to 720, AutoPlaySelection.cinemaResolutionDowngrade(fullHd, hd, prefs))
        assertNull(AutoPlaySelection.cinemaResolutionDowngrade(fullHd, current, prefs))
        assertNull(AutoPlaySelection.cinemaResolutionDowngrade(fullHd, stream("same"), prefs))
        assertNull(AutoPlaySelection.cinemaResolutionDowngrade(current, unknown, prefs))
    }

    @Test fun fallbackCanUseAnEligibleSourceBeyondTheVisiblePage() {
        val wrong = (1..100).map { stream("wrong-$it", addon = "B") }
        val permitted = stream("late")
        assertEquals(permitted, next(wrong + permitted))
    }

    @Test fun independentHttpSurvivesUnconfirmedCacheButDifferentCutsDoNot() {
        val direct = stream("direct")
        val cut = stream("extended", "Film.1080p.EXTENDED.WEB-DL.PT-BR.mkv")
        for (state in listOf(StreamDebridCacheState.NOT_CACHED, StreamDebridCacheState.UNKNOWN, StreamDebridCacheState.CHECKING)) {
            val http = direct.copy(debridCacheStatus = StreamDebridCacheStatus("p", "Provider", state))
            assertEquals(http, next(listOf(cut, http)))
            assertEquals(http, next(listOf(cut, http), prefs = DebridStreamPreferences(preferConfirmedCache = false)))
            assertNull(next(listOf(cut)))
        }
    }

    @Test fun dependentUncachedDebridAndDifferentCutsAreNotRetried() {
        val hash = "a".repeat(40)
        val cut = stream("extended", "Film.1080p.EXTENDED.WEB-DL.PT-BR.mkv")
        val resolve = StreamClientResolve(
            type = "debrid", infoHash = hash, fileIdx = 1, magnetUri = null, sources = null,
            torrentName = "Film", filename = "Film.1080p.WEB-DL.PT-BR.mkv", mediaType = "movie",
            mediaId = "tt1", mediaOnlyId = "tt1", title = "Film", season = null, episode = null,
            service = "torbox", serviceIndex = 0, serviceExtension = null, isCached = false)
        for (state in listOf(StreamDebridCacheState.NOT_CACHED, StreamDebridCacheState.UNKNOWN, StreamDebridCacheState.CHECKING)) {
            val uncached = stream("uncached").copy(
                infoHash = hash, debridCacheStatus = StreamDebridCacheStatus("p", "Provider", state))
            val resolver = uncached.copy(infoHash = null, clientResolve = resolve)
            val torrent = uncached.copy(url = null)
            assertNull(next(listOf(uncached, resolver, torrent, cut)))
            assertNull(next(listOf(uncached, resolver, torrent, cut), prefs = DebridStreamPreferences(preferConfirmedCache = false)))
        }
    }
}
