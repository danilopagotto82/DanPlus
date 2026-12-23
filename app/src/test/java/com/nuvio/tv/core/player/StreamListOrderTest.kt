package com.nuvio.tv.core.player

import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.Subtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamListOrderTest {
    private val server1080 = stream("Jellyfin", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv")
    private val tortoise720 = stream("Tortoise", "Movie.2023.720p.WEB-DL.DDP5.1-FLUX.mkv")
    private val tortoiseRemux = stream("Tortoise", "Movie.2023.2160p.UHD.BluRay.REMUX.TrueHD.7.1-FraMeSToR.mkv")
    private val tortoiseYify = stream("Tortoise", "Movie.2023.2160p.BluRay.x265-YIFY.mkv")
    private val aioWeb4k = stream("AIOStreams", "Movie.2023.2160p.WEB-DL.DDP5.1-FLUX.mkv")
    private val sourceOrder = listOf(server1080, tortoise720, tortoiseRemux, tortoiseYify, aioWeb4k)

    private fun order(streams: List<Stream> = sourceOrder) = StreamListOrder.of(streams, null) { it.key() }

    private fun orderWithPreferences(streams: List<Stream>, preferences: DebridStreamPreferences) =
        StreamListOrder.of(streams, preferences) { it.key() }

    private fun Stream.withSubtitle(language: String) = copy(
        subtitles = listOf(
            Subtitle(
                id = "subtitle-$language",
                url = "https://example.com/subtitles/$language.srt",
                lang = language,
                addonName = addonName,
                addonLogo = null
            )
        )
    )

    @Test fun allIsOneRankedListWithMediaServersRankedWithTheRest() {
        assertEquals(listOf(tortoiseRemux, aioWeb4k, server1080, tortoise720), order().apply(sourceOrder))
    }

    @Test fun linksTheQualityRulesExcludeAreHidden() {
        assertFalse(tortoiseYify in order().apply(sourceOrder))
    }

    @Test fun eachSourceIsRankedOnItsOwn() {
        val tortoise = sourceOrder.filter { it.addonName == "Tortoise" }
        assertEquals(listOf(tortoiseRemux, tortoise720), order().apply(tortoise))
        assertEquals(listOf(server1080), order().apply(sourceOrder.filter { it.addonName == "Jellyfin" }))
    }

    @Test fun theOrderIsTheOneBestQualityAutoPlayUses() {
        assertEquals(StreamQualityRank.rank(sourceOrder), order().apply(sourceOrder))
    }

    @Test fun aViewWithOnlyExcludedLinksStillShowsThem() {
        val yifyOnly = listOf(tortoiseYify)
        assertEquals(yifyOnly, order().apply(yifyOnly))
    }

    @Test fun linksThatArriveLaterGoLastUntilRankedAgain() {
        val ranked = order(sourceOrder.take(3))
        val withLate = sourceOrder
        assertFalse(ranked.covers(withLate))
        val shown = ranked.apply(withLate)
        assertEquals(listOf(tortoiseRemux, server1080, tortoise720), shown.take(3))
        assertEquals(setOf(tortoiseYify, aioWeb4k), shown.drop(3).toSet())
        assertTrue(order().covers(withLate))
    }

    @Test fun preferredSubtitleLanguagesRankAdvertisedTracksBeforeUnmatchedSources() {
        val noSubtitle = stream("No subtitle", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv")
        val portugal = stream("Portuguese PT", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv").withSubtitle("pt-PT")
        val genericPortuguese = stream("Portuguese generic", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv").withSubtitle("pt")
        val brazilianPortuguese = stream("Portuguese BR", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv").withSubtitle("pt-BR")
        val candidates = listOf(noSubtitle, portugal, genericPortuguese, brazilianPortuguese)
        val preferences = DebridStreamPreferences(preferredSubtitleLanguages = listOf("pt-br"))

        assertEquals(
            listOf(brazilianPortuguese, genericPortuguese, noSubtitle, portugal),
            orderWithPreferences(candidates, preferences).apply(candidates)
        )
    }

    @Test fun requiredSubtitleLanguagesNarrowOnlyWhenAdvertisedMetadataMatches() {
        val releaseNameOnly = stream("Release name only", "Movie.2023.1080p.WEB-DL.PT-BR.SUBS-FLUX.mkv")
        val english = stream("English subtitles", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv").withSubtitle("en")
        val brazilianPortuguese = stream("Brazilian subtitles", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv").withSubtitle("pt-BR")
        val candidates = listOf(releaseNameOnly, english, brazilianPortuguese)
        val preferences = DebridStreamPreferences(requiredSubtitleLanguages = listOf("pt-br"))

        assertEquals(listOf(brazilianPortuguese), orderWithPreferences(candidates, preferences).apply(candidates))
    }

    @Test fun requiredSubtitleLanguagesKeepOriginalPoolWhenNoSourceAdvertisesAMatch() {
        val noSubtitle = stream("No subtitle", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv")
        val english = stream("English subtitles", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv").withSubtitle("en")
        val candidates = listOf(noSubtitle, english)
        val preferences = DebridStreamPreferences(requiredSubtitleLanguages = listOf("pt-br"))

        assertEquals(candidates, orderWithPreferences(candidates, preferences).apply(candidates))
    }

    @Test fun autoPlayRankingAlsoUsesAdvertisedPreferredSubtitleLanguage() {
        val noSubtitle = stream("No subtitle", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv")
        val brazilianPortuguese = stream("Brazilian subtitles", "Movie.2023.1080p.WEB-DL.DDP5.1-FLUX.mkv").withSubtitle("pt-BR")
        val preferences = DebridStreamPreferences(preferredSubtitleLanguages = listOf("pt-br"))

        assertEquals(listOf(brazilianPortuguese, noSubtitle), StreamQualityRank.rank(listOf(noSubtitle, brazilianPortuguese), preferences))
    }

    private fun Stream.key() = "$addonName|${behaviorHints?.filename}"

    private fun stream(addon: String, filename: String): Stream = Stream(
        name = filename,
        title = null,
        description = null,
        url = "https://example.com/$addon/$filename",
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(
            notWebReady = null,
            bingeGroup = null,
            countryWhitelist = null,
            proxyHeaders = null,
            filename = filename
        ),
        addonName = addon,
        addonLogo = null
    )
    @Test fun staleOrderingCannotPublishAfterSourcesPreferencesOrModeChange() {
        val ranked = order()
        val prefs = DebridStreamPreferences()
        assertTrue(ranked.canPublish(sourceOrder, sourceOrder.toList(), prefs, prefs.copy(), true))
        assertFalse(ranked.canPublish(sourceOrder, sourceOrder.reversed(), prefs, prefs, true))
        assertFalse(ranked.canPublish(sourceOrder, sourceOrder.dropLast(1), prefs, prefs, true))
        assertFalse(ranked.canPublish(sourceOrder, sourceOrder, prefs,
            prefs.copy(preferredSubtitleLanguages = listOf("pt-br")), true))
        assertFalse(ranked.canPublish(sourceOrder, sourceOrder, prefs, prefs, false))
        assertFalse(order(sourceOrder.take(1)).canPublish(sourceOrder, sourceOrder, prefs, prefs, true))
    }
}
