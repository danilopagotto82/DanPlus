package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingLibraryProviderRegistry
import com.nuvio.tv.core.tracking.TrackingProgressProviderRegistry
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingSourceController
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktAuthState
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.mdblist.MdbListTestHarness
import com.nuvio.tv.data.simkl.SimklAnimeIdPreference
import com.nuvio.tv.data.simkl.SimklAuthRepository
import com.nuvio.tv.data.simkl.SimklApiConfiguration
import com.nuvio.tv.data.simkl.SimklAuthRepositoryTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import io.mockk.coVerify
import com.nuvio.tv.domain.model.LibrarySourceMode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TrackingSettingsViewModelTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    @Test
    fun `source reconciliation waits for credentials of the selected profile`() = runTest {
        val harness = MdbListTestHarness()
        harness.store.selectProfile(2)
        harness.connected()
        harness.store.selectProfile(1)
        harness.connected()
        val activeProfile = MutableStateFlow(1)
        val profiles = mockk<ProfileManager> { every { activeProfileId } returns activeProfile }
        val reconciliations = mutableListOf<Set<TrackingProviderId>>()
        val controller = mockk<TrackingSourceController> {
            every { watchProgressSource } returns MutableStateFlow(WatchProgressSource.MDBLIST)
            every { librarySourceMode } returns MutableStateFlow(LibrarySourceMode.LOCAL)
            coEvery { reconcileConnectedProviders(any(), any(), any()) } coAnswers {
                reconciliations += firstArg<Set<TrackingProviderId>>()
                Unit
            }
        }
        val settings = mockk<TraktSettingsDataStore> {
            every { simklAnimeIdPreference } returns MutableStateFlow(SimklAnimeIdPreference.DEFAULT)
        }
        val trakt = mockk<TraktAuthDataStore> { every { state } returns flowOf(TraktAuthState()) }
        val simklStorage = SimklAuthRepositoryTest.FakeStorage()
        val viewModel = TrackingSettingsViewModel(
            controller, settings, mockk(), trakt, harness.store,
            com.nuvio.tv.data.wetrakr.WeTrakrAuthStore(com.nuvio.tv.data.wetrakr.InMemoryWeTrakrAuthPersistence()),
            profiles, simklRepository(simklStorage)
        )
        runCurrent()
        assertEquals(setOf(TrackingProviderId.MDBLIST), viewModel.uiState.value.connectedProviderIds)
        val previousCount = reconciliations.size
        activeProfile.value = 2
        runCurrent()
        assertFalse(viewModel.uiState.value.isReady)
        assertEquals(previousCount, reconciliations.size)
        harness.store.selectProfile(2)
        simklStorage.switchProfile(2)
        runCurrent()
        assertTrue(viewModel.uiState.value.isReady)
        assertEquals(WatchProgressSource.MDBLIST, viewModel.uiState.value.watchProgressSource)
        assertTrue(reconciliations.all { TrackingProviderId.MDBLIST in it })
    }

    @Test
    fun `Simkl is connected only when its auth scope belongs to the selected profile`() = runTest {
        val mdbList = MdbListTestHarness().store
        val activeProfile = MutableStateFlow(1)
        val profiles = mockk<ProfileManager> { every { activeProfileId } returns activeProfile }
        val controller = mockk<TrackingSourceController> {
            every { watchProgressSource } returns MutableStateFlow(WatchProgressSource.SIMKL)
            every { librarySourceMode } returns MutableStateFlow(LibrarySourceMode.SIMKL)
            coEvery { reconcileConnectedProviders(any(), any(), any()) } returns Unit
        }
        val settings = mockk<TraktSettingsDataStore> {
            every { simklAnimeIdPreference } returns MutableStateFlow(SimklAnimeIdPreference.DEFAULT)
        }
        val trakt = mockk<TraktAuthDataStore> { every { state } returns flowOf(TraktAuthState()) }
        val simklStorage = SimklAuthRepositoryTest.FakeStorage().apply {
            switchProfile(2)
            completePinAuthorization("profile-two", currentScope())
            switchProfile(1)
            completePinAuthorization("profile-one", currentScope())
        }
        val viewModel = TrackingSettingsViewModel(
            controller, settings, mockk(), trakt, mdbList,
            com.nuvio.tv.data.wetrakr.WeTrakrAuthStore(com.nuvio.tv.data.wetrakr.InMemoryWeTrakrAuthPersistence()),
            profiles, simklRepository(simklStorage)
        )
        runCurrent()
        assertEquals(setOf(TrackingProviderId.SIMKL), viewModel.uiState.value.connectedProviderIds)

        activeProfile.value = 2
        mdbList.selectProfile(2)
        runCurrent()
        assertFalse(TrackingProviderId.SIMKL in viewModel.uiState.value.connectedProviderIds)

        // Equal credential states still publish different owners.
        simklStorage.switchProfile(2)
        runCurrent()
        assertEquals(setOf(TrackingProviderId.SIMKL), viewModel.uiState.value.connectedProviderIds)
        assertEquals(WatchProgressSource.SIMKL, viewModel.uiState.value.watchProgressSource)
        assertEquals(LibrarySourceMode.SIMKL, viewModel.uiState.value.librarySourceMode)

        simklStorage.clearAuth()
        runCurrent()
        assertFalse(TrackingProviderId.SIMKL in viewModel.uiState.value.connectedProviderIds)
    }

    @Test
    fun `queued reconciliation cannot write preferences after its Simkl owner is replaced`() = runTest {
        val active = MutableStateFlow(1)
        val profiles = mockk<ProfileManager> {
            every { activeProfileId } returns active
            every { selectionMutex } returns Mutex()
            coEvery { savedActiveProfileId() } coAnswers { active.value }
        }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val settings = mockk<TraktSettingsDataStore>(relaxed = true)
        coEvery { settings.getWatchProgressSource(1) } coAnswers {
            entered.complete(Unit)
            release.await()
            WatchProgressSource.SIMKL
        }
        val controller = TrackingSourceController(
            settings, TrackingProgressProviderRegistry(emptySet()), TrackingLibraryProviderRegistry(emptySet()),
            mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), profiles
        )
        val storage = SimklAuthRepositoryTest.FakeStorage()
        val owner = storage.currentScope()
        storage.completePinAuthorization("fixture", owner)
        val auth = simklRepository(storage)
        val holdingControllerLock = async { controller.selectWatchProgressSource(WatchProgressSource.SIMKL) }
        entered.await()
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            controller.reconcileConnectedProviders(setOf(TrackingProviderId.SIMKL), owner, auth)
        }
        storage.clearAuth()
        storage.completePinAuthorization("replacement", storage.currentScope())
        release.complete(Unit)
        holdingControllerLock.await()
        pending.await()

        coVerify(exactly = 1) { settings.getWatchProgressSource(1) }
        coVerify(exactly = 0) { settings.setWatchProgressSource(any(), any()) }
        coVerify(exactly = 0) { settings.setLibrarySourceMode(any(), any()) }
    }

    private fun simklRepository(storage: SimklAuthRepositoryTest.FakeStorage) = SimklAuthRepository(
        mockk(), SimklApiConfiguration("test-client", "nuvio", "1.0"), storage
    )
}
