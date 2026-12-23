package com.nuvio.tv.ui.screens.search

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import kotlinx.coroutines.flow.first
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.SearchHistoryDataStore
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.CatalogExtra
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.stableKey
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.CatalogRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsController
import io.mockk.coEvery
import io.mockk.every
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class NativeSearchIntegrationTest {

    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val profile = NativeSearchProfile(1, 0L, null)
    private fun access() = mockk<NativeSearchAccess> {
        every { enabled } returns true
        every { snapshot() } returns profile
        every { changes } returns flowOf(Unit)
        every { allowed(any(), any()) } returns true
    }
    private fun hit(id: Int) = NativeSearchHit.Person(id, "Person $id", false)

    @Test fun nativeFocusCannotCrossQueryProfileOrCollection() {
        val state = NativeSearchState(query = "Dune", profile = profile, scope = NativeSearchScope.COLLECTIONS,
            openedCollection = NativeSearchHit.Collection(7, "Dune"))
        val target = NativeSearchFocus(state.query, profile, state.scope, 7, "movie|tmdb:4")
        assertTrue(target.matches(state))
        assertFalse(target.matches(state.copy(query = "Alien")))
        assertFalse(target.matches(state.copy(profile = profile.copy(generation = 2))))
        assertFalse(target.matches(state.copy(openedCollection = null)))
    }

    @Test fun tmdbStartsEachSessionAndSavedBothOrderRestoresWithoutFetching() = runTest {
        val addon = searchableAddon()
        val access = access()
        val history = mockk<SearchHistoryDataStore>(relaxed = true)
        coEvery { history.sourcePreference(profile.id) } returns ("BOTH" to true)
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)),
            ImmediateCatalogRepository(addon), history, access)
        advanceUntilIdle()
        assertEquals(SearchSource.TMDB, vm.uiState.value.searchSource)
        assertTrue(vm.uiState.value.tmdbFirst)
        coVerify(exactly = 0) { access.page(any(), any(), any(), any()) }
        vm.onEvent(SearchEvent.SelectSource(SearchSource.ADDONS))
        advanceUntilIdle()
        coVerify { history.saveSourcePreference(profile.id, profile.revision, "ADDONS", true, any()) }
    }

    @Test fun confirmedNativeOnlyQuerySavesHistoryAfterResultsWithoutAddons() = runTest {
        val addon = searchableAddon()
        val access = access()
        val history = mockk<SearchHistoryDataStore>(relaxed = true)
        val release = CompletableDeferred<Unit>()
        coEvery { access.page("Dune", NativeSearchScope.MOVIES, 1, profile) } coAnswers {
            release.await()
            NativeSearchPage(listOf(hit(7)), false)
        }
        val catalog = ImmediateCatalogRepository(addon)
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), catalog, history, access)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.TMDB))
        vm.onEvent(SearchEvent.QueryChanged("Dune"))
        vm.onEvent(SearchEvent.SubmitSearch)
        runCurrent()
        coVerify(exactly = 0) { history.saveRecentSearch(any(), any()) }
        release.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 1) { history.saveRecentSearch("Dune", 8) }
        assertTrue(catalog.queries.isEmpty())
    }

    @Test fun sourcePolicyLoadsBeforeProvidersAndDisabledTmdbIsNeverCalled() = runTest {
        val addon = searchableAddon()
        val access = access()
        val release = CompletableDeferred<Unit>()
        val catalog = ImmediateCatalogRepository(addon)
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), catalog,
            nativeAccess = access, sourcePolicy = {
                release.await()
                SearchSourceAvailability(tmdb = false)
            })
        vm.onEvent(SearchEvent.QueryChanged("Dune"))
        vm.onEvent(SearchEvent.SubmitSearch)
        runCurrent()
        coVerify(exactly = 0) { access.page(any(), any(), any(), any()) }
        assertTrue(catalog.queries.isEmpty())
        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(SearchSource.ADDONS, vm.uiState.value.searchSource)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.BOTH))
        advanceUntilIdle()
        assertEquals(SearchSource.ADDONS, vm.uiState.value.searchSource)
        coVerify(exactly = 0) { access.page(any(), any(), any(), any()) }
    }

    @Test fun sourcePolicyWithAddonsDisabledKeepsNativeOnly() = runTest {
        val addon = searchableAddon()
        val access = access()
        coEvery { access.page("Dune", NativeSearchScope.MOVIES, 1, profile) } returns NativeSearchPage(listOf(hit(7)), false)
        val catalog = ImmediateCatalogRepository(addon)
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), catalog,
            nativeAccess = access, sourcePolicy = { SearchSourceAvailability(addons = false) })
        advanceUntilIdle()
        vm.onEvent(SearchEvent.SelectSource(SearchSource.BOTH))
        vm.onEvent(SearchEvent.QueryChanged("Dune"))
        vm.onEvent(SearchEvent.SubmitSearch)
        advanceUntilIdle()
        assertEquals(SearchSource.TMDB, vm.uiState.value.searchSource)
        assertTrue(catalog.queries.isEmpty())
        assertEquals(listOf(hit(7)), vm.uiState.value.nativeSearch.items)
    }

    @Test fun nativeOnlyLiveResultsSaveOnSubmitButNotWhileTyping() = runTest {
        val addon = searchableAddon()
        val access = access()
        val history = mockk<SearchHistoryDataStore>(relaxed = true)
        coEvery { access.page("Dune", NativeSearchScope.MOVIES, 1, profile) } returns NativeSearchPage(listOf(hit(7)), false)
        val catalog = ImmediateCatalogRepository(addon)
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), catalog, history, access)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.TMDB))
        vm.onEvent(SearchEvent.QueryChanged("Dune"))
        advanceUntilIdle()
        assertEquals(listOf(hit(7)), vm.uiState.value.nativeSearch.items)
        coVerify(exactly = 0) { history.saveRecentSearch(any(), any()) }
        vm.onEvent(SearchEvent.SubmitSearch)
        advanceUntilIdle()
        coVerify(exactly = 1) { history.saveRecentSearch("Dune", 8) }
        coVerify(exactly = 1) { access.page("Dune", NativeSearchScope.MOVIES, 1, profile) }
        assertTrue(catalog.queries.isEmpty())
    }

    @Test fun addonDestinationsRequireTheCurrentTypedRowAndLiveOwner() = runTest {
        val addon = searchableAddon()
        val access = access()
        var live = profile
        every { access.snapshot() } answers { live }
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), ImmediateCatalogRepository(addon), nativeAccess = access)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.ADDONS))
        vm.onEvent(SearchEvent.QueryChanged("Dune"))
        vm.onEvent(SearchEvent.SubmitSearch)
        advanceUntilIdle()
        val row = vm.uiState.value.catalogRows.single()
        val item = row.items.single()
        assertTrue(vm.canOpenAddonRow(row.stableKey(), item.id, item.apiType))
        assertFalse(vm.canOpenAddonRow(row.stableKey(), item.id, "wrong"))
        live = profile.copy(revision = profile.revision + 1)
        assertFalse(vm.canOpenAddonRow(row.stableKey()))
        live = profile
        vm.onEvent(SearchEvent.QueryChanged("Solaris"))
        assertFalse(vm.canOpenAddonRow(row.stableKey(), item.id, item.apiType))
        vm.onEvent(SearchEvent.SelectSource(SearchSource.TMDB))
        assertFalse(vm.canOpenAddonRow(row.stableKey()))
    }

    @Test fun explicitAddonsAndSourceOrderDoNotRestartSearch() = runTest {
        val addon = searchableAddon()
        val access = access()
        var requests = 0
        coEvery { access.page("Dune", NativeSearchScope.MOVIES, 1, profile) } coAnswers {
            requests++
            NativeSearchPage(listOf(hit(8)), false)
        }
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), ImmediateCatalogRepository(addon), nativeAccess = access)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.ADDONS))
        vm.onEvent(SearchEvent.QueryChanged("Dune"))
        vm.onEvent(SearchEvent.SubmitSearch)
        advanceUntilIdle()
        assertEquals(0, requests)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.BOTH))
        advanceUntilIdle()
        vm.onEvent(SearchEvent.ReverseSourceOrder)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.tmdbFirst)
        assertEquals(1, requests)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.ADDONS))
        assertTrue(vm.uiState.value.nativeSearch.items.isEmpty())
    }

    @Test fun cancelAddonsDoesNotCancelNativeOrReviveHeldBackRequests() = runTest {
        val gate = CompletableDeferred<Unit>()
        val addon = searchableAddon()
        val catalog = ImmediateCatalogRepository(addon)
        val access = access()
        coEvery { access.page("Dune", NativeSearchScope.MOVIES, 1, profile) } returns NativeSearchPage(listOf(hit(7)), false)
        val repository = GatedAddonRepository(addon, gate, holdAllLookups = true)
        val vm = newViewModel(repository, catalog, nativeAccess = access)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.BOTH))
        vm.onEvent(SearchEvent.QueryChanged("Dune"))
        vm.onEvent(SearchEvent.SubmitSearch)
        runCurrent()
        assertTrue("The pending lookup must actually be reached", repository.lookupCount > 0)
        assertTrue("No catalog request before lookup release", catalog.queries.isEmpty())
        vm.onEvent(SearchEvent.SetSearchAddonsEnabled(false))
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.searchAddonsEnabled)
        assertEquals(listOf(hit(7)), vm.uiState.value.nativeSearch.items)
        assertTrue(vm.uiState.value.catalogRows.isEmpty())
        assertTrue(catalog.queries.isEmpty())
        vm.onEvent(SearchEvent.RememberSearchFromTextInput)
        advanceUntilIdle()
        assertTrue(catalog.queries.isEmpty())
    }

    @Test fun cancelledOldNativeQueryCannotOverwriteNewResults() = runTest {
        val release = CompletableDeferred<Unit>()
        val addon = searchableAddon()
        val access = access()
        coEvery { access.page("Old", NativeSearchScope.MOVIES, 1, profile) } coAnswers {
            withContext(NonCancellable) { release.await(); NativeSearchPage(listOf(hit(1)), false) }
        }
        coEvery { access.page("New", NativeSearchScope.MOVIES, 1, profile) } returns NativeSearchPage(listOf(hit(2)), false)
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), ImmediateCatalogRepository(addon), nativeAccess = access)
        vm.onEvent(SearchEvent.SetSearchAddonsEnabled(false))
        vm.onEvent(SearchEvent.QueryChanged("Old")); vm.onEvent(SearchEvent.SubmitSearch); runCurrent()
        vm.onEvent(SearchEvent.QueryChanged("New")); vm.onEvent(SearchEvent.SubmitSearch); runCurrent()
        release.complete(Unit); advanceUntilIdle()
        assertEquals("New", vm.uiState.value.nativeSearch.query)
        assertEquals(listOf(hit(2)), vm.uiState.value.nativeSearch.items)
        assertFalse(vm.canOpenNativeHit(hit(1)))
    }

    @Test fun profileChangeClearsResultsAndImmediatelyRejectsOldHit() = runTest {
        val addon = searchableAddon()
        var current = profile
        val changes = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }
        val access = access()
        every { access.snapshot() } answers { current }
        every { access.changes } returns changes
        coEvery { access.page("Dune", NativeSearchScope.MOVIES, 1, profile) } returns NativeSearchPage(listOf(hit(7)), false)
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), ImmediateCatalogRepository(addon), nativeAccess = access)
        vm.onEvent(SearchEvent.SetSearchAddonsEnabled(false))
        vm.onEvent(SearchEvent.QueryChanged("Dune")); vm.onEvent(SearchEvent.SubmitSearch); runCurrent()
        assertTrue(vm.canOpenNativeHit(hit(7)))
        current = NativeSearchProfile(2, 1L, com.nuvio.tv.core.ratinglimit.RatingLimit.PG)
        assertFalse(vm.canOpenNativeHit(hit(7)))
        changes.emit(Unit); runCurrent()
        assertTrue(vm.uiState.value.nativeSearch.items.isEmpty())
        assertEquals("", vm.uiState.value.query)
    }

    @Test fun nextPageDeduplicatesAndDoesNotRestartAddons() = runTest {
        val addon = searchableAddon()
        val catalog = ImmediateCatalogRepository(addon)
        val access = access()
        coEvery { access.page("Dune", NativeSearchScope.PEOPLE, 1, profile) } returns NativeSearchPage(listOf(hit(7)), true)
        coEvery { access.page("Dune", NativeSearchScope.PEOPLE, 2, profile) } returns NativeSearchPage(listOf(hit(7), hit(8)), false)
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), catalog, nativeAccess = access)
        vm.onEvent(SearchEvent.SetSearchAddonsEnabled(false))
        vm.onEvent(SearchEvent.SelectNativeScope(NativeSearchScope.PEOPLE))
        vm.onEvent(SearchEvent.QueryChanged("Dune")); vm.onEvent(SearchEvent.SubmitSearch); runCurrent()
        vm.onEvent(SearchEvent.LoadNextNativePage); advanceUntilIdle()
        assertEquals(listOf(hit(7), hit(8)), vm.uiState.value.nativeSearch.items)
        assertEquals(2, vm.uiState.value.nativeSearch.page)
        assertFalse(vm.uiState.value.nativeSearch.hasMore)
        assertTrue(catalog.queries.isEmpty())
    }

    @Test fun collectionUsesExistingResolverAndBackRestoresSearch() = runTest {
        val addon = searchableAddon()
        val access = access()
        val collection = NativeSearchHit.Collection(7, "Collection")
        val title = NativeSearchHit.Title(MetaPreview("tmdb:8", ContentType.MOVIE, name = "Film", poster = null, posterShape = PosterShape.POSTER, background = null, logo = null, description = null, releaseInfo = null, imdbRating = null, genres = emptyList()))
        coEvery { access.page("Dune", NativeSearchScope.COLLECTIONS, 1, profile) } returns NativeSearchPage(listOf(collection), false)
        coEvery { access.collection(collection, profile) } returns listOf(title)
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), ImmediateCatalogRepository(addon), nativeAccess = access)
        vm.onEvent(SearchEvent.SetSearchAddonsEnabled(false))
        vm.onEvent(SearchEvent.SelectNativeScope(NativeSearchScope.COLLECTIONS))
        vm.onEvent(SearchEvent.QueryChanged("Dune")); vm.onEvent(SearchEvent.SubmitSearch); runCurrent()
        vm.onEvent(SearchEvent.OpenNativeCollection(collection)); runCurrent()
        assertEquals(listOf(title), vm.uiState.value.nativeSearch.collectionItems)
        assertTrue(vm.canOpenNativeHit(title))
        vm.onEvent(SearchEvent.CloseNativeCollection)
        assertEquals(listOf(collection), vm.uiState.value.nativeSearch.items)
        assertNull(vm.uiState.value.nativeSearch.openedCollection)
    }

    @Test fun failedPageRetriesOnlyThatPageAndPreservesTheAddonRow() = runTest {
        val addon = searchableAddon()
        val catalog = ImmediateCatalogRepository(addon)
        val access = access()
        val pages = mutableListOf<Int>()
        coEvery { access.page("Dune", NativeSearchScope.MOVIES, any(), profile) } coAnswers {
            val page = thirdArg<Int>()
            pages.add(page)
            if (pages.size == 2) error("offline")
            NativeSearchPage(listOf(hit(page)), page == 1)
        }
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), catalog, nativeAccess = access)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.BOTH))
        vm.onEvent(SearchEvent.QueryChanged("Dune"))
        vm.onEvent(SearchEvent.SubmitSearch)
        advanceUntilIdle()
        vm.onEvent(SearchEvent.LoadNextNativePage)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.nativeSearch.failed)
        assertEquals(listOf(hit(1)), vm.uiState.value.nativeSearch.items)
        assertEquals("Dune", vm.uiState.value.catalogRows.single().items.single().id)
        vm.onEvent(SearchEvent.ReverseSourceOrder)
        vm.onEvent(SearchEvent.RetryNativeSearch)
        vm.onEvent(SearchEvent.RetryNativeSearch)
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 2), pages)
        assertEquals(listOf(hit(1), hit(2)), vm.uiState.value.nativeSearch.items)
        assertEquals(listOf("Dune"), catalog.queries)
        assertFalse(vm.uiState.value.tmdbFirst)
    }

    @Test fun addonFailureLeavesNativeResultUntilSameSlotRevisionChanges() = runTest {
        val addon = searchableAddon()
        val access = access()
        var owner = profile
        val events = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }
        every { access.snapshot() } answers { owner }
        every { access.changes } returns events
        coEvery { access.page("Dune", NativeSearchScope.MOVIES, 1, profile) } returns NativeSearchPage(listOf(hit(9)), false)
        val addons = GatedAddonRepository(addon, CompletableDeferred(Unit))
        val failing = ImmediateCatalogRepository(addon, fail = true)
        val vm = newViewModel(addons, failing, nativeAccess = access)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.BOTH))
        vm.onEvent(SearchEvent.QueryChanged("Dune"))
        vm.onEvent(SearchEvent.SubmitSearch)
        advanceUntilIdle()
        assertEquals(listOf("Dune"), failing.queries)
        assertTrue(vm.canOpenNativeHit(hit(9)))
        assertTrue(vm.uiState.value.catalogRows.isEmpty())
        owner = profile.copy(revision = 1L)
        assertFalse(vm.canOpenNativeHit(hit(9)))
        events.emit(Unit)
        advanceUntilIdle()
        assertEquals("", vm.uiState.value.query)
        assertTrue(vm.uiState.value.nativeSearch.items.isEmpty())
        assertNull(vm.uiState.value.error)
    }

    @Test fun restrictedProfileWithoutRatingServiceCannotSuggestUnverifiedAddonTitles() = runTest {
        val addon = searchableAddon()
        val catalog = ImmediateCatalogRepository(addon)
        val access = access()
        every { access.snapshot() } returns profile.copy(limit = com.nuvio.tv.core.ratinglimit.RatingLimit.PG)
        val vm = newViewModel(GatedAddonRepository(addon, CompletableDeferred(Unit)), catalog, nativeAccess = access)
        vm.onEvent(SearchEvent.SelectSource(SearchSource.ADDONS))
        vm.onEvent(SearchEvent.QueryChanged("Dune"))
        advanceUntilIdle()
        assertEquals(listOf("Dune"), catalog.queries)
        assertTrue(vm.uiState.value.suggestions.isEmpty())
        assertTrue(vm.uiState.value.catalogRows.isEmpty())
    }

    @Test fun historyAndSourceEditsRejectARevisionChangeInsideTheStore() = runTest {
        val revision = MutableStateFlow(0L)
        val profiles = mockk<ProfileManager> {
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileReady } returns MutableStateFlow(true)
            every { profileSelectionRevision } returns revision
        }
        val store = object : DataStore<Preferences> {
            override val data = MutableStateFlow<Preferences>(emptyPreferences())
            var stale = false
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                if (stale) revision.value++
                return transform(data.value).also { data.value = it }
            }
        }
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(1, "search_history") } returns store
        val history = SearchHistoryDataStore(factory, profiles)
        history.saveRecentSearch("Dun")
        history.saveRecentSearch("Dune")
        history.saveSourcePreference(1, 0L, "BOTH", true) { true }
        store.stale = true
        history.saveRecentSearch("Other")
        history.saveSourcePreference(1, revision.value, "TMDB", false) { true }
        assertEquals(listOf("Dune"), history.recentSearches.first())
        assertEquals("BOTH" to true, history.sourcePreference(1))
    }

    private fun newViewModel(
        addonRepository: AddonRepository,
        catalogRepository: CatalogRepository,
        history: SearchHistoryDataStore = mockk(relaxed = true),
        nativeAccess: NativeSearchAccess,
        sourcePolicy: suspend () -> SearchSourceAvailability = { SearchSourceAvailability() }
    ): SearchViewModel {
        every { history.sourcePolicyChanges } returns kotlinx.coroutines.flow.flowOf(0L)
        coEvery { history.sourceAvailability(any()) } coAnswers { sourcePolicy() }
        val layoutPreferences = mockk<LayoutPreferenceDataStore>()
        every { layoutPreferences.discoverLocation } returns flowOf(com.nuvio.tv.domain.model.DiscoverLocation.OFF)
        every { layoutPreferences.posterCardWidthDp } returns flowOf(126)
        every { layoutPreferences.posterLabelsEnabled } returns flowOf(true)
        every { layoutPreferences.catalogAddonNameEnabled } returns flowOf(true)
        every { layoutPreferences.posterCardHeightDp } returns flowOf(189)
        every { layoutPreferences.posterCardCornerRadiusDp } returns flowOf(12)
        every { layoutPreferences.catalogTypeSuffixEnabled } returns flowOf(true)
        every { layoutPreferences.hideUnreleasedContent } returns flowOf(false)
        every { layoutPreferences.customPosterUrlPattern } returns flowOf("")
        every { layoutPreferences.customPosterEnabledScreens } returns flowOf(emptySet())

        every { history.recentSearches } returns flowOf(emptyList())

        val watchProgress = mockk<WatchProgressRepository>()
        every { watchProgress.observeWatchedMovieIds() } returns flowOf(emptySet())

        val watchedSeries = searchWatchedSeriesFixture()

        return SearchViewModel(
            addonRepository = addonRepository,
            catalogRepository = catalogRepository,
            metaRepository = mockk(relaxed = true),
            discoverSelectionDataStore = mockk(relaxed = true),
            layoutPreferenceDataStore = layoutPreferences,
            searchHistoryDataStore = history,
            watchProgressRepository = watchProgress,
            watchedSeriesStateHolder = watchedSeries,
            posterOptions = mockk<PosterOptionsController>(relaxed = true),
            serverCatalog = mockk { every { searchAddons } returns flowOf(emptyList()) },
            catalogSpeed = SearchCatalogSpeed(),
            context = mockk<Context>(relaxed = true),
            nativeSearchAccess = nativeAccess
        )
    }

    private class GatedAddonRepository(
        private val addon: Addon,
        private val firstLookupGate: CompletableDeferred<Unit>,
        private val holdAllLookups: Boolean = false
    ) : AddonRepository {
        private val lookups = AtomicInteger()
        val lookupCount: Int get() = lookups.get()

        override fun getInstalledAddons(): Flow<List<Addon>> = flow {
            val lookup = lookups.getAndIncrement()
            if (holdAllLookups || lookup == 0) {
                firstLookupGate.await()
            }
            emit(listOf(addon))
        }

        override suspend fun fetchAddon(baseUrl: String): NetworkResult<Addon> = error("unused")
        override suspend fun addAddon(url: String) = error("unused")
        override suspend fun removeAddon(url: String) = error("unused")
        override suspend fun setAddonOrder(urls: List<String>) = error("unused")
        override suspend fun setAddonEnabled(url: String, enabled: Boolean) = error("unused")
    }

    private class ImmediateCatalogRepository(
        private val addon: Addon,
        private val fail: Boolean = false
    ) : CatalogRepository {
        val queries = mutableListOf<String>()

        override fun getCatalog(
            addonBaseUrl: String,
            addonId: String,
            addonName: String,
            catalogId: String,
            catalogName: String,
            type: String,
            skip: Int,
            skipStep: Int,
            extraArgs: Map<String, String>,
            supportsSkip: Boolean,
            posterScreen: com.nuvio.tv.core.poster.CustomPosterScreen
        ): Flow<NetworkResult<CatalogRow>> = flow {
            val query = extraArgs.getValue("search")
            queries += query
            emit(NetworkResult.Loading)
            if (fail) error("offline")
            emit(NetworkResult.Success(row(addon, query)))
        }

        override suspend fun clearCaches() = Unit

        private fun row(addon: Addon, query: String): CatalogRow = CatalogRow(
            addonId = addon.id,
            addonName = addon.displayName,
            addonBaseUrl = addon.baseUrl,
            catalogId = addon.catalogs.single().id,
            catalogName = addon.catalogs.single().name,
            type = ContentType.MOVIE,
            items = listOf(
                MetaPreview(
                    id = query,
                    type = ContentType.MOVIE,
                    name = query,
                    poster = null,
                    posterShape = PosterShape.POSTER,
                    background = null,
                    logo = null,
                    description = null,
                    releaseInfo = null,
                    imdbRating = null,
                    genres = emptyList()
                )
            )
        )
    }

    private fun searchableAddon(): Addon {
        val catalog = CatalogDescriptor(
            type = ContentType.MOVIE,
            id = "top",
            name = "Top",
            extra = listOf(CatalogExtra(name = "search"))
        )
        return Addon(
            id = "addon",
            name = "Addon",
            version = "1",
            description = null,
            logo = null,
            baseUrl = "https://example.test",
            catalogs = listOf(catalog),
            types = listOf(ContentType.MOVIE),
            resources = emptyList()
        )
    }
}
