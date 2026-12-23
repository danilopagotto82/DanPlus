package com.nuvio.tv.core.scout

import com.nuvio.tv.domain.model.WatchedItem
import org.junit.Assert.*
import org.junit.Test

class ProfileHistoryIndexTest {
    @Test fun signatureCalendarAlwaysHasSevenColumnsAndEveryDateExactlyOnce() {
        for (year in 2024..2028) for (month in 1..12) {
            val value = java.time.YearMonth.of(year, month)
            val cells = com.nuvio.tv.ui.screens.settings.signatureCalendarCells(value)
            assertEquals(0, cells.size % 7)
            assertEquals((1..value.lengthOfMonth()).map(value::atDay), cells.filterNotNull())
            assertEquals(value.atDay(1).dayOfWeek.value % 7, cells.indexOfFirst { it != null })
        }
    }

    @Test fun signatureSummaryUsesExactDistinctEpisodesAndLocalRatingRows() {
        val now = 1766000000000L
        val rows = listOf(WatchedItem("s", "series", "Series", 1, 1, now - 1000),
            WatchedItem("s", "tv", "Series", 1, 1, now - 500),
            WatchedItem("s", "series", "Series", 1, 2, now),
            WatchedItem("s", "movie", "Movie", watchedAt = now))
        val vote = com.nuvio.tv.domain.model.ScoutRatingEntry(
            com.nuvio.tv.domain.model.ScoutTitle("s", "movie", "Movie"),
            com.nuvio.tv.domain.model.ScoutRating.LOVE, now)
        val period = historyPeriods(rows, listOf(vote, vote.copy(source = "import")), now, java.time.ZoneOffset.UTC).first()
        assertEquals(2, period.episodes)
        assertEquals(setOf(1, 2), period.episodeRows.map { it.episode }.toSet())
        assertTrue(period.episodeRows.all { !it.series.movie })
        assertEquals(listOf(vote), period.ratingRows)
    }

    @Test fun periodsCountUniqueTitlesAndOnlyLocalVotes() {
        val first = 1735689599000L
        val last = first + 2000
        val vote = com.nuvio.tv.domain.model.ScoutRatingEntry(
            com.nuvio.tv.domain.model.ScoutTitle("x","series","Show"),
            com.nuvio.tv.domain.model.ScoutRating.LOVE, last)
        val data = listOf(WatchedItem("x","series","Show",1,1,first),
            WatchedItem("x","tv","Show",1,1,last), WatchedItem("x","tv","Show",1,2,last),
            WatchedItem("x","movie","Movie",watchedAt = last,poster = "cached"),
            WatchedItem("y","movie","Future",watchedAt = last + 1),
            WatchedItem("z","movie","Seconds",watchedAt = 1735689599L))
        val result = historyPeriods(data, listOf(vote, vote.copy(source = "import")), last, java.time.ZoneOffset.UTC)
        assertEquals(listOf(null, 2025, 2024), result.map { it.year })
        assertEquals(2, result.first().titles.size)
        assertEquals(setOf("y", "z"), result.first().undatedTitles.map { it.id }.toSet())
        assertTrue(result.first().undatedTitles.all { it.lastWatched == 0L })
        assertTrue(result.drop(1).all { it.undatedTitles.isEmpty() })
        assertEquals("cached", result.first().films.single().poster)
        assertEquals(2, result.first().episodes)
        assertEquals(1, result.last().episodes)
        assertEquals(listOf("Show"), result.first().favorites)
        assertEquals(2, result[1].months.first())
        assertEquals(1, result.last().months.last())
        assertEquals(first, result.first().first)
        assertNull(historyPeriods(emptyList(), null, last).single().ratings)
    }

    @Test fun missingHistoryPosterUsesOnlyUnambiguousTypedProfileEvidence() {
        val time = 1735689601000L
        val rows = listOf(
            WatchedItem("same", "movie", "Movie", watchedAt = time),
            WatchedItem("same", "series", "Series", watchedAt = time),
            WatchedItem("unknown", "movie", "Undated", watchedAt = 0L),
            WatchedItem("conflict", "movie", "Older", watchedAt = time - 2000L, poster = "old"),
            WatchedItem("conflict", "movie", "Newer", watchedAt = time),
            WatchedItem("unmatched", "series", "Unmatched", watchedAt = time))
        fun vote(id: String, type: String, poster: String) = com.nuvio.tv.domain.model.ScoutRatingEntry(
            com.nuvio.tv.domain.model.ScoutTitle(id, type, id, poster),
            com.nuvio.tv.domain.model.ScoutRating.LOVE, time)
        val ratings = listOf(vote("same", "movie", "film"), vote("same", "tv", "series"),
            vote("unknown", "movie", "undated"), vote("conflict", "movie", "different"),
            vote("unmatched", "movie", "wrong-type"))
        val result = historyPeriods(rows, ratings, time, java.time.ZoneOffset.UTC)
        val all = result.first()
        assertEquals("film", all.titles.single { it.id == "same" && it.movie }.poster)
        assertEquals("series", all.titles.single { it.id == "same" && !it.movie }.poster)
        assertEquals("undated", all.undatedTitles.single().poster)
        assertNull(all.titles.single { it.id == "unmatched" }.poster)
        val recent = result.single { it.year == 2025 }
        assertNull(recent.titles.single { it.id == "conflict" }.poster)
        assertTrue(recent.days.values.flatten().filter { it.id == "same" }.all { it.poster != null })
    }

    @Test fun allTitlesAreReachableBeyond400WithoutDuplicatePages() {
        val index = ProfileHistoryIndex((1..701).map { WatchedItem("tt$it", "movie", "Film $it", watchedAt = it.toLong()) })
        assertEquals(701, index.total)
        val pages = (0..700 step 40).flatMap { index.page(it) }
        assertEquals(701, pages.size)
        assertEquals(701, pages.map { it.id }.distinct().size)
        assertEquals("tt701", pages.first().id)
        assertEquals("tt1", pages.last().id)
        assertTrue(index.page(701).isEmpty())
    }
    @Test fun countsTypedTitlesAndDistinctEpisodesRatherThanReplays() {
        val index = ProfileHistoryIndex(listOf(
            WatchedItem("tmdb:1", "movie", "Film", watchedAt = 10),
            WatchedItem("tmdb:1", "series", "Show", 1, 1, 20),
            WatchedItem("tmdb:1", "tv", "Show", 1, 1, 30),
            WatchedItem("tmdb:1", "series", "Show", 1, 2, 40),
            WatchedItem("bad", "channel", "Unknown", watchedAt = 50)))
        assertEquals(2, index.total)
        assertEquals(1, index.movies)
        assertEquals(1, index.series)
        assertEquals(2, index.page(0).first().episodeCount)
        assertEquals(40L, index.page(0).first().lastWatched)
    }
    @Test fun ownerIdentityAndRevisionRejectStaleAtoBtoAResults() {
        val identities = listOf(1 to "adult-a", 2 to "adult-b")
        val a = requireNotNull(profileHistoryOwner(1,4,8,true,identities))
        assertEquals(a,profileHistoryOwner(1,4,8,true,identities.reversed()))
        assertNotEquals(a,profileHistoryOwner(2,5,8,true,identities))
        assertNotEquals(a,profileHistoryOwner(1,6,8,true,identities))
        assertNotEquals(a,profileHistoryOwner(1,4,9,true,identities))
        assertNotEquals(a,profileHistoryOwner(1,4,8,true,listOf(1 to "replacement",2 to "adult-b")))
        assertNull(profileHistoryOwner(1,4,8,false,identities))
        assertNull(profileHistoryOwner(1,4,8,true,identities+ (1 to "duplicate")))
        assertNull(profileHistoryOwner(1,4,8,true,identities+ (3 to "adult-a")))
        assertNull(profileHistoryOwner(1,4,8,true,listOf(2 to "adult-b")))
        assertNotNull(profileHistoryOwner(1,4,8,true,listOf(1 to null)))
    }

    @Test fun pagesDoNotExposeBackingSnapshotAndKeepDeterministicReplayTie() {
        val history = (1..700).map { WatchedItem("tt$it","movie","Title $it",watchedAt=it.toLong()) }
        val index = ProfileHistoryIndex(history + listOf(
            WatchedItem("tt701","movie","Z",watchedAt=701),
            WatchedItem("tt701","movie","A",watchedAt=701)))
        val page = index.page(0,40)
        assertEquals("A",page.first().name)
        // Even an unsafe caller must not be able to mutate the backing snapshot.
        runCatching { (page as MutableList<ProfileHistoryIndex.Title>).clear() }
        assertEquals(701,index.total)
        assertEquals(701,index.movies)
        assertEquals("A",index.page(0,40).first().name)
        assertEquals(701,(0..700 step 40).flatMap { index.page(it) }.size)
        assertTrue(index.page(Int.MAX_VALUE).isEmpty())
    }

    @Test fun replayEventsKeepRepeatedViewingsAndDeduplicateOnlyExactRetries() {
        val owner = ReplayHistoryOwner("installation-a", "profile-a")
        val events = (1..701).map {
            ReplayHistoryEvent(java.util.UUID(0L, it.toLong()), owner, "film", true, null, null, 100L)
        }
        val index = requireNotNull(ReplayHistoryIndex.create(owner, events + events.first()))
        assertEquals(701, index.total)
        val pages = (0..700 step 40).flatMap { index.page(it) }
        assertEquals(701, pages.size)
        assertEquals(701, pages.map { it.eventId }.distinct().size)
        assertEquals(events, pages)
        assertTrue(index.page(Int.MAX_VALUE).isEmpty())
        val page = index.page(0)
        runCatching { (page as MutableList<ReplayHistoryEvent>).clear() }
        assertEquals(701, index.total)
        assertEquals(events.first(), index.page(0).first())
    }

    @Test fun replayIndexRejectsConflictingIdsAndOtherOwners() {
        val owner = ReplayHistoryOwner("account-a", "profile-a")
        val event = ReplayHistoryEvent(java.util.UUID(0, 1), owner, "film", true, null, null, 1)
        assertNull(ReplayHistoryIndex.create(owner, listOf(event, event.copy(completedAtMs = 2))))
        assertNull(ReplayHistoryIndex.create(owner, listOf(event.copy(owner = owner.copy(stableProfileId = "replacement")))))
        assertNull(ReplayHistoryIndex.create(owner, listOf(event.copy(owner = owner.copy(accountOrInstallationId = "account-b")))))
        assertNull(ReplayHistoryIndex.create(owner.copy(stableProfileId = ""), emptyList()))
        assertNull(ReplayHistoryIndex.create(owner, listOf(event.copy(completedAtMs = 0))))
        assertNull(ReplayHistoryIndex.create(owner, listOf(event.copy(contentId = ""))))
        assertNull(ReplayHistoryIndex.create(owner, listOf(event.copy(season = 1))))
        assertNull(ReplayHistoryIndex.create(owner, listOf(event.copy(movie = false))))
    }

    @Test fun replayIndexDoesNotInventLegacyEventsAndOrdersExplicitEpisodes() {
        val owner = ReplayHistoryOwner("installation-a", "profile-a")
        assertEquals(0, requireNotNull(ReplayHistoryIndex.create(owner, emptyList())).total)
        val first = ReplayHistoryEvent(java.util.UUID(0, 1), owner, "show", false, 0, 1, 10)
        val second = first.copy(eventId = java.util.UUID(0, 2), completedAtMs = 20)
        val index = requireNotNull(ReplayHistoryIndex.create(owner, listOf(first, second, first)))
        assertEquals(listOf(second, first), index.page(0))
        assertNull(ReplayHistoryIndex.create(owner, listOf(first.copy(season = -1))))
        assertNull(ReplayHistoryIndex.create(owner, listOf(first.copy(episode = 0))))
    }

}

class ReplayPlaybackEvidenceTest {
    private val owner = ReplayHistoryOwner("fixture", "profile")
    private fun fresh() = ReplayPlaybackEvidence(owner, "film", true, null, null)
    private fun play(e: ReplayPlaybackEvidence, from: Long = 0, to: Long = 120000) {
        for (pos in from..to step 500L) e.sample(pos, 120000, pos + 100, true, 1f)
    }
    @Test fun fullPlaybackProducesOneStableEventAndAnotherOpeningHasDistinctId() {
        val a = fresh(); play(a)
        val first = requireNotNull(a.finish(120000, 120000, 1))
        assertEquals(first, a.finish(120000, 120000, 2))
        val b = fresh(); play(b)
        val second = requireNotNull(b.finish(120000, 120000, 3))
        assertNotEquals(first.eventId, second.eventId)
        assertEquals(2, requireNotNull(ReplayHistoryIndex.create(owner, listOf(first, first, second))).total)
    }
    @Test fun resumeSeekAndFalseEndDoNotCount() {
        val resumed = fresh(); play(resumed, 60000)
        assertNull(resumed.finish(120000, 120000, 1))
        val seek = fresh(); play(seek, 0, 1000); seek.discontinuity(); play(seek, 119000)
        assertNull(seek.finish(120000, 120000, 1))
        val early = fresh(); play(early, 0, 60000)
        assertNull(early.finish(120000, 120000, 1))
    }
    @Test fun explicitRewindAllowsGenuineCompletionWithoutCountingOverlapTwice() {
        val e = fresh()
        play(e, 0, 60000)
        e.discontinuity()
        for (pos in 30000L..120000L step 500L) e.sample(pos, 120000, pos + 31000, true, 1f)
        assertNotNull(e.finish(120000, 120000, 1))
        val overlap = fresh()
        play(overlap, 0, 60000)
        overlap.discontinuity()
        for (pos in 0L..60000L step 500L) overlap.sample(pos, 120000, pos + 61000, true, 1f)
        overlap.discontinuity()
        for (pos in 119000L..120000L step 500L) overlap.sample(pos, 120000, pos + 3000, true, 1f)
        assertNull(overlap.finish(120000, 120000, 1))
    }
    @Test fun explicitSeekCreditsOnlyWatchedIntervalsAndRequiresFreshEndEvidence() {
        val complete = fresh()
        play(complete, 0, 60000)
        complete.discontinuity()
        for (pos in 65000L..120000L step 500L) complete.sample(pos, 120000, pos + 1000, true, 1f)
        assertNotNull(complete.finish(120000, 120000, 1))
        val incomplete = fresh()
        play(incomplete, 0, 60000)
        incomplete.discontinuity()
        for (pos in 90000L..120000L step 500L) incomplete.sample(pos, 120000, pos + 1000, true, 1f)
        assertNull(incomplete.finish(120000, 120000, 1))
        val stale = fresh(); play(stale, 0, 119500); stale.discontinuity()
        assertNull(stale.finish(120000, 120000, 1))
    }
    @Test fun unexpectedDiscontinuityAndClockRollbackRemainTerminal() {
        val unexpected = fresh()
        play(unexpected, 0, 60000); unexpected.unexpectedDiscontinuity()
        play(unexpected, 60500)
        assertNull(unexpected.finish(120000, 120000, 1))
        val clock = fresh()
        play(clock, 0, 60000); clock.discontinuity()
        clock.sample(60000, 120000, 1, true, 1f)
        play(clock, 60500)
        assertNull(clock.finish(120000, 120000, 1))
    }
    @Test fun elapsedGapAndWrongDurationAndInvalidatedOwnerNeverProduceEvent() {
        val gap = fresh(); gap.sample(0, 120000, 0, true, 1f)
        gap.sample(60000, 120000, 500, true, 1f); play(gap, 60500)
        assertNull(gap.finish(120000, 120000, 1))
        val wrong = fresh(); play(wrong)
        assertNull(wrong.finish(130000, 130000, 1))
        val stale = fresh(); play(stale); stale.invalidate()
        assertNull(stale.finish(120000, 120000, 1))
    }
}

class ReplayHistoryPresentationTest {
    private val owner = ReplayHistoryOwner("account-a", "profile-a")
    private fun event(n: Long, movie: Boolean = true, id: String = "same") =
        ReplayHistoryEvent(java.util.UUID(0, n), owner, id, movie,
            if (movie) null else 1, if (movie) null else 2, n)

    @Test fun allObservedSessionsRemainReachableAndDistinct() {
        val events = (1..701).map { event(it.toLong()) }
        val index = requireNotNull(ReplayHistoryIndex.create(owner, events))
        val titles = ProfileHistoryIndex(listOf(WatchedItem("same", "movie", "Film", watchedAt = 1)))
        val presentation = ReplayHistoryPresentation(index, titles)
        val pages = (0 until presentation.total step 5).flatMap { presentation.page(it, 5) }
        assertEquals(701, presentation.total)
        assertEquals(701, pages.map { it.eventId }.distinct().size)
        assertEquals(events.last().eventId, pages.first().eventId)
        assertTrue(pages.all { it.name == "Film" })
        assertTrue(presentation.page(701, 5).isEmpty())
    }

    @Test fun legacyRecordsSupplyTypedNamesButNeverInventSessions() {
        val titles = ProfileHistoryIndex(listOf(
            WatchedItem("same", "movie", "Movie title", watchedAt = 1),
            WatchedItem("same", "series", "Series title", 1, 2, 2),
            WatchedItem("legacy-only", "movie", "Older", watchedAt = 3)))
        val events = listOf(event(1), event(2, false), event(3, id = "unresolved-id"))
        val view = ReplayHistoryPresentation(requireNotNull(ReplayHistoryIndex.create(owner, events)), titles)
        val rows = view.page(0, 5)
        assertEquals(3, rows.size)
        assertNull(rows[0].name)
        assertEquals("Series title", rows[1].name)
        assertEquals(1, rows[1].season)
        assertEquals(2, rows[1].episode)
        assertEquals("Movie title", rows[2].name)
        assertEquals(0, ReplayHistoryPresentation(requireNotNull(ReplayHistoryIndex.create(owner, emptyList())), titles).total)
    }

    @Test fun displayOwnerRequiresLiveAccountAndStableProfile() {
        val p = ProfileHistoryOwner(1, 2, 3, "profile-a")
        assertEquals(owner, replayHistoryDisplayOwner(p, "account-a", true))
        assertNull(replayHistoryDisplayOwner(p, "account-a", false))
        assertNull(replayHistoryDisplayOwner(p, null, true))
        assertNull(replayHistoryDisplayOwner(p.copy(stableId = null), "account-a", true))
        assertNotEquals(owner, replayHistoryDisplayOwner(p, "account-b", true))
        assertNotEquals(owner, replayHistoryDisplayOwner(p.copy(stableId = "replacement"), "account-a", true))
    }
}

class ReplayMpvEvidenceTest {
    private val owner = ReplayHistoryOwner("fixture", "profile")
    @Test fun exactEntryAndRelayAreRequiredForNativeEof() {
        val identity = ReplayMpvIdentity(2, 3, 4)
        assertTrue(identity.matches(2, 3, 4))
        assertFalse(identity.matches(2, 3, null))
        assertFalse(identity.matches(1, 3, 4))
        assertFalse(identity.matches(2, 5, 4))
        assertTrue(identity.exactEof("eof", 4, null))
        assertFalse(identity.exactEof("eof", null, null))
        assertFalse(identity.exactEof("eof", 5, null))
        assertFalse(identity.exactEof("stop", 4, null))
        assertFalse(identity.exactEof("eof", 4, "error"))
    }
    @Test fun nativeEofUsesOnlyFreshObservedNearEndEvidence() {
        fun playback(to: Long) = ReplayPlaybackEvidence(owner, "movie", true, null, null).also { e ->
            for (pos in 0L..to step 500L) e.sample(pos, 120000, pos + 100, true, 1f)
        }
        val e = playback(119500)
        assertNotNull(e.finishObservedEof(120100, 1))
        assertNull(playback(119500).finishObservedEof(125000, 1))
        assertNull(playback(60000).finishObservedEof(60100, 1))
        val seek = playback(119500); seek.discontinuity()
        assertNull(seek.finishObservedEof(120100, 1))
    }
}

class ReplayHistoryStatisticsTest {
    private val owner = ReplayHistoryOwner("fixture-account", "fixture-profile")
    private fun event(n: Long, movie: Boolean, episode: Int? = null) = ReplayHistoryEvent(
        java.util.UUID(0, n), owner, "same", movie, if (movie) null else 1, episode, n)
    private fun rating(type: String, value: com.nuvio.tv.domain.model.ScoutRating,
        source: String? = null) = com.nuvio.tv.domain.model.ScoutRatingEntry(
        com.nuvio.tv.domain.model.ScoutTitle("same", type, "Fixture"), value, 1, source)
    @Test fun typedItemCountsExcludeDifferentEpisodesAndExactRetry() {
        val e = listOf(event(1,true), event(2,true), event(3,false,1), event(4,false,2), event(5,false,1))
        val index = requireNotNull(ReplayHistoryIndex.create(owner, e + e.first()))
        assertEquals(ReplayHistoryIndex.Summary(2,3,2), index.summary)
        val view = ReplayHistoryPresentation(index, ProfileHistoryIndex(emptyList()))
        assertEquals(listOf(2,1,2,2,2), view.page(0, 5).map { it.sessions })
        assertEquals(index.summary, view.summary)
        assertEquals(2, view.page(4, 1).single().sessions)
        assertFalse(view.ratingsAvailable)
        assertTrue(view.page(0,5).all { it.rating == null })
    }
    @Test fun explicitTitleRatingsAreTypedAndImportedOriginRemainsVisible() {
        val e = listOf(event(1,true), event(2,false,1))
        val index = requireNotNull(ReplayHistoryIndex.create(owner, e))
        val view = ReplayHistoryPresentation(index, ProfileHistoryIndex(emptyList()), listOf(
            rating("movie", com.nuvio.tv.domain.model.ScoutRating.LOVE),
            rating("tv", com.nuvio.tv.domain.model.ScoutRating.NOT_FOR_ME, "fixture-tracker")))
        assertTrue(view.ratingsAvailable)
        val rows = view.page(0,5)
        assertEquals(com.nuvio.tv.domain.model.ScoutRating.NOT_FOR_ME, rows[0].rating)
        assertTrue(rows[0].imported)
        assertEquals(com.nuvio.tv.domain.model.ScoutRating.LOVE, rows[1].rating)
        assertFalse(rows[1].imported)
    }
    @Test fun missingOrAmbiguousRatingsNeverBecomeDislikes() {
        val e = event(1,true)
        val index = requireNotNull(ReplayHistoryIndex.create(owner, listOf(e)))
        for (ratings in listOf(emptyList(), listOf(rating("series", com.nuvio.tv.domain.model.ScoutRating.LIKE)),
            listOf(rating("movie", com.nuvio.tv.domain.model.ScoutRating.LIKE),
                rating("movie", com.nuvio.tv.domain.model.ScoutRating.NOT_FOR_ME)))) {
            val view = ReplayHistoryPresentation(index, ProfileHistoryIndex(emptyList()), ratings)
            assertTrue(view.ratingsAvailable)
            assertNull(view.page(0,1).single().rating)
        }
    }
}


class ReplayContinuationTest {
    private val owner = ReplayHistoryOwner("fixture","profile")
    private fun fresh(who: ReplayHistoryOwner = owner, id: String = "film") =
        ReplayPlaybackEvidence(who,id,true,null,null)
    private val media = "fixture-content-address:1:120000"
    private fun play(e: ReplayPlaybackEvidence, start: Long, end: Long) {
        for (p in start..end step 500L) e.sample(p,120000,p-start+100,true,1f)
    }

    @Test fun preAdmissionUnknownDurationAndPausedSamplesDoNotDestroyResume() {
        val first = fresh()
        play(first,0,60000)
        val saved = requireNotNull(first.checkpoint(media))
        val resumed = fresh()
        val admission = com.nuvio.tv.ui.screens.player.ReplayContinuationAdmission()
        assertFalse(admission.acceptsSample(false, 0L))
        assertFalse(admission.acceptsSample(true, 0L))
        assertFalse(admission.acceptsSample(false, 120000L))
        assertTrue(admission.acceptsSample(true, 120000L))
        admission.checked = true
        assertTrue(resumed.resumeFrom(saved,media,60000,120000))
        play(resumed,60000,120000)
        assertEquals(saved.eventId,requireNotNull(resumed.finish(120000,120000,1)).eventId)
    }

    @Test fun admittedInvalidDurationStillReachesFailClosedEvidenceGuard() {
        val admission = com.nuvio.tv.ui.screens.player.ReplayContinuationAdmission()
        admission.checked = true
        val observed = fresh()
        play(observed,0,60000)
        assertTrue(admission.acceptsSample(false, 0L))
        observed.sample(60000,0L,60101,false,1f)
        play(observed,60500,120000)
        assertNull(observed.finish(120000,120000,1))
    }

    @Test fun exactFileResumeUsesObservedCoverageAndKeepsEventId() {
        val first = fresh()
        play(first,0,60000)
        val saved = requireNotNull(first.checkpoint(media))
        val resumed = fresh()
        assertTrue(resumed.resumeFrom(saved,media,60000,120000))
        play(resumed,60000,120000)
        assertEquals(saved.eventId,requireNotNull(resumed.finish(120000,120000,1)).eventId)
        assertNull(resumed.checkpoint(media))
    }

    @Test fun differentFileOwnerTitleDurationOrFarResumeCannotInheritCoverage() {
        val first = fresh()
        play(first,0,60000)
        val saved = requireNotNull(first.checkpoint(media))
        assertFalse(fresh().resumeFrom(saved,"other-file",60000,120000))
        assertFalse(fresh(owner.copy(stableProfileId="other")).resumeFrom(saved,media,60000,120000))
        assertFalse(fresh(id="other").resumeFrom(saved,media,60000,120000))
        assertFalse(fresh().resumeFrom(saved,media,60000,119000))
        assertFalse(fresh().resumeFrom(saved,media,0,120000))
        assertFalse(fresh().resumeFrom(saved,media,90000,120000))
        first.invalidate()
        assertNull(first.checkpoint(media))
    }

    @Test fun unobservedGapAndOverlapCannotCreateFalseCompletion() {
        val first = fresh()
        play(first,0,30000)
        first.discontinuity()
        for (p in 60000L..90000L step 500L) first.sample(p,120000,p+100,true,1f)
        val saved = requireNotNull(first.checkpoint(media))
        val resumed = fresh()
        assertTrue(resumed.resumeFrom(saved,media,90000,120000))
        play(resumed,90000,120000)
        assertNull(resumed.finish(120000,120000,1))
    }
}
