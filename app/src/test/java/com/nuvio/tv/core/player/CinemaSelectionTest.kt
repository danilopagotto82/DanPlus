package com.nuvio.tv.core.player

import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamResolution
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import com.nuvio.tv.domain.model.Subtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaSelectionTest {
    private val dubbed = CinemaLanguage.DUBBED
    private val subtitled = CinemaLanguage.SUBTITLED
    private val settings = CinemaPreferences(enabled = true)
    private val device = CinemaDevice(maxHeight = 1080, metered = false)
    private val inputs = AutoPlaySelection.Inputs(
        mode = StreamAutoPlayMode.REGEX_MATCH,
        regexPattern = "[",
        source = StreamAutoPlaySource.ALL_SOURCES,
        installedAddonNames = setOf("Fixture A", "Fixture B"),
        selectedAddons = emptySet(),
        selectedPlugins = emptySet(),
        preferredBingeGroup = "previous-release"
    )
    private val movie = CinemaTarget("tt0000001", "tt0000001", null, null, 2024, "ja")
    private val episode = CinemaTarget("tt0000002", "tt0000002:1:3", 1, 3, null, "ja")
    private val sidecar = Subtitle("synthetic", "https://example.invalid/captions.vtt", "pt-BR", "Fixture A", null, true)

    @Test
    fun `fresh profiles use manual fallback and opt into cinema explicitly`() {
        assertFalse(CinemaPreferences().enabled)
        assertNull(CinemaPreferences().language)
        assertEquals(CinemaFallback.MANUAL, CinemaPreferences().fallback)
    }

    @Test
    fun `untyped flags and provider identifiers do not prove dubbed audio`() {
        val samples = listOf(
            stream("DUAL MULTI Portuguese"),
            stream("Áudio: PT-PT"),
            stream("Legendas: PT-BR"),
            stream("Áudio: JA, Legendas: PT-BR"),
            stream("Áudio: Português"),
            stream("Dublado", filename = "Filme.Legendado.PT-BR.1080p.mkv"),
            stream("", addon = "Dublado PT-BR").copy(url = "https://example.invalid/Dublado-PT-BR.mkv")
        )
        samples.forEach { assertNull(CinemaSelection.languageCandidate(it, "ja", dubbed)) }
        assertEquals("pt-BR", CinemaSelection.languageCandidate(stream("Áudio: PT-BR / JA"), "ja", dubbed)?.audioLanguage)
    }

    @Test
    fun `original audio and subtitle are evaluated on the same file`() {
        val original = stream("Áudio: JPN")
        val unrelatedSubtitle = stream("Áudio: EN").copy(subtitles = listOf(sidecar))
        assertTrue(select(listOf(original, unrelatedSubtitle), language = subtitled).isEmpty())
        assertNull(CinemaSelection.languageCandidate(original.copy(subtitles = listOf(sidecar)), null, subtitled))
        assertNull(CinemaSelection.languageCandidate(original.copy(subtitles = listOf(sidecar.copy(isStreamProvided = false))), "ja", subtitled))
        assertNull(CinemaSelection.languageCandidate(original.copy(subtitles = listOf(sidecar.copy(lang = "pt-PT"))), "ja", subtitled))
        assertNull(CinemaSelection.languageCandidate(stream("Audio: Original\nEmbedded subtitles: PT-BR forced"), "ja", subtitled))
        assertNull(CinemaSelection.languageCandidate(stream("Audio: PT-BR").copy(subtitles = listOf(sidecar)), "pt-PT", subtitled))

        val external = original.copy(subtitles = listOf(sidecar))
        val embedded = stream("Audio: Original\nEmbedded subtitles: pt-BR", filename = "Movie.720p.mkv")
        val ranked = select(listOf(external, embedded), language = subtitled)
        assertEquals(listOf(embedded, external), ranked.map { it.stream })
        assertEquals("ja", ranked.first().audioLanguage)
        assertEquals(sidecar, ranked.last().sidecar)
    }

    @Test
    fun `episode and language are validated before continuity`() {
        val wrong = stream("Áudio: PT-BR", filename = "Series.S01E02.1080p.mkv", group = "previous-release")
        val pack = stream("Áudio: PT-BR", filename = "Series.S01E03E04.1080p.mkv", group = "previous-release")
        val unrelatedLanguage = stream("Audio: JA", filename = "Series.S01E03.1080p.mkv", group = "previous-release")
        val unknownEpisode = stream("Áudio: PT-BR", filename = "Series.1080p.mkv", group = "previous-release")
        val fit = stream("Áudio: PT-BR", filename = "Series.S01E03.720p.mkv")
        assertEquals(listOf(fit), select(listOf(wrong, pack, unrelatedLanguage, unknownEpisode, fit), target = episode).map { it.stream })
        assertFalse(CinemaSelection.matchesIdentity(fit, episode, "Series.S01E04.720p.mkv"))
        assertTrue(CinemaSelection.matchesIdentity(fit, episode, "Series.S01E03-720p.mkv"))
    }

    @Test
    fun `cinema continuity considers all enabled sources regardless of legacy autoplay allowlist`() {
        val cachedGroup = stream("Áudio: PT-BR", filename = "Series.S01E03.720p.mkv", group = "previous-release")
        val fallback = stream("Áudio: PT-BR", filename = "Series.S01E03.1080p.mkv", addon = "Fixture B")
        assertEquals(cachedGroup, select(listOf(fallback, cachedGroup), target = episode).first().stream)
        assertEquals(
            listOf(cachedGroup, fallback),
            select(listOf(fallback, cachedGroup), target = episode, scope = inputs.copy(selectedAddons = setOf("Fixture B"))).map { it.stream }
        )
    }

    @Test
    fun `requirements exclusions and device facts hold for singleton and all-excluded pools`() {
        val cam = stream("Áudio: PT-BR", filename = "Movie.CAM.1080p.mkv")
        val secondCam = cam.copy(url = "https://example.invalid/second.mkv")
        val av1 = stream("Áudio: PT-BR", filename = "Movie.AV1.1080p.mkv")
        val fourK = stream("Áudio: PT-BR", filename = "Movie.2160p.mkv")
        val fullHd = stream("Áudio: PT-BR")
        assertTrue(select(listOf(cam)).isEmpty())
        assertTrue(select(listOf(cam, secondCam)).isEmpty())
        assertTrue(select(listOf(av1)).isEmpty())
        assertTrue(select(listOf(fourK)).isEmpty())
        assertTrue(select(listOf(fullHd), preferences = DebridStreamPreferences(requiredResolutions = listOf(DebridStreamResolution.P720))).isEmpty())
        assertEquals(fullHd, select(listOf(av1, fourK, fullHd)).single().stream)
    }

    @Test
    fun `device with unknown network or decoder capabilities uses conservative rules`() {
        val remux = stream("Áudio: PT-BR", filename = "Movie.REMUX.TrueHD.1080p.mkv")
        val maximum = settings.copy(quality = CinemaQuality.MAXIMUM, allowRemux = true)
        assertTrue(select(listOf(remux), config = maximum, hardware = CinemaDevice()).isEmpty())
        assertTrue(select(listOf(remux), config = maximum).isEmpty())
        assertEquals(remux, select(listOf(remux), config = maximum, hardware = device.copy(directTrueHd = true)).single().stream)
    }

    @Test
    fun `ready pool ranks all allowed sources and leaves pending sources unselected`() {
        val lower = stream("Audio: PT-BR", filename = "Movie.720p.mkv")
        val higher = stream("Audio: PT-BR", filename = "Movie.1080p.mkv", addon = "Fixture B")
        val checking = higher.copy(debridCacheStatus = StreamDebridCacheStatus("synthetic", "Fixture", StreamDebridCacheState.CHECKING))
        assertEquals(listOf(lower), select(listOf(lower, checking)).map { it.stream })
        assertEquals(listOf(higher, lower), select(listOf(lower, higher)).map { it.stream })
        assertEquals(listOf(lower, higher), select(listOf(lower, higher), config = settings.copy(quality = CinemaQuality.ECONOMY)).map { it.stream })
        assertNull(AutoPlaySelection.select(listOf(lower), inputs.copy(preferredBingeGroup = null), null))
    }

    @Test
    fun `manual and pending cases never evaluate another language`() {
        assertTrue(CinemaSelection.plan(emptyList(), CinemaFallback.MANUAL, checking = false) {
            error("manual should not evaluate alternatives")
        }.ranked.isEmpty())
        assertTrue(CinemaSelection.plan(emptyList(), CinemaFallback.AUTOMATIC, checking = true) {
            error("pending should wait for preferred candidates")
        }.ranked.isEmpty())
    }

    @Test
    fun `alternate language follows the explicit policy after an empty preferred result`() {
        val backup = select(listOf(stream("Áudio: PT-BR")))
        assertFalse(CinemaSelection.plan(backup, CinemaFallback.ASK, checking = false) {
            error("a preferred match should retain its language")
        }.askBeforePlaying)
        val ask = CinemaSelection.plan(emptyList(), CinemaFallback.ASK, checking = false) { backup }
        assertTrue(ask.askBeforePlaying)
        assertEquals(backup, ask.ranked)
        val auto = CinemaSelection.plan(emptyList(), CinemaFallback.AUTOMATIC, checking = false) { backup }
        assertFalse(auto.askBeforePlaying)
        assertEquals(backup, auto.ranked)
        assertTrue(CinemaSelection.plan(emptyList(), CinemaFallback.ASK, checking = false) { emptyList() }.ranked.isEmpty())
    }

    @Test
    fun `prefetched binge and filename paths still require the correct episode and eligible source`() {
        val wrong = stream("Audio: PT-BR", "Series.S01E04.720p.mkv", group = "previous-release")
        val excluded = stream("Audio: PT-BR", "Series.S01E03.2160p.mkv", group = "previous-release")
        val correct = stream("Audio: PT-BR", "Series.S01E03.720p.mkv", addon = "Fixture B")
        val prefetched = listOf(wrong, excluded, correct)
        val selection = continuation()
        assertTrue(selection.rank(prefetched, bingeOnly = true).isEmpty())
        assertTrue(selection.rank(prefetched, "Series.S01E04.720p.mkv", filenameOnly = true).isEmpty())
        assertEquals(correct, selection.rank(prefetched, "Series.S01E03.720p.mkv", filenameOnly = true).single().stream)
        assertEquals(correct, selection.rank(prefetched).single().stream)
    }

    @Test
    fun `automatic fallback waits for the eligible preferred pool and keeps verified tracks`() {
        val alternative = stream("Audio: JA", "Series.S01E03.720p.mkv").copy(subtitles = listOf(sidecar))
        val preferred = stream("Audio: PT-BR", "Series.S01E03.720p.mkv")
        val checking = preferred.copy(debridCacheStatus = StreamDebridCacheStatus("synthetic", "Fixture", StreamDebridCacheState.CHECKING))
        val automatic = continuation(CinemaFallback.AUTOMATIC)
        assertTrue(automatic.rank(listOf(alternative), allowAlternative = false).isEmpty())
        assertTrue(automatic.rank(listOf(alternative, checking)).isEmpty())
        assertTrue(continuation(CinemaFallback.ASK).rank(listOf(alternative)).isEmpty())
        assertTrue(continuation().rank(listOf(alternative)).isEmpty())
        assertEquals(preferred, automatic.rank(listOf(alternative, preferred)).single().stream)
        val pick = automatic.rank(listOf(alternative)).single()
        assertEquals(subtitled, pick.language)
        assertEquals("ja", pick.audioLanguage)
        assertEquals(sidecar, pick.sidecar)
        assertTrue(CinemaSelection.matchesResolved(pick, episode, alternative))
        assertFalse(CinemaSelection.matchesResolved(pick, episode, alternative.copy(subtitles = emptyList())))
        assertFalse(CinemaSelection.matchesResolved(pick, episode, alternative.copy(
            behaviorHints = alternative.behaviorHints?.copy(filename = "Series.S01E04.720p.mkv")
        )))
    }

    @Test
    fun `Cinema launch intent cannot be reused after a profile round trip`() {
        val intent = CinemaPlaybackIntent(dubbed, 9)
        assertEquals(intent, CinemaPlaybackIntent.decode(intent.encode()))
        assertTrue(intent.owns(1, 1, 9))
        assertFalse(intent.owns(1, 2, 10))
        assertFalse(intent.owns(1, 1, 11))
        assertNull(CinemaPlaybackIntent.decode(null))
        assertNull(CinemaPlaybackIntent.decode("9:unknown"))
    }

    @Test
    fun multilineReleaseMetadataAcrossAddons() {
        val oldLanguagePreference = DebridStreamPreferences(
            requiredLanguages = listOf(com.nuvio.tv.domain.model.DebridStreamLanguage.EN)
        )
        val ptAudio = stream("Audio: PT-BR")
        assertEquals(ptAudio, select(listOf(ptAudio), preferences = oldLanguagePreference).single().stream)
        val flag = "\uD83C\uDDE7\uD83C\uDDF7"
        assertNull(CinemaSelection.languageCandidate(stream(flag), "ja", dubbed))
        assertEquals("pt-BR", CinemaSelection.languageCandidate(stream("\uD83C\uDFA7 Audio: $flag / JA"), "ja", dubbed)?.audioLanguage)
        assertNull(CinemaSelection.languageCandidate(stream("Legendas: $flag"), "ja", dubbed))
        val actual = stream("1080p WEB-DL\nDublado PT-BR\n2 GB", addon = "Fixture B")
        val misleading = stream("Legendas PT-BR", addon = "Dublado PT-BR")
        assertEquals(listOf(actual), select(listOf(misleading, actual), scope = inputs.copy(
            selectedAddons = setOf("Dublado PT-BR")
        )).map { it.stream })
    }

    @Test
    fun light4kBeatsHeavy4kAndFullHdWhenWithinMeasuredBudget() {
        val light = stream("Audio: PT-BR", "Movie.2160p.mkv").copy(durationMs = 7_200_000L,
            behaviorHints = StreamBehaviorHints(null, null, null, null, videoSize = 4_000_000_000L, filename = "Movie.2160p.mkv"))
        val heavy = light.copy(behaviorHints = light.behaviorHints?.copy(videoSize = 80_000_000_000L))
        val hd = stream("Audio: PT-BR", "Movie.1080p.mkv").copy(durationMs = 7_200_000L,
            behaviorHints = StreamBehaviorHints(null, null, null, null, videoSize = 2_000_000_000L, filename = "Movie.1080p.mkv"))
        val ranked = CinemaSelection.candidates(listOf(heavy, hd, light), inputs, DebridStreamPreferences(),
            settings, device.copy(maxHeight = 2160), movie, dubbed, measuredMbps = 25.0)
        assertEquals(listOf(light, hd), ranked.map { it.stream })
    }

    private fun continuation(fallback: CinemaFallback = CinemaFallback.MANUAL) =
        CinemaContinuation(episode, inputs, DebridStreamPreferences(), settings.copy(fallback = fallback), device, dubbed)

    private fun select(
        streams: List<Stream>,
        target: CinemaTarget = movie,
        language: CinemaLanguage = dubbed,
        config: CinemaPreferences = settings,
        hardware: CinemaDevice = device,
        scope: AutoPlaySelection.Inputs = inputs,
        preferences: DebridStreamPreferences = DebridStreamPreferences()
    ) = CinemaSelection.candidates(streams, scope, preferences, config, hardware, target, language)

    private fun stream(
        label: String,
        filename: String = "Movie.1080p.mkv",
        addon: String = "Fixture A",
        group: String? = null
    ) = Stream(
        name = null,
        title = null,
        description = label,
        url = "https://example.invalid/source.mkv",
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(null, group, null, null, filename = filename),
        addonName = addon,
        addonLogo = null
    )
}
