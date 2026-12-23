package com.nuvio.tv.core.player

import com.nuvio.tv.core.debrid.DirectDebridStreamFilter
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.Subtitle
import org.junit.Assert.*
import org.junit.Test

class PlaybackLanguageSelectionIntegrationTest {
    private fun stream(addon: String, filename: String, group: String? = null, url: String = "https://example.com/video") = Stream(
        name = filename, title = null, description = null, url = url, ytId = null,
        infoHash = null, fileIdx = null, externalUrl = null,
        behaviorHints = StreamBehaviorHints(notWebReady = null, bingeGroup = group,
            countryWhitelist = null, proxyHeaders = null, filename = filename),
        addonName = addon, addonLogo = null
    )

    private fun pick(
        streams: List<Stream>, choice: PlaybackLanguageChoice,
        mode: StreamAutoPlayMode = StreamAutoPlayMode.REGEX_MATCH,
        regex: String = "REMUX", group: String? = null,
        selected: Set<String> = emptySet()
    ) = StreamAutoPlaySelector.selectAutoPlayStream(
        streams = streams, mode = mode, regexPattern = regex,
        source = StreamAutoPlaySource.INSTALLED_ADDONS_ONLY,
        installedAddonNames = setOf("A", "B"), selectedAddons = selected,
        selectedPlugins = emptySet(), preferredBingeGroup = group,
        preferBingeGroupInSelection = group != null,
        debridStreamPreferences = DebridStreamPreferences(), languageChoice = choice, contentName = "Movie"
    )

    @Test fun regexPreservesPatternAndRequiresPortugueseWhenDubbed() {
        val english = stream("A", "Movie.2160p.REMUX.EN.mkv")
        val dual = stream("A", "Movie.2160p.REMUX.DUAL.PT-BR.EN.mkv")
        val wrongQuality = stream("A", "Movie.1080p.WEB-DL.PT-BR.mkv")
        assertEquals(dual, pick(listOf(english, wrongQuality, dual), PlaybackLanguageChoice.DUBBED))
        assertEquals(english, pick(listOf(english, wrongQuality, dual), PlaybackLanguageChoice.DEFAULT))
    }

    @Test fun unknownOrSubtitleOnlyDoesNotProveDubbedAudio() {
        val unknown = stream("A", "Movie.2160p.REMUX.mkv")
        val sidecar = unknown.copy(subtitles = listOf(Subtitle("pt", "https://example.com/a.srt", "pt-BR", "A", null)))
        val labeled = stream("A", "Movie.2160p.REMUX.PT-BR.SUBS.mkv")
        val urlOnly = stream("A", "Movie.2160p.REMUX.mkv", url = "https://example.com/pt-br/video")
        val dualUnknown = stream("A", "Movie.2160p.REMUX.DUAL.mkv")
        assertNull(pick(listOf(unknown, sidecar, labeled, urlOnly, dualUnknown), PlaybackLanguageChoice.DUBBED))
    }

    @Test fun contentTitleAloneDoesNotProvePortugueseAudio() {
        val titleOnly = stream("A", "Portuguese.Movie.2160p.REMUX.EN.mkv")
        assertEquals(Int.MAX_VALUE, DirectDebridStreamFilter.portugueseAudioRank(titleOnly, "Portuguese Movie"))
    }

    @Test fun preferredBingeCannotBypassExplicitDubbedRequirement() {
        val english = stream("A", "Movie.2160p.REMUX.EN.mkv", "old")
        val dubbed = stream("A", "Movie.2160p.REMUX.PT-BR.mkv", "new")
        assertEquals(dubbed, pick(listOf(english, dubbed), PlaybackLanguageChoice.DUBBED, group = "old"))
        assertEquals(english, pick(listOf(english, dubbed), PlaybackLanguageChoice.DEFAULT, group = "old"))
    }

    @Test fun disabledAddonIsNotIntroducedByLanguageSelection() {
        val disabled = stream("B", "Movie.2160p.REMUX.PT-BR.mkv")
        val enabled = stream("A", "Movie.2160p.REMUX.EN.mkv")
        assertNull(pick(listOf(disabled, enabled), PlaybackLanguageChoice.DUBBED, selected = setOf("A")))
    }

    @Test fun unknownEmbeddedSubtitleDoesNotRemoveRemux() {
        val remux = stream("A", "Movie.2160p.UHD.BluRay.REMUX.TrueHD-FraMeSToR.mkv")
        val web = stream("B", "Movie.1080p.WEB-DL.mkv").copy(subtitles = listOf(
            Subtitle("pt", "https://example.com/a.srt", "pt-BR", "B", null)
        ))
        val ranked = StreamQualityRank.rank(listOf(web, remux), DebridStreamPreferences(), PlaybackLanguageChoice.SUBTITLED, "Movie")
        assertTrue(remux in ranked)
        assertEquals(remux, ranked.first())
    }

    @Test fun mixedAudioAndSubtitleIconsRecognizePortugueseAudio() {
        val candidate = stream("A", "Movie.1080p.WEB-DL.mkv").copy(
            description = "\uD83C\uDF0D PT · EN · \uD83D\uDCAC PT"
        )
        val english = candidate.copy(description = "\uD83C\uDF0D EN · \uD83D\uDCAC PT")
        assertEquals(1, DirectDebridStreamFilter.portugueseAudioRank(candidate, "Movie"))
        assertEquals(Int.MAX_VALUE, DirectDebridStreamFilter.portugueseAudioRank(english, "Movie"))
    }

    @Test fun advertisedQualityDoesNotMistakeAddonNameForResolution() {
        val web = stream("Fire 4K Max", "Movie.1080p.WEB-DL.PT.mkv")
            .copy(name = "Fire 4K Max")
        assertEquals("1080p WEB-DL", DirectDebridStreamFilter.advertisedQualityLabel(web))
        val unknown = stream("Fire 4K Max", "Movie.PT.mkv").copy(name = "Fire 4K Max")
        assertNull(DirectDebridStreamFilter.advertisedQualityLabel(unknown))
    }

    @Test fun flagsAndRegionalPortugueseAreRanked() {
        val base = stream("A", "Movie.2160p.REMUX.mkv")
        assertEquals(0, DirectDebridStreamFilter.portugueseAudioRank(base.copy(description = "\uD83C\uDDE7\uD83C\uDDF7"), "Movie"))
        assertEquals(2, DirectDebridStreamFilter.portugueseAudioRank(base.copy(description = "\uD83C\uDDF5\uD83C\uDDF9"), "Movie"))
        assertEquals(2, DirectDebridStreamFilter.portugueseAudioRank(base.copy(description = "PT-PT"), "Movie"))
    }
}