package com.nuvio.tv.ui.screens.search

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.ratinglimit.RatingLimit
import com.nuvio.tv.core.ratinglimit.RatingLimitGate
import com.nuvio.tv.core.tmdb.*
import com.nuvio.tv.data.remote.api.*
import com.nuvio.tv.domain.model.*
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class NativeSearchAccessTest {
    @Test fun cachedArtworkUsesOnlyTypedTmdbPaths() {
        assertNull(NativeSearchHit.Person(1, "Actor", false).previewImage())
        assertNull(NativeSearchHit.Collection(2, "Saga", "//foreign").previewImage())
        assertEquals("https://image.tmdb.org/t/p/w185/face.jpg",
            NativeSearchHit.Person(1, "Director", true, "/face.jpg").previewImage())
        assertEquals(listOf("https://image.tmdb.org/t/p/w342/cover.jpg", "https://image.tmdb.org/t/p/w780/back.jpg"),
            NativeSearchHit.Collection(2, "Saga", "/cover.jpg", "/back.jpg").previewImages())
        assertEquals("https://image.tmdb.org/t/p/w780/back.jpg",
            NativeSearchHit.Collection(2, "Saga", null, "/back.jpg").previewImage())
        assertNull(NativeSearchHit.Person(1, "Actor", false, "/../bad.jpg").previewImage())
        assertNull(NativeSearchHit.Person(1, "Actor", false, "https://foreign.test/a.jpg").previewImage())
    }

    private val id = MutableStateFlow(1)
    private val ready = MutableStateFlow(true)
    private val revision = MutableStateFlow(0L)
    private val generation = MutableStateFlow(0L)
    private val identities = MutableStateFlow(listOf(
        UserProfile(1, "Profile", "#FFFFFF", serverProfileId = "fixture-a"),
        UserProfile(2, "Other", "#FFFFFF", serverProfileId = "fixture-b")
    ))
    private val profiles = mockk<ProfileManager> {
        every { activeProfileId } returns id
        every { activeProfileReady } returns ready
        every { profileSelectionRevision } returns revision
        every { profileHistoryGenerationChanges } returns generation
        every { profiles } returns identities
        every { activeProfile } answers { identities.value.find { it.id == id.value } }
    }
    private val ratings = mockk<RatingLimitGate>()
    private val metadata = mockk<TmdbMetadataService>()
    private val collections = mockk<TmdbCollectionSourceResolver>()
    private val access = NativeSearchAccess(profiles, ratings, metadata, collections)

    private fun title(id: Int, type: ContentType) = MetaPreview(
        id = "tmdb:$id", type = type, name = "Title $id", poster = null,
        posterShape = PosterShape.POSTER, background = null, logo = null,
        description = null, releaseInfo = null, imdbRating = null, genres = emptyList()
    )

    @Test fun allFourScopesUseExistingOwnersAndTypedKeys() = runTest {
        every { ratings.limitFor(1) } returns null
        coEvery { metadata.searchTitlePage("Dune", TmdbEntityMediaType.MOVIE, 1) } returns TmdbEntityRailPageResult(listOf(title(7, ContentType.MOVIE)), true)
        coEvery { metadata.searchTitlePage("Dune", TmdbEntityMediaType.TV, 1) } returns TmdbEntityRailPageResult(listOf(title(7, ContentType.SERIES)), false)
        coEvery { metadata.searchPeoplePage("Dune", 1) } returns TmdbPersonSearchResponse(1, listOf(TmdbPersonSearchResult(7, "Director", knownForDepartment = "Directing", adult = false)), 2)
        coEvery { collections.searchCollectionsPage("Dune", 1) } returns TmdbCollectionSearchResponse(1, listOf(TmdbCollectionSearchResult(7, "Franchise", backdropPath = "/back.jpg")), 1)
        val profile = requireNotNull(access.snapshot())
        val pages = NativeSearchScope.entries.map { access.page("Dune", it, 1, profile) }
        assertEquals(4, pages.map { it.items.single().key }.toSet().size)
        assertTrue((pages[2].items.single() as NativeSearchHit.Person).preferCrew)
        assertEquals("https://image.tmdb.org/t/p/w780/back.jpg", pages[3].items.single().previewImage())
        assertEquals(listOf(true, false, true, false), pages.map { it.hasMore })
    }

    @Test fun restrictedScopeIsBlockedBeforeCallingProvider() = runTest {
        every { ratings.limitFor(1) } returns RatingLimit.PG
        val profile = requireNotNull(access.snapshot())
        assertTrue(runCatching { access.page("Dune", NativeSearchScope.PEOPLE, 1, profile) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { access.page("Dune", NativeSearchScope.COLLECTIONS, 1, profile) }.exceptionOrNull() is IllegalStateException)
        coVerify(exactly = 0) { metadata.searchPeoplePage(any(), any(), any()) }
        coVerify(exactly = 0) { collections.searchCollectionsPage(any(), any()) }
    }

    @Test fun restrictedTitlesAreFilteredByExistingRatingGate() = runTest {
        every { ratings.limitFor(1) } returns RatingLimit.PG
        val allowed = title(1, ContentType.MOVIE)
        coEvery { metadata.searchTitlePage("Dune", TmdbEntityMediaType.MOVIE, 1) } returns TmdbEntityRailPageResult(listOf(allowed, title(2, ContentType.MOVIE)), false)
        coEvery { ratings.keepFitting<MetaPreview>(RatingLimit.PG, any(), any()) } returns listOf(allowed)
        val page = access.page("Dune", NativeSearchScope.MOVIES, 1, requireNotNull(access.snapshot()))
        assertEquals(listOf(NativeSearchHit.Title(allowed)), page.items)
    }

    @Test fun changedProfileCannotPublishLatePage() = runTest {
        every { ratings.limitFor(1) } returns null
        every { ratings.limitFor(2) } returns RatingLimit.PG
        coEvery { metadata.searchPeoplePage("Dune", 1) } coAnswers {
            id.value = 2
            revision.value++
            TmdbPersonSearchResponse(1, listOf(TmdbPersonSearchResult(7, "Person", adult = false)), 1)
        }
        val profile = requireNotNull(access.snapshot())
        assertTrue(runCatching { access.page("Dune", NativeSearchScope.PEOPLE, 1, profile) }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun notReadyFailsClosed() {
        ready.value = false
        assertNull(access.snapshot())
        verify(exactly = 0) { ratings.limitFor(any()) }
        assertTrue(access.enabled)
    }
    @Test fun reusedSlotAndHistoryGenerationCannotPublishLatePage() = runTest {
        every { ratings.limitFor(1) } returns null
        val before = requireNotNull(access.snapshot())
        coEvery { metadata.searchPeoplePage("Dune", 1) } coAnswers {
            identities.value = identities.value.map { if (it.id == 1) it.copy(serverProfileId = "replacement") else it }
            TmdbPersonSearchResponse(1, listOf(TmdbPersonSearchResult(7, "Person", adult = false)), 1)
        }
        assertTrue(runCatching { access.page("Dune", NativeSearchScope.PEOPLE, 1, before) }.isFailure)
        val next = requireNotNull(access.snapshot())
        assertNotEquals(before, next)
        generation.value++
        assertNotEquals(next, access.snapshot())
        assertTrue(runCatching { access.page("Dune", NativeSearchScope.PEOPLE, 1, next) }.isFailure)
        assertTrue(access.enabled)
    }

    @Test fun ambiguousIdentityCannotAuthorizeSearch() {
        every { ratings.limitFor(1) } returns null
        identities.value = identities.value + UserProfile(3, "Duplicate", "#FFFFFF", serverProfileId = "fixture-a")
        assertNull(access.snapshot())
        verify(exactly = 0) { ratings.limitFor(any()) }
    }
}
