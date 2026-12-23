package com.nuvio.tv.core.danexus

import com.nuvio.tv.domain.model.WatchedItem
import org.junit.Assert.*
import org.junit.Test

class ProfileRecommendationRulesTest {
    private fun row(key: String, from: Int, to: Int, id: String = "film") =
        ProfileRecommendation(key, from, to, id, "movie", "Filme", null, 1L)

    @Test fun titleIndicatorsUseStableViewerAndTitleIdentityOnly() {
        val outgoing = row("sent", 1, 2).copy(fromServerId = "active", toServerId = "other")
        val incoming = row("received", 2, 1, "tt123").copy(fromServerId = "other", toServerId = "active")
        val staleSlot = outgoing.copy(key = "stale", fromServerId = "old")
        val unrelated = outgoing.copy(key = "different", contentId = "other-film")
        val series = outgoing.copy(key = "series", type = "series")
        val dismissed = incoming.copy(key = "dismissed", remoteChange = "dismiss")
        assertEquals(listOf("sent", "received"), ProfileRecommendationRules.titleRows(
            listOf(outgoing, incoming, staleSlot, unrelated, series, dismissed), "active", "film", "tt123", "movie"
        ).map { it.key })
        assertTrue(ProfileRecommendationRules.titleRows(listOf(outgoing, incoming), "", "film", "tt123", "movie").isEmpty())
    }

    @Test fun receivingProfileSeesOnlyItsOwnRecommendations() {
        val rows = listOf(row("a", 1, 2), row("b", 3, 2), row("c", 1, 3))
        assertEquals(listOf("a", "b"), ProfileRecommendationRules.inbox(rows, 2, false, null).map { it.key })
        assertEquals(listOf("a"), ProfileRecommendationRules.inbox(rows, 2, false, 1).map { it.key })
    }

    @Test fun sentListBelongsToTheActiveSender() {
        val rows = listOf(row("a", 1, 2), row("b", 3, 2), row("c", 1, 3))
        assertEquals(listOf("a", "c"), ProfileRecommendationRules.inbox(rows, 1, true, null).map { it.key })
        assertEquals(listOf("c"), ProfileRecommendationRules.inbox(rows, 1, true, 3).map { it.key })
    }

    @Test fun sentCardsGroupOnlyConfirmedRecipientsFromTheSameSend() {
        val rows = listOf(
            row("a", 1, 2).copy(sendId = "send-a"),
            row("b", 1, 3).copy(sendId = "send-a"),
            row("c", 1, 4).copy(sendId = "send-b"),
            row("d", 1, 5),
            row("e", 1, 6, "other-film").copy(sendId = "send-a"),
            row("f", 3, 2).copy(sendId = "send-a")
        )

        val sent = ProfileRecommendationRules.cards(rows, 1, true, null)
        assertEquals(listOf(listOf("a", "b"), listOf("c"), listOf("d"), listOf("e")),
            sent.map { (_, group) -> group.map { it.key } })
        assertEquals(listOf("b"), ProfileRecommendationRules.cards(rows, 1, true, 3).single().second.map { it.key })
        assertEquals(listOf(listOf("a"), listOf("f")),
            ProfileRecommendationRules.cards(rows, 2, false, null).map { (_, group) -> group.map { it.key } })
    }

    @Test fun recommendingAgainReplacesOnlyTheSameSenderRecipientAndTitle() {
        val rows = listOf(row("old", 1, 2), row("other-profile", 1, 3), row("other-film", 1, 2, "second"))
        val updated = ProfileRecommendationRules.deliver(rows, row("new", 1, 2))
        assertEquals(listOf("new", "other-profile", "other-film"), updated.map { it.key })
        assertEquals(rows, ProfileRecommendationRules.deliver(rows, row("self", 1, 1)))
    }

    @Test fun unrelatedProfileCannotReadOrDismissARecommendation() {
        val rows = listOf(row("a", 1, 2))
        assertFalse(ProfileRecommendationRules.markSeen(rows, "a", 3).first().seen)
        assertTrue(ProfileRecommendationRules.markSeen(rows, "a", 2).first().seen)
        assertEquals(rows, ProfileRecommendationRules.dismiss(rows, "a", 3))
        assertTrue(ProfileRecommendationRules.dismiss(rows, "a", 2).isEmpty())
    }

    @Test fun deletingProfilePreventsRecommendationsFromReappearingInReusedSlot() {
        val rows = listOf(row("received", 1, 2), row("sent", 2, 3), row("unrelated", 1, 3))
        assertEquals(listOf("unrelated"), ProfileRecommendationRules.removeProfile(rows, 2).map { it.key })
    }

    @Test fun seriesIsWatchedOnlyWhenTheRecipientCompletedEveryExpectedEpisode() {
        val episodeOne = watched("series", season = 1, episode = 1)
        val episodeTwo = watched("series", season = 1, episode = 2)
        val expected = setOf("1:1", "1:2")

        assertFalse(ProfileRecommendationRules.isWatched(emptyList(), "series", "series", expected))
        assertFalse(ProfileRecommendationRules.isWatched(listOf(episodeOne), "series", "series", expected))
        assertTrue(ProfileRecommendationRules.isWatched(listOf(episodeOne, episodeTwo), "series", "series", expected))
        assertFalse(ProfileRecommendationRules.isWatched(listOf(episodeOne, episodeTwo), "other-series", "series", expected))
    }

    @Test fun movieAndLegacySeriesDoNotInferCompletionFromAnEpisode() {
        val parent = watched("movie")
        val episode = watched("series", season = 1, episode = 1)

        assertTrue(ProfileRecommendationRules.isWatched(listOf(parent), "movie", "movie", emptySet()))
        assertFalse(ProfileRecommendationRules.isWatched(listOf(episode), "series", "series", emptySet()))
        // Unknown episode inventory must not infer that an entire series is watched.
        assertFalse(ProfileRecommendationRules.isWatched(listOf(watched("series")), "series", "series", emptySet()))
    }

    @Test fun receivedAndSentCompletionBothFollowTheRecipientWithoutLeakingTheSender() {
        val recommendation = row("film", from = 1, to = 2)
        assertEquals(2, ProfileRecommendationRules.watchedRecipient(recommendation, 1, setOf(1, 2)))
        assertEquals(2, ProfileRecommendationRules.watchedRecipient(recommendation, 2, setOf(1, 2)))
        assertNull(ProfileRecommendationRules.watchedRecipient(recommendation, 3, setOf(1, 2, 3)))
        assertNull(ProfileRecommendationRules.watchedRecipient(recommendation, 1, setOf(1)))
    }

    private fun watched(contentId: String, season: Int? = null, episode: Int? = null) = WatchedItem(
        contentId = contentId,
        contentType = if (season == null) "movie" else "series",
        title = contentId,
        season = season,
        episode = episode,
        watchedAt = 1L
    )
    @Test fun unsupportedTypesCannotMasqueradeAsMoviesOrReplaceExistingRows() {
        val movie = row("movie",1,2)
        val unknown = row("unknown",1,2).copy(type="channel")
        assertEquals(listOf(movie),ProfileRecommendationRules.deliver(listOf(movie),unknown))
        assertEquals(listOf(movie,unknown),ProfileRecommendationRules.deliver(listOf(unknown),movie))
        val nonMovie = watched("film").copy(contentType="channel")
        assertFalse(ProfileRecommendationRules.isWatched(listOf(nonMovie),"film","movie",emptySet()))
        assertFalse(ProfileRecommendationRules.isWatched(listOf(watched("film")),"film","channel",emptySet()))
        assertFalse(ProfileRecommendationRules.isWatched(listOf(nonMovie),"film","channel",emptySet()))
        assertTrue(ProfileRecommendationRules.isWatched(listOf(watched("film")),"film","movie",emptySet()))
    }
}
