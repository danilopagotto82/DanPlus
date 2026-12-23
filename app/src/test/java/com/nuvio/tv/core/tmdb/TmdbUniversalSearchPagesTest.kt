package com.nuvio.tv.core.tmdb

import android.content.Context
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.remote.api.*
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.TmdbSettings
import io.mockk.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class TmdbUniversalSearchPagesTest {
    @Before fun setUpImageSizes() {
        mockkObject(TmdbImageSizes)
        every { TmdbImageSizes.backdrop } returns "w1280"
    }
    @After fun tearDownImageSizes() = unmockkObject(TmdbImageSizes)
    @Test fun moviePageRetainsTypedIdentityAndMissingPoster() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchMovies(any(), "Dune", "pt-BR", false, 2) } returns Response.success(TmdbDiscoverResponse(
            page = 2, totalPages = 3, results = listOf(TmdbDiscoverResult(7, title = "Duna"), TmdbDiscoverResult(7, title = "Duplicate"), TmdbDiscoverResult(0, title = "Invalid"))))
        val result = TmdbMetadataService(api, StandardTestDispatcher(testScheduler)).searchTitlePage(" Dune ", TmdbEntityMediaType.MOVIE, 2)
        assertEquals(listOf("tmdb:7"), result.items.map { it.id })
        assertEquals(ContentType.MOVIE, result.items.single().type)
        assertNull(result.items.single().poster)
        assertTrue(result.hasMore)
    }
    @Test fun seriesPageKeepsSeparateMediaType() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchTv(any(), "Dune", "pt-BR", false, 1) } returns Response.success(TmdbDiscoverResponse(
            page = 1, totalPages = 1, results = listOf(TmdbDiscoverResult(7, name = "Duna"))))
        val result = TmdbMetadataService(api, StandardTestDispatcher(testScheduler)).searchTitlePage("Dune", TmdbEntityMediaType.TV)
        assertEquals("tmdb:7", result.items.single().id)
        assertEquals(ContentType.SERIES, result.items.single().type)
        assertFalse(result.hasMore)
        coVerify(exactly = 0) { api.searchMovies(any(), any(), any(), any(), any()) }
    }
    @Test fun invalidAndShortTitleQueriesAvoidNetwork() = runTest {
        val api = mockk<TmdbApi>()
        val svc = TmdbMetadataService(api, StandardTestDispatcher(testScheduler))
        assertTrue(svc.searchTitlePage(" a ", TmdbEntityMediaType.MOVIE).items.isEmpty())
        assertTrue(runCatching { svc.searchTitlePage("Dune", TmdbEntityMediaType.MOVIE, 0) }.exceptionOrNull() is IllegalArgumentException)
        coVerify(exactly = 0) { api.searchMovies(any(), any(), any(), any(), any()) }
    }
    private fun resolver(api: TmdbApi): TmdbCollectionSourceResolver {
        val settings = mockk<TmdbSettingsDataStore> { every { this@mockk.settings } returns MutableStateFlow(TmdbSettings(language = "pt-BR")) }
        return TmdbCollectionSourceResolver(mockk<Context>(relaxed = true), api, settings)
    }
    @Test fun collectionPageUsesExistingResolverAndDeduplicates() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchCollections(any(), "Duna", "pt-BR", 2, false) } returns Response.success(TmdbCollectionSearchResponse(
            page = 2, totalPages = 4, results = listOf(TmdbCollectionSearchResult(7, " Duna "), TmdbCollectionSearchResult(7, "Duplicate"), TmdbCollectionSearchResult(0, "Invalid"))))
        val result = resolver(api).searchCollectionsPage(" Duna ", 2)
        assertEquals(2, result.page)
        assertEquals(4, result.totalPages)
        assertEquals(listOf("Duna"), result.results.orEmpty().map { it.name })
    }
    @Test fun collectionHttpErrorIsNotEmptySuccess() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchCollections(any(), "Duna", "pt-BR", 1, false) } returns Response.error(503, "".toResponseBody())
        assertTrue(runCatching { resolver(api).searchCollectionsPage("Duna") }.exceptionOrNull() is HttpException)
    }
    @Test fun collectionPageMismatchIsRejected() = runTest {
        val api = mockk<TmdbApi>()
        coEvery { api.searchCollections(any(), "Duna", "pt-BR", 2, false) } returns Response.success(TmdbCollectionSearchResponse(page = 1))
        assertTrue(runCatching { resolver(api).searchCollectionsPage("Duna", 2) }.exceptionOrNull() is IllegalStateException)
    }
}
