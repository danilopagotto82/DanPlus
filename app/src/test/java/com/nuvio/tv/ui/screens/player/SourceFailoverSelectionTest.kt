package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceFailoverSelectionTest {
    private val key = "series|tt1:1:2|1|2"

    @Test fun resolvedLinkCannotOverrideAnExplicitEpisodeMismatch() {
        val source = stream(url = "https://cdn.example/show", clientResolve = torboxResolve())
        assertTrue(SourceFailoverSelection.matchesEpisode(source, 1, 2))
        assertFalse(SourceFailoverSelection.matchesEpisode(source, 2, 2))
        assertFalse(SourceFailoverSelection.matchesEpisode(source, 1, 3))
        assertFalse(SourceFailoverSelection.isAutoFailoverPlayable(source, 1, 3))
    }

    private fun stream(
        url: String? = null,
        infoHash: String? = null,
        externalUrl: String? = null,
        clientResolve: StreamClientResolve? = null,
        cacheState: StreamDebridCacheState? = null,
        name: String = "entry"
    ) = Stream(
        name = name,
        title = null,
        description = null,
        url = url,
        ytId = null,
        infoHash = infoHash,
        fileIdx = null,
        externalUrl = externalUrl,
        behaviorHints = null,
        addonName = "Addon",
        addonLogo = null,
        clientResolve = clientResolve,
        debridCacheStatus = cacheState?.let { StreamDebridCacheStatus("torbox", "TorBox", it) }
    )

    private fun torboxResolve(season: Int? = 1, episode: Int? = 2, cached: Boolean = true) = StreamClientResolve(
        type = "debrid",
        infoHash = "abcdef0123456789abcdef0123456789abcdef01",
        fileIdx = 3,
        magnetUri = "magnet:?xt=urn:btih:abcdef0123456789abcdef0123456789abcdef01",
        sources = null,
        torrentName = "Show S01",
        filename = "Show.S01E02.mkv",
        mediaType = "series",
        mediaId = "tt1",
        mediaOnlyId = "tt1",
        title = "Show",
        season = season,
        episode = episode,
        service = DebridProviders.TORBOX_ID,
        serviceIndex = 0,
        serviceExtension = null,
        isCached = cached
    )

    private fun playable(stream: Stream) = SourceFailoverSelection.isAutoFailoverPlayable(stream, 1, 2)

    @Test
    fun slowSourceSwitchStaysInsideTheCurrentAddon() {
        val original = stream(url = "https://first.example/video")
        val otherAddon = stream(url = "https://other.example/video").copy(addonName = "Other")
        val alternative = stream(url = "https://second.example/video")
        val candidates = listOf(original, otherAddon, alternative)

        assertSame(alternative, SourceFailoverSelection.selectNext(
            candidates, 0, key, key, emptySet(), 1, 2, addonName = original.addonName
        ))
        assertNull(SourceFailoverSelection.selectNext(
            candidates, 0, key, key, setOf(alternative.url!!), 1, 2, addonName = original.addonName
        ))
    }

    @Test
    fun `a direct http link is playable`() {
        assertTrue(playable(stream(url = "https://cdn.example/show.s01e02.mkv")))
        assertTrue(playable(stream(url = "http://cdn.example/show.s01e02.mkv")))
    }

    @Test
    fun `a link the debrid already resolved stays playable`() {
        val resolved = stream(url = "https://torbox.example/dl/123", clientResolve = torboxResolve())
        assertTrue(resolved.isDirectDebrid())
        assertTrue(playable(resolved))
        assertTrue(playable(stream(url = "https://cdn.example/a.mkv", cacheState = StreamDebridCacheState.CACHED)))
    }

    @Test
    fun `torrent entries are skipped`() {
        assertFalse(playable(stream(infoHash = "abcdef0123456789abcdef0123456789abcdef01")))
        assertFalse(playable(stream(url = "magnet:?xt=urn:btih:abcdef0123456789abcdef0123456789abcdef01")))
        assertFalse(playable(stream(url = "torrent://abcdef0123456789abcdef0123456789abcdef01/3")))
    }

    @Test
    fun `a debrid entry the service reports as cached is playable`() {
        val cachedDebrid = stream(clientResolve = torboxResolve())
        assertTrue(cachedDebrid.isDirectDebrid())
        assertTrue(playable(cachedDebrid))
        assertTrue(playable(stream(clientResolve = torboxResolve(), cacheState = StreamDebridCacheState.CACHED)))
    }

    @Test
    fun `uncached debrid entries and plain torrents are skipped`() {
        val uncached = stream(clientResolve = torboxResolve(cached = false))
        assertFalse(uncached.isDirectDebrid())
        assertFalse(playable(uncached))
        assertFalse(playable(stream(clientResolve = torboxResolve(), cacheState = StreamDebridCacheState.NOT_CACHED)))
        assertFalse(playable(stream(clientResolve = torboxResolve(), cacheState = StreamDebridCacheState.CHECKING)))
        assertFalse(playable(stream(clientResolve = torboxResolve(season = 1, episode = 1))))
        val cachedTorrent = stream(
            infoHash = "abcdef0123456789abcdef0123456789abcdef01",
            cacheState = StreamDebridCacheState.CACHED
        )
        assertTrue(cachedTorrent.needsLocalDebridResolve())
        assertFalse(playable(cachedTorrent))
    }

    @Test
    fun `entries the debrid has not confirmed as cached are skipped`() {
        for (state in listOf(
            StreamDebridCacheState.NOT_CACHED,
            StreamDebridCacheState.CHECKING,
            StreamDebridCacheState.UNKNOWN
        )) {
            assertFalse(state.name, playable(stream(url = "https://addon.example/resolve/1", cacheState = state)))
        }
    }

    @Test
    fun `external links are skipped`() {
        val external = stream(externalUrl = "https://www.example.com/watch")
        assertTrue(external.isExternal())
        assertFalse(playable(external))
        assertFalse(playable(stream(url = "ftp://cdn.example/a.mkv")))
        assertFalse(playable(stream()))
    }

    @Test
    fun `an entry for another episode is skipped`() {
        val otherEpisode = stream(url = "https://torbox.example/dl/9", clientResolve = torboxResolve(season = 1, episode = 1))
        assertFalse(playable(otherEpisode))
        val otherSeason = stream(url = "https://torbox.example/dl/8", clientResolve = torboxResolve(season = 2, episode = 2))
        assertFalse(playable(otherSeason))
    }

    @Test
    fun `a list loaded for another episode gives no source`() {
        val streams = listOf(stream(url = "https://cdn.example/a.mkv"), stream(url = "https://cdn.example/b.mkv"))
        assertNull(SourceFailoverSelection.selectNext(streams, 0, "series|tt1:1:1|1|1", key, emptySet(), 1, 2))
        assertNull(SourceFailoverSelection.selectNext(streams, 0, null, key, emptySet(), 1, 2))
        assertNull(SourceFailoverSelection.selectNext(streams, 0, key, null, emptySet(), 1, 2))
    }

    @Test
    fun `the next playable entry is taken in list order, skipping dead and unplayable ones`() {
        val current = stream(url = "https://cdn.example/current.mkv", name = "current")
        val torrent = stream(infoHash = "abcdef0123456789abcdef0123456789abcdef01", name = "torrent")
        val needsCreate = stream(clientResolve = torboxResolve(), name = "needs create")
        val dead = stream(url = "https://cdn.example/dead.mkv", name = "dead")
        val external = stream(externalUrl = "https://www.example.com/watch", name = "external")
        val good = stream(url = "https://cdn.example/good.mkv", name = "good")
        val later = stream(url = "https://cdn.example/later.mkv", name = "later")
        val streams = listOf(current, torrent, needsCreate, dead, external, good, later)

        val deadKeys = setOf("https://cdn.example/current.mkv", "https://cdn.example/dead.mkv")
        assertSame(needsCreate, SourceFailoverSelection.selectNext(streams, 0, key, key, deadKeys, 1, 2))
        val debridFailed = deadKeys + SourceFailoverSelection.failoverKey(needsCreate)!!
        assertSame(good, SourceFailoverSelection.selectNext(streams, 0, key, key, debridFailed, 1, 2))
    }

    @Test
    fun `a debrid entry without a link is known by its torrent and file`() {
        assertEquals("abcdef0123456789abcdef0123456789abcdef01:3", SourceFailoverSelection.failoverKey(stream(clientResolve = torboxResolve())))
        assertEquals("https://cdn.example/a.mkv", SourceFailoverSelection.failoverKey(stream(url = "https://cdn.example/a.mkv")))
        assertNull(SourceFailoverSelection.failoverKey(stream()))
    }

    @Test
    fun `without the playing entry in the list the search starts at the top and skips dead links`() {
        val first = stream(url = "https://cdn.example/first.mkv")
        val second = stream(url = "https://cdn.example/second.mkv")
        val next = SourceFailoverSelection.selectNext(
            listOf(first, second), -1, key, key, setOf("https://cdn.example/first.mkv"), 1, 2
        )
        assertEquals(second, next)
    }

    @Test
    fun `no playable entry after the current one gives no source`() {
        val streams = listOf(
            stream(url = "https://cdn.example/a.mkv"),
            stream(infoHash = "abcdef0123456789abcdef0123456789abcdef01"),
            stream(externalUrl = "https://www.example.com/watch")
        )
        assertNull(SourceFailoverSelection.selectNext(streams, 0, key, key, emptySet(), 1, 2))
    }

    @Test
    fun aSourceSwitchOpensAtTheCarriedPosition() {
        assertEquals(1_234_000L, SourceFailoverSelection.startPositionMs(null, null, 1_234_000L, null))
    }

    @Test
    fun positionHonorsExplicitZeroAndKnownDuration() {
        assertEquals(0L, SourceFailoverSelection.startPositionMs(0L, 1_234_000L, 1_000L, null))
        assertEquals(499L, SourceFailoverSelection.startPositionMs(null, null, 1_000L, 500L))
        assertNull(SourceFailoverSelection.startPositionMs(null, null, null, null))
    }

    @Test
    fun emptyAndSingleListsHaveNoAlternative() {
        val only = stream(url = "https://cdn.example/only")
        assertNull(SourceFailoverSelection.selectNext(emptyList(), -1, key, key, emptySet(), 1, 2))
        assertNull(SourceFailoverSelection.selectNext(listOf(only), 0, key, key, emptySet(), 1, 2))
    }

    @Test
    fun scansSevenSourcesAndWrapsWithoutRepeatingAttempts() {
        val sources = (0..6).map { stream(url = "https://cdn.example/source/$it") }
        val attempted = mutableSetOf<String>()
        var current = 3
        for (expected in listOf(4, 5, 6, 0, 1, 2)) {
            attempted += requireNotNull(SourceFailoverSelection.failoverKey(sources[current]))
            val next = SourceFailoverSelection.selectNext(
                sources, current, key, key, emptySet(), 1, 2, addonName = "Addon", attemptedKeys = attempted
            )
            assertSame(sources[expected], next)
            current = expected
        }
        attempted += requireNotNull(SourceFailoverSelection.failoverKey(sources[current]))
        assertNull(SourceFailoverSelection.selectNext(
            sources, current, key, key, emptySet(), 1, 2, addonName = "Addon", attemptedKeys = attempted
        ))
    }

    @Test
    fun skipsDuplicateExpiredMalformedAndOutOfProfileSources() {
        val wanted = stream(url = "https://cdn.example/right", name = "REMUX")
        val list = listOf(
            wanted,
            stream(url = "https://cdn.example/expired", name = "REMUX"),
            stream(url = "https://cdn.example/current", name = "REMUX"),
            stream(url = "HTTPS://CDN.EXAMPLE:443/current#fragment", name = "REMUX"),
            stream(url = "https:///"),
            stream(url = "https://cdn.example/other", name = "WEB"),
            stream(url = "https://cdn.example/other-addon", name = "REMUX").copy(addonName = "Other")
        )
        assertSame(wanted, SourceFailoverSelection.selectNext(
            list, 2, key, key, setOf("https://cdn.example/expired"), 1, 2,
            addonName = "Addon", matchesProfile = { it.name == "REMUX" }
        ))
        assertFalse(playable(list[4]))
    }

    @Test
    fun skipsAttemptedDebridFileEvenWithADifferentSignedAddress() {
        val direct = stream(clientResolve = torboxResolve())
        val alias = direct.copy(url = "https://cdn.example/new-address")
        val otherFile = direct.copy(clientResolve = torboxResolve().copy(fileIdx = 4))
        assertSame(otherFile, SourceFailoverSelection.selectNext(
            listOf(alias, otherFile), -1, key, key, emptySet(), 1, 2,
            attemptedKeys = setOf(requireNotNull(SourceFailoverSelection.debridKey(direct)))
        ))
    }

    @Test
    fun passiveSpeedBreaksTiesWithoutOverridingResolutionOrUnknownCandidates() {
        val original = stream(url = "https://cdn.example/current")
        val first = stream(url = "https://slow.example/film", name = "Movie 1080p WEB-DL")
        val fast = stream(url = "https://fast.example/film", name = "Movie 1080p WEB-DL")
        val lowerResolution = stream(url = "https://fast.example/low", name = "Movie 720p WEB-DL")
        val speeds = mapOf(first to 1_000L, fast to 2_000L, lowerResolution to 9_000L)
        assertSame(fast, SourceFailoverSelection.selectNext(
            listOf(original, first, fast, lowerResolution), 0, key, key, emptySet(), 1, 2,
            knownBytesPerSecond = speeds::get
        ))
        assertSame(first, SourceFailoverSelection.selectNext(
            listOf(original, first, lowerResolution, fast), 0, key, key, emptySet(), 1, 2,
            knownBytesPerSecond = speeds::get
        ))
        assertSame(first, SourceFailoverSelection.selectNext(
            listOf(original, first, fast), 0, key, key, emptySet(), 1, 2,
            knownBytesPerSecond = { if (it == first) null else speeds[it] }
        ))
    }

    @Test
    fun deadlineDoesNotRestartAndRecoveryRejectsADifferentProfileEpisodeOrAddon() {
        val start = 10_000L
        val window = SourceFailoverWindow(key, 1, "Addon", start)
        window.attemptedKeys += "first"
        window.attemptedKeys += "second"
        assertEquals(SourceFailoverWindow.TIMEOUT_MS - 5, window.remainingMs(start + 5))
        assertEquals(0L, window.remainingMs(start + SourceFailoverWindow.TIMEOUT_MS))
        assertTrue(window.matches(key, 1, "Addon"))
        assertFalse(window.matches(key, 2, "Addon"))
        assertFalse(window.matches("series|tt1:1:3|1|3", 1, "Addon"))
        assertFalse(window.matches(key, 1, "Other"))
    }

    @Test
    fun usenetEntriesAreNeverPickedAutomatically() {
        val marked = stream(url = "http://192.168.1.10:3100/api/v1/debrid/playback/eyJ0IjoiYSJ9",
            clientResolve = torboxResolve().copy(type = "usenet", service = "nzbdav"))
        val byLink = stream(url = "https://aio.example/usenet/abc/file.mkv")
        val byName = stream(url = "http://192.168.1.10:3100/api/v1/debrid/playback/eyJ0IjoiYSJ9", name = "[AIO⚡] NZBgeek 2160p")
        val torboxUsenet = stream(url = "https://example.com/dl/1.mkv", name = "TorBox Usenet 1080p")
        val plain = stream(url = "https://example.com/a.mkv", name = "Silo · 2160p")
        for (s in listOf(marked, byLink, byName, torboxUsenet)) {
            assertTrue(SourceFailoverSelection.isUsenet(s))
            assertFalse(SourceFailoverSelection.isAutoFailoverPlayable(s, season = null, episode = null))
        }
        assertFalse(SourceFailoverSelection.isUsenet(plain))
        val streams = listOf(plain, byName, marked, plain.copy(url = "https://example.com/b.mkv"))
        assertSame(streams[3], SourceFailoverSelection.selectNext(streams, 0, key, key, emptySet(), null, null))
        // Only Usenet left: nothing is picked, so the error shows and the user chooses.
        assertNull(SourceFailoverSelection.selectNext(streams.take(3), 0, key, key, emptySet(), null, null))
    }

    @Test
    fun qualityFirstFailoverExhaustsSameResolutionAcrossAddonsAndTierOrderBeforeSteppingDown() {
        val failed4k = stream(
            url = "https://debrid-a.example/4k.mkv",
            clientResolve = torboxResolve(season = null, episode = null),
            cacheState = StreamDebridCacheState.CACHED,
            name = "Movie 2160p REMUX"
        ).copy(addonName = "AddonA")
        val addonA1080 = stream(
            url = "https://debrid-a.example/1080p.mkv",
            clientResolve = torboxResolve(season = null, episode = null).copy(fileIdx = 10),
            cacheState = StreamDebridCacheState.CACHED,
            name = "Movie 1080p WEB-DL"
        ).copy(addonName = "AddonA")
        val addonB4kDebridCached = stream(
            url = "https://debrid-b.example/4k.mkv",
            clientResolve = torboxResolve(season = null, episode = null).copy(fileIdx = 11),
            cacheState = StreamDebridCacheState.CACHED,
            name = "Movie 2160p WEB-DL"
        ).copy(addonName = "AddonB")
        val addonC4kHttp = stream(
            url = "https://http-c.example/4k.mkv",
            name = "Movie 2160p WEB-DL"
        ).copy(addonName = "AddonC")
        val addonD4kUsenet = stream(
            url = "https://aio.example/usenet/4k.mkv",
            name = "NZBgeek 2160p"
        ).copy(addonName = "AddonD")
        val addonE4kP2p = stream(
            infoHash = "1111111111111111111111111111111111111111",
            name = "Movie 2160p P2P"
        ).copy(addonName = "AddonE")
        val addonF4kDebridUncached = stream(
            url = "https://debrid-f.example/uncached-4k.mkv",
            clientResolve = torboxResolve(season = null, episode = null, cached = false).copy(fileIdx = 12),
            cacheState = StreamDebridCacheState.NOT_CACHED,
            name = "Movie 2160p REMUX"
        ).copy(addonName = "AddonF")

        val pool = listOf(
            failed4k,
            addonA1080,
            addonF4kDebridUncached,
            addonE4kP2p,
            addonD4kUsenet,
            addonC4kHttp,
            addonB4kDebridCached
        )

        val tried = mutableSetOf<String>()
        val order = listOf(addonB4kDebridCached, addonC4kHttp, addonD4kUsenet, addonE4kP2p, addonA1080)
        for (expected in order) {
            val pick = SourceFailoverSelection.selectNextByQualityAndTier(pool, failed4k, tried, null, null)
            assertSame(expected, pick)
            tried += listOfNotNull(
                SourceFailoverSelection.failoverKey(expected),
                SourceFailoverSelection.addressKey(expected.getStreamUrl()),
                SourceFailoverSelection.debridKey(expected)
            )
        }
        // Only uncached Debrid remains -> must return null so UI returns to source search window.
        assertNull(SourceFailoverSelection.selectNextByQualityAndTier(pool, failed4k, tried, null, null))
    }

    @Test
    fun inPlayerQuickSwitchPicksSameQualityOrLighterVersionWithoutUncachedDebrid() {
        val current4kRemux = stream(
            url = "https://debrid-a.example/4k-remux.mkv",
            clientResolve = torboxResolve(season = null, episode = null).copy(fileIdx = 20),
            cacheState = StreamDebridCacheState.CACHED,
            name = "Movie 2160p REMUX"
        ).copy(addonName = "AddonA")
        val other4kRemux = stream(
            url = "https://debrid-b.example/4k-remux.mkv",
            clientResolve = torboxResolve(season = null, episode = null).copy(fileIdx = 21),
            cacheState = StreamDebridCacheState.CACHED,
            name = "Movie 2160p REMUX"
        ).copy(addonName = "AddonB")
        val lighter4kWebDl = stream(
            url = "https://debrid-c.example/4k-webdl.mkv",
            clientResolve = torboxResolve(season = null, episode = null).copy(fileIdx = 22),
            cacheState = StreamDebridCacheState.CACHED,
            name = "Movie 2160p WEB-DL"
        ).copy(addonName = "AddonC")
        val lighter1080p = stream(
            url = "https://debrid-d.example/1080p.mkv",
            clientResolve = torboxResolve(season = null, episode = null).copy(fileIdx = 23),
            cacheState = StreamDebridCacheState.CACHED,
            name = "Movie 1080p WEB-DL"
        ).copy(addonName = "AddonD")
        val uncached1080p = stream(
            url = "https://debrid-e.example/uncached-1080p.mkv",
            clientResolve = torboxResolve(season = null, episode = null, cached = false).copy(fileIdx = 24),
            cacheState = StreamDebridCacheState.NOT_CACHED,
            name = "Movie 1080p WEB-DL"
        ).copy(addonName = "AddonE")

        val pool = listOf(current4kRemux, uncached1080p, lighter1080p, lighter4kWebDl, other4kRemux)

        // Same quality picks the other 4K Remux
        assertSame(
            other4kRemux,
            SourceFailoverSelection.selectNextSameQualityInPlayer(pool, current4kRemux, emptySet(), null, null)
        )
        // Lighter version steps down from 4K Remux -> 4K WEB-DL (never uncached)
        assertSame(
            lighter4kWebDl,
            SourceFailoverSelection.selectLighterVersionInPlayer(pool, current4kRemux, emptySet(), null, null)
        )
        // Stepping down again skips uncached 1080p and picks cached 1080p
        val tried = listOfNotNull(
            SourceFailoverSelection.failoverKey(lighter4kWebDl),
            SourceFailoverSelection.addressKey(lighter4kWebDl.getStreamUrl()),
            SourceFailoverSelection.debridKey(lighter4kWebDl)
        ).toSet()
        assertSame(
            lighter1080p,
            SourceFailoverSelection.selectLighterVersionInPlayer(pool, current4kRemux, tried, null, null)
        )
    }
}
