package com.nuvio.tv.core.player

import androidx.lifecycle.SavedStateHandle
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import com.nuvio.tv.ui.navigation.Screen
import com.nuvio.tv.ui.screens.player.PlayerNavigationArgs
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmCutPlaybackIntegrationTest {
    private val owner = FilmCutSessionOwner(2, 14, "tt12345", "tt12345", "press-1")
    private val url = "https://example.test/movie.mkv?value=a+b&quality=1"
    private val selection = FilmCutSessionSelection(owner, FilmCut.EXTENDED, "SUBTITLED")
    private val grant = FilmCutPlaybackGrant(selection, url)

    @Test fun routeCarriesTheExactSelectionAndConsumesItOnce() {
        val handoff = FilmCutHandoff { 0 }
        handoff.offer(grant)
        val args = argsFor()
        assertEquals(owner.contentId, args.contentId)
        assertEquals(owner.videoId, args.videoId)
        assertEquals(PlaybackLanguageChoice.SUBTITLED, args.languageChoice)
        assertEquals(grant, args.claimFilmCut(handoff, 2, 14))
        assertNull(args.claimFilmCut(handoff, 2, 14))
        assertFalse(args.allowsSharedTimeline)
    }

    @Test fun restrictedRouteRejectsDifferentOwnerFileLanguageAndPlaybackType() {
        val args = argsFor()
        val handoff = FilmCutHandoff { 0 }
        for (changed in listOf(
            args.copy(contentId = "other"),
            args.copy(videoId = "other"),
            args.copy(profileId = 1),
            args.copy(streamUrl = "https://example.test/other.mkv"),
            args.copy(filmCutRouteLanguage = "DEFAULT"),
            args.copy(filmCutRouteLanguage = null),
            args.copy(contentType = "series"),
            args.copy(cloudSessionToken = "different path")
        )) {
            handoff.offer(grant)
            assertNull(changed.claimFilmCut(handoff, 2, 14))
            assertFalse(changed.allowsSharedTimeline)
        }
        handoff.offer(grant)
        assertNull(args.claimFilmCut(handoff, 2, 15))
    }

    @Test fun cancelledExpiredAndSupersededRoutesCannotReopenSharedTimeline() {
        var now = 0L
        val handoff = FilmCutHandoff { now }
        val args = argsFor()
        handoff.offer(grant)
        handoff.revoke(owner.requestId)
        assertNull(args.claimFilmCut(handoff, 2, 14))
        handoff.offer(grant)
        now = 30_000
        assertNull(args.claimFilmCut(handoff, 2, 14))
        val next = grant.copy(selection = selection.copy(owner = owner.copy(requestId = "press-2")))
        handoff.offer(next)
        handoff.revoke(owner.requestId)
        assertNull(args.claimFilmCut(handoff, 2, 14))
        assertEquals(next, args.copy(filmCutRequestId = "press-2").claimFilmCut(handoff, 2, 14))
        assertFalse(args.allowsSharedTimeline)
        assertFalse(argsFor(request = "").allowsSharedTimeline)
        assertTrue(argsFor(request = null).allowsSharedTimeline)
    }

    @Test fun chooserAndAdmissionUseTheSameAuthorizedLanguageAndRegexPool() {
        val right = stream("Allowed", "Example.Film.Extended.1080p.REMUX.PT-BR.mkv", cached = true)
        val wrongCut = stream("Allowed", "Example.Film.Theatrical.2160p.REMUX.PT-BR.mkv", cached = true)
        val wrongLanguage = stream("Allowed", "Example.Film.Directors.Cut.2160p.REMUX.EN.mkv")
        val wrongRegex = stream("Allowed", "Example.Film.Unrated.2160p.WEB-DL.PT-BR.mkv")
        val unauthorized = stream("Other", "Example.Film.Final.Cut.2160p.REMUX.PT-BR.mkv")
        val unknown = stream("Allowed", "Example.Film.Remastered.2160p.REMUX.PT-BR.mkv")
        val inputs = AutoPlaySelection.Inputs(
            mode = StreamAutoPlayMode.REGEX_MATCH,
            regexPattern = "REMUX",
            source = StreamAutoPlaySource.INSTALLED_ADDONS_ONLY,
            installedAddonNames = setOf("Allowed", "Other"),
            selectedAddons = setOf("Allowed"),
            selectedPlugins = emptySet(),
            preferredBingeGroup = null,
            languageChoice = PlaybackLanguageChoice.DUBBED,
            contentName = "Example Film"
        )
        val pool = listOf(wrongCut, unauthorized, wrongLanguage, wrongRegex, unknown, right)
        val preferences = DebridStreamPreferences()
        assertEquals(listOf(FilmCut.THEATRICAL, FilmCut.EXTENDED), AutoPlaySelection.availableFilmCuts(pool, inputs, preferences))
        val chosen = inputs.copy(selectedFilmCut = FilmCut.EXTENDED.name)
        assertEquals(right, AutoPlaySelection.select(pool, chosen, preferences))
        assertFalse(AutoPlaySelection.admitsExplicitFilmCut(wrongCut, chosen, preferences))
        assertNull(AutoPlaySelection.select(pool - right, chosen, preferences))
    }

    @Test fun directCutDoesNotAssumeTorrentCacheOrTreatAPlaylistAsAFile() {
        val direct = stream("Allowed", "Example.Film.Extended.mkv")
        assertEquals(url, direct.filmCutDirectUrl())
        assertNull(direct.copy(infoHash = "a".repeat(40)).filmCutDirectUrl())
        assertNull(direct.copy(url = null, externalUrl = url).filmCutDirectUrl())
        assertNull(direct.copy(
            url = "https://example.test/list.m3u8",
            behaviorHints = direct.behaviorHints?.copy(filename = "list.m3u8")
        ).filmCutDirectUrl())
    }

    @Test fun fileHintCannotOverrideExplicitManifestOrUserInfo() {
        val direct = stream("Allowed", "Example.Film.Extended.mkv")
        for (path in listOf("playlist.m3u8", "manifest.mpd", "stream.ism/Manifest", "playlist%2Em3u8")) {
            assertNull(direct.copy(url = "https://example.test/$path").filmCutDirectUrl())
        }
        assertNull(direct.copy(url = "https://user@example.test/movie.mkv").filmCutDirectUrl())
        assertEquals(url, direct.filmCutDirectUrl())
    }

    @Test fun grantsCannotBeExtendedByClockRollbackOrMutatedHeaders() {
        var now = 100L
        val handoff = FilmCutHandoff { now }
        val headers = mutableMapOf("Accept" to "video/mp4")
        handoff.offer(grant.copy(headers = headers))
        headers["Accept"] = "changed"
        assertEquals("video/mp4", argsFor().claimFilmCut(handoff, 2, 14)?.headers?.get("Accept"))
        handoff.offer(grant)
        now = 99L
        assertNull(argsFor().claimFilmCut(handoff, 2, 14))
        now = Long.MAX_VALUE - 10L
        handoff.offer(grant)
        now = Long.MIN_VALUE + 9L
        assertEquals(grant, argsFor().claimFilmCut(handoff, 2, 14))
    }

    @Test fun actualTracksMustProveTheTemporaryLanguage() {
        val dubbed = PlaybackLanguageChoice.DUBBED
        val subbed = PlaybackLanguageChoice.SUBTITLED
        assertTrue(filmCutTracksMatch(dubbed, "en", setOf("pt-BR"), emptySet()))
        assertFalse(filmCutTracksMatch(dubbed, "en", setOf("eng"), setOf("por")))
        assertTrue(filmCutTracksMatch(subbed, "en", setOf("eng"), setOf("por")))
        assertFalse(filmCutTracksMatch(subbed, null, setOf("eng"), setOf("por")))
        assertFalse(filmCutTracksMatch(subbed, "en", setOf("por"), setOf("por")))
        assertFalse(filmCutTracksMatch(subbed, "en", setOf("eng"), emptySet()))
    }

    private fun argsFor(request: String? = owner.requestId): PlayerNavigationArgs {
        val route = Screen.Player.createRoute(
            streamUrl = url,
            title = "Example film",
            contentId = owner.contentId,
            contentType = "movie",
            videoId = owner.videoId,
            profileId = owner.profileId,
            languageChoice = PlaybackLanguageChoice.SUBTITLED,
            launchStartedAtMs = 1L,
            filmCutRequestId = request
        )
        val values = route.substringAfter('?').split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        } + ("streamUrl" to URLDecoder.decode(route.split('/')[1], "UTF-8"))
        return PlayerNavigationArgs.from(SavedStateHandle(values))
    }

    private fun stream(addon: String, filename: String, cached: Boolean = false) = Stream(
        name = filename, title = null, description = null, url = url, ytId = null,
        infoHash = null, fileIdx = null, externalUrl = null,
        behaviorHints = StreamBehaviorHints(
            notWebReady = null, bingeGroup = null, countryWhitelist = null, proxyHeaders = null, filename = filename
        ),
        addonName = addon, addonLogo = null,
        debridCacheStatus = if (cached) StreamDebridCacheStatus("test", "Fixture", StreamDebridCacheState.CACHED) else null
    )
}
