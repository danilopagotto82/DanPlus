package com.nuvio.tv.data.repository

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class StrictDetailWatchedDateTest {
    private val now = Instant.parse("2026-12-15T00:00:00Z").toEpochMilli()

    @Test fun realTimestampAndEquivalentOffsetArePreserved() {
        val expected = Instant.parse("2024-03-13T03:00:00Z").toEpochMilli()
        assertEquals(expected, strictDetailWatchedMillis("2024-03-13T03:00:00Z", now))
        assertEquals(expected, strictDetailWatchedMillis("2024-03-13T00:00:00-03:00", now))
    }

    @Test fun localRecordAndTrackerUseLatestRealMatchingMovieDate() {
        fun record(id: String, type: String, time: Long, season: Int? = null) =
            com.nuvio.tv.domain.model.WatchedItem(id, type, "fixture", season = season, watchedAt = time)
        val ids = setOf("tt42", "tmdb:42")
        val valid = record("tt42", "movie", now - 5)
        val newer = record("tmdb:42", "movie", now - 2)
        val irrelevant = listOf(record("tt9", "movie", now), record("tt42", "series", now),
            record("tt42", "movie", now, 1), record("tt42", "movie", now + 1), record("tt42", "movie", 0L))
        assertEquals(now - 2, detailRecordedMovieDate(ids, irrelevant + valid + newer, now - 4, now))
        assertEquals(now - 5, detailRecordedMovieDate(ids, listOf(valid), null, now))
        assertNull(detailRecordedMovieDate(ids, irrelevant, now + 1, now))
    }

    @Test fun missingInvalidFutureAndNonPositiveDatesNeverBecomeToday() {
        for (bad in listOf(null, "", "not a date", "2024-03-13", "2027-01-01T00:00:00Z", "1970-01-01T00:00:00Z")) {
            assertNull(bad, strictDetailWatchedMillis(bad, now))
        }
    }
}
