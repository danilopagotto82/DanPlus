package com.nuvio.tv.core.stream

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.repository.StreamRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamPrefetchCapTest {
    private fun cap(streamsAtMs: Long?, doneAtMs: Long, check: (Boolean, Long) -> Unit) = runTest {
        var has = false
        val t0 = currentTime
        val cut = StreamPrefetchCache.collectCapped(3_000, 20_000, { has }) {
            if (streamsAtMs != null) {
                delay(streamsAtMs)
                has = true
                delay(doneAtMs - streamsAtMs)
            } else {
                delay(doneAtMs)
            }
        }
        check(cut, currentTime - t0)
    }

    @Test fun aSearchThatEndsBeforeTheCapIsNotCut() = cap(1_000, 2_000) { cut, ms ->
        assertFalse(cut)
        assertEquals(2_000, ms)
    }

    @Test fun streamsBeforeTheCapStopAtTheCap() = cap(1_000, 60_000) { cut, ms ->
        assertTrue(cut)
        assertEquals(3_000, ms)
    }

    @Test fun aSlowSourceIsGivenTimeForItsFirstStreams() = cap(8_000, 60_000) { cut, ms ->
        assertTrue(cut)
        assertTrue("stopped at $ms", ms in 8_000..8_200)
    }

    @Test fun nothingAtAllStopsAtTheLongerWait() = cap(null, 60_000) { cut, ms ->
        assertTrue(cut)
        assertEquals(20_000, ms)
    }

    @Test fun focusCannotInterruptHeroAndDedupFollowsTheActualRequest() = runBlocking {
        val cache = StreamPrefetchCache
        var revision = 101L
        cache.bindProfile { 4 to revision }
        cache.updatePolicy(4, true, revision)
        val repository = mockk<StreamRepository>()
        coEvery { repository.prefetchConfigurationToken(any(),any(),any(),any()) } returns "test-config"
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val source = Stream("1080p", null, null, "https://example.invalid/media", null, null, null, null, null, "Test", null)
        val groups = listOf(AddonStreams("Test", null, listOf(source)))
        every { repository.getStreamsForPrefetch("series", "tt1:2:3", 2, 3, "test-config") } returns flow {
            started.complete(Unit)
            release.await()
            emit(NetworkResult.Success(groups))
        }
        coEvery { repository.canReusePrefetch("series", "tt1:2:3", 2, 3, groups) } returns true
        try {
            val hero = checkNotNull(cache.prefetch(repository, "series", "tt1:2:3", 2, 3, "details_hero"))
            withTimeout(5_000) { started.await() }
            val dedup = cache.prefetch(repository, "series", "tt1:2:3", 2, 3, "details_hero")
            assertSame(hero, dedup)
            assertNull(cache.prefetch(repository, "series", "tt1:2:4", 2, 4, "episode_focus", background = true))
            assertTrue(hero.isActive)
            release.complete(Unit)
            assertSame(groups, withTimeout(5_000) { hero.await() })
            val cached = checkNotNull(cache.prefetch(repository, "series", "tt1:2:3", 2, 3, "details_hero"))
            assertSame(groups, cached.await())
            verify(exactly = 1) { repository.getStreamsForPrefetch(any(), any(), any(), any(), any()) }
            verify(exactly = 0) {
                repository.getStreamsFromAllAddons(any(), any(), any(), any(), any(), any(), any(), any())
            }

            // A -> B -> A cannot reuse the first A's list even if its ID is current again.
            revision++
            cache.updatePolicy(5, false, revision)
            revision++
            cache.updatePolicy(4, true, revision)
            val reentered = checkNotNull(cache.prefetch(repository, "series", "tt1:2:3", 2, 3, "details_hero"))
            assertNotSame(hero, reentered)
            withTimeout(5_000) { reentered.await() }
            verify(exactly = 2) { repository.getStreamsForPrefetch(any(), any(), any(), any(), any()) }
        } finally {
            cache.updatePolicy(4, false, revision)
            cache.bindProfile { null to 0L }
        }
    }


    @Test fun partialMetadataStaysReusableForPreviewButPlayDoesItsNormalSearch() = runBlocking {
        val cache = StreamPrefetchCache
        cache.bindProfile { 5 to 501L }
        cache.updatePolicy(5, true, 501)
        val repository = mockk<StreamRepository>()
        coEvery { repository.prefetchConfigurationToken(any(),any(),any(),any()) } returns "test-config"
        val source = Stream("720p", null, null, "https://example.invalid/media", null, null, null, null, null, "Test", null)
        val metadata = listOf(AddonStreams("Test", null, listOf(source)))
        val live = listOf(AddonStreams("Test", null, listOf(source.copy(name = "1080p"))))
        every { repository.getStreamsForPrefetch("movie", "tt2", null, null, "test-config") } returns flowOf(NetworkResult.Success(metadata))
        coEvery { repository.canReusePrefetch("movie", "tt2", null, null, metadata) } returns false
        every { repository.getStreamsFromAllAddons("movie", "tt2", null, null, false, null, false, false) } returns
            flowOf(NetworkResult.Loading, NetworkResult.Success(live))
        try {
            val warmed = checkNotNull(cache.prefetch(repository, "movie", "tt2", null, null, "details_hero"))
            assertSame(metadata, withTimeout(5_000) { warmed.await() })
            assertNull(cache.completedForPlayer(repository,"movie", "tt2", null, null))
            assertEquals(
                listOf(NetworkResult.Loading, NetworkResult.Success(live)),
                cache.streamsFor(repository, "movie", "tt2", null, null).toList()
            )
            assertSame(metadata, checkNotNull(cache.prefetch(repository, "movie", "tt2", null, null, "details_hero")).await())
        } finally {
            cache.updatePolicy(5, false, 501)
            cache.bindProfile { null to 0L }
        }
    }

    @Test fun cutOrFailedMetadataNeverBecomesPlaybackComplete() = runBlocking {
        val cache = StreamPrefetchCache
        cache.bindProfile { 6 to 601L }
        cache.updatePolicy(6, true, 601)
        val repository = mockk<StreamRepository>()
        coEvery { repository.prefetchConfigurationToken(any(),any(),any(),any()) } returns "test-config"
        val source = Stream("720p", null, null, "https://example.invalid/media", null, null, null, null, null, "Test", null)
        val metadata = listOf(AddonStreams("Test", null, listOf(source)))
        val live = listOf(AddonStreams("Test", null, listOf(source.copy(name = "1080p"))))
        try {
            for (id in listOf("ttcut", "ttfailed")) {
                every { repository.getStreamsForPrefetch("movie", id, null, null, "test-config") } returns flow {
                    emit(NetworkResult.Success(metadata))
                    if (id == "ttcut") delay(60_000) else emit(NetworkResult.Error("synthetic"))
                }
                coEvery { repository.canReusePrefetch("movie", id, null, null, metadata) } returns true
                every { repository.getStreamsFromAllAddons("movie", id, null, null, false, null, false, false) } returns
                    flowOf(NetworkResult.Loading, NetworkResult.Success(live))
                val warmed = checkNotNull(cache.prefetch(repository, "movie", id, null, null, "details_hero",
                    capMs = if (id == "ttcut") 100L else null))
                assertSame(metadata, withTimeout(5_000) { warmed.await() })
                assertNull(cache.completedForPlayer(repository,"movie", id, null, null))
                assertEquals(listOf(NetworkResult.Loading, NetworkResult.Success(live)),
                    cache.streamsFor(repository, "movie", id, null, null).toList())
            }
        } finally {
            cache.updatePolicy(6, false, 601)
            cache.bindProfile { null to 0L }
        }
    }
    @Test fun changedSourceConfigurationForcesLiveSearch() = runBlocking {
        val cache = StreamPrefetchCache
        cache.bindProfile { 8 to 801L }
        cache.updatePolicy(8,true,801)
        val repo = mockk<StreamRepository>()
        var token = "first"
        val stream = Stream("720p", null, null, "https://example.invalid/media", null, null, null, null, null, "Test", null)
        val metadata = listOf(AddonStreams("Test",null,listOf(stream)))
        val live = listOf(AddonStreams("Test",null,listOf(stream.copy(name="1080p"))))
        coEvery { repo.prefetchConfigurationToken(any(),any(),any(),any()) } answers { token }
        every { repo.getStreamsForPrefetch("movie","ttconfig",null,null,"first") } returns flowOf(NetworkResult.Success(metadata))
        coEvery { repo.canReusePrefetch("movie","ttconfig",null,null,metadata) } returns true
        every { repo.getStreamsFromAllAddons("movie","ttconfig",null,null,false,null,false,false) } returns flowOf(NetworkResult.Success(live))
        try {
            withTimeout(5_000) { checkNotNull(cache.prefetch(repo,"movie","ttconfig",null,null,"details_hero")).await() }
            assertSame(metadata,cache.completedForPlayer(repo,"movie","ttconfig",null,null))
            token = "changed"
            assertNull(cache.completedForPlayer(repo,"movie","ttconfig",null,null))
            assertEquals(NetworkResult.Success(live),cache.streamsFor(repo,"movie","ttconfig",null,null).toList().last())
        } finally {
            cache.updatePolicy(8,false,801)
            cache.bindProfile { null to 0L }
        }
    }
}
