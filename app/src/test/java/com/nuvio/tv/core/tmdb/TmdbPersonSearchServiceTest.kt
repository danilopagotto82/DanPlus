package com.nuvio.tv.core.tmdb

import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbPersonSearchResponse
import com.nuvio.tv.data.remote.api.TmdbPersonSearchResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class TmdbPersonSearchServiceTest {
    @Test fun paginatedSearchUsesExistingClientAndFiltersUnsafeOrInvalidEntries() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchPeople(any(), "Nolan", "pt-BR", false, 2) } returns Response.success(
            TmdbPersonSearchResponse(2, listOf(
                TmdbPersonSearchResult(10, " Nolan ", adult = false),
                TmdbPersonSearchResult(10, "Duplicate", adult = false),
                TmdbPersonSearchResult(11, originalName = "Other", adult = false),
                TmdbPersonSearchResult(12, "Adult", adult = true),
                TmdbPersonSearchResult(13, "Unknown"),
                TmdbPersonSearchResult(0, "Invalid", adult = false),
                TmdbPersonSearchResult(14, " ", adult = false)
            ), 5)
        )
        val page = TmdbMetadataService(api, StandardTestDispatcher(testScheduler)).searchPeoplePage(" Nolan ", 2, "pt_br")
        assertEquals(2, page.page)
        assertEquals(5, page.totalPages)
        assertEquals(listOf(10, 11), page.results.orEmpty().map { it.id })
        assertEquals(listOf("Nolan", "Other"), page.results.orEmpty().map { it.name })
        coVerify(exactly = 1) { api.searchPeople(any(), "Nolan", "pt-BR", false, 2) }
    }
    @Test fun shortQueryDoesNotUseNetwork() = runTest {
        val api = mockk<TmdbApi>()
        val service = TmdbMetadataService(api, StandardTestDispatcher(testScheduler))
        assertTrue(service.searchPeoplePage(" a ").results.orEmpty().isEmpty())
        coVerify(exactly = 0) { api.searchPeople(any(), any(), any(), any(), any()) }
    }
    @Test fun invalidPageDoesNotUseNetwork() = runTest {
        val api = mockk<TmdbApi>()
        val service = TmdbMetadataService(api, StandardTestDispatcher(testScheduler))
        val error = runCatching { service.searchPeoplePage("Nolan", 0) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        coVerify(exactly = 0) { api.searchPeople(any(), any(), any(), any(), any()) }
    }
    @Test fun httpFailureIsNotAnEmptySuccess() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchPeople(any(), "Nolan", "pt-BR", false, 1) } returns Response.error(503, "".toResponseBody())
        val error = runCatching { TmdbMetadataService(api, StandardTestDispatcher(testScheduler)).searchPeoplePage("Nolan") }.exceptionOrNull()
        assertTrue(error is HttpException)
        assertEquals(503, (error as HttpException).code())
    }
    @Test fun cancellationPropagates() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchPeople(any(), "Nolan", "pt-BR", false, 1) } throws CancellationException("cancelled")
        val error = runCatching { TmdbMetadataService(api, StandardTestDispatcher(testScheduler)).searchPeoplePage("Nolan") }.exceptionOrNull()
        assertTrue(error is CancellationException)
    }
    @Test fun mismatchedPageIsRejected() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchPeople(any(), "Nolan", "pt-BR", false, 2) } returns Response.success(TmdbPersonSearchResponse(page = 1))
        val error = runCatching { TmdbMetadataService(api, StandardTestDispatcher(testScheduler)).searchPeoplePage("Nolan", 2) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }
}
