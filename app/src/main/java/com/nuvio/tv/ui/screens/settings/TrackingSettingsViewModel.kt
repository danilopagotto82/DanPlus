package com.nuvio.tv.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingSourceController
import com.nuvio.tv.core.tracking.TrackingSourceSelection
import com.nuvio.tv.core.tracking.availableLibrarySourceModes
import com.nuvio.tv.core.tracking.availableWatchProgressSources
import com.nuvio.tv.core.tracking.effectiveTrackingSourceSelection
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.simkl.SimklAnimeIdPreference
import com.nuvio.tv.data.simkl.SimklAuthRepository
import com.nuvio.tv.data.simkl.SimklSyncRepository
import com.nuvio.tv.data.mdblist.MdbListAuthStore
import com.nuvio.tv.domain.model.LibrarySourceMode
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TrackingSettingsUiState(
    val watchProgressSource: WatchProgressSource = WatchProgressSource.NUVIO_SYNC,
    val librarySourceMode: LibrarySourceMode = LibrarySourceMode.LOCAL,
    val connectedProviderIds: Set<TrackingProviderId> = emptySet(),
    val simklAnimeIdPreference: SimklAnimeIdPreference = SimklAnimeIdPreference.DEFAULT,
    val isReady: Boolean = false
) {
    val availableWatchProgressSources: List<WatchProgressSource>
        get() = availableWatchProgressSources(connectedProviderIds)

    val availableLibrarySourceModes: List<LibrarySourceMode>
        get() = availableLibrarySourceModes(connectedProviderIds)
}

@HiltViewModel
class TrackingSettingsViewModel @Inject constructor(
    private val sourceController: TrackingSourceController,
    private val settingsDataStore: TraktSettingsDataStore,
    private val simklSyncRepository: SimklSyncRepository,
    traktAuthDataStore: TraktAuthDataStore,
    mdbListAuth: MdbListAuthStore,
    weTrakrAuth: com.nuvio.tv.data.wetrakr.WeTrakrAuthStore,
    profiles: ProfileManager,
    simklAuthRepository: SimklAuthRepository
) : ViewModel() {
    private val _uiState = MutableStateFlow(TrackingSettingsUiState())
    val uiState: StateFlow<TrackingSettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val connected = combine(
                traktAuthDataStore.state,
                mdbListAuth.state,
                weTrakrAuth.state,
                profiles.activeProfileId,
                simklAuthRepository.observeActiveProfile(profiles.activeProfileId)
            ) { trakt, mdblist, wetrakr, profileId, simkl ->
                val simklOwner = simkl.owner
                if (mdblist.scope.profileId != profileId || simklOwner == null || simklOwner.profileId != profileId) {
                    null
                } else {
                    val providers = buildSet<TrackingProviderId> {
                        if (trakt.isAuthenticated) add(TrackingProviderId.TRAKT)
                        if (mdblist.isAuthenticated) add(TrackingProviderId.MDBLIST)
                        if (wetrakr.isAuthenticated && wetrakr.scope.profileId == profileId) add(TrackingProviderId.WETRAKR)
                        if (simkl.state.isAuthenticated &&
                            simklAuthRepository.matchesConnection(simklOwner, true) &&
                            simklOwner.profileId == profiles.activeProfileId.value
                        ) {
                            add(TrackingProviderId.SIMKL)
                        }
                    }
                    simklOwner to providers
                }
            }
            combine(
                sourceController.watchProgressSource,
                sourceController.librarySourceMode,
                connected,
                settingsDataStore.simklAnimeIdPreference
            ) { watchProgressSource, librarySourceMode, connection, animeIdPref ->
                if (connection == null) return@combine null to TrackingSettingsUiState()
                val (owner, connectedProviderIds) = connection
                val effective = effectiveTrackingSourceSelection(
                    requested = TrackingSourceSelection(watchProgressSource, librarySourceMode),
                    connectedProviderIds = connectedProviderIds
                )
                owner to TrackingSettingsUiState(
                    watchProgressSource = effective.watchProgressSource,
                    librarySourceMode = effective.librarySourceMode,
                    connectedProviderIds = connectedProviderIds,
                    simklAnimeIdPreference = animeIdPref,
                    isReady = true
                )
            }.collect { (owner, state) ->
                val current = owner != null && owner.profileId == profiles.activeProfileId.value &&
                    mdbListAuth.scope().profileId == owner.profileId &&
                    simklAuthRepository.matchesConnection(owner, TrackingProviderId.SIMKL in state.connectedProviderIds)
                _uiState.value = if (current) state else TrackingSettingsUiState()
                if (current && owner != null) {
                    sourceController.reconcileConnectedProviders(state.connectedProviderIds, owner, simklAuthRepository)
                }
            }
        }
    }

    fun selectWatchProgressSource(source: WatchProgressSource) {
        viewModelScope.launch {
            sourceController.selectWatchProgressSource(source)
        }
    }

    fun selectLibrarySourceMode(mode: LibrarySourceMode) {
        viewModelScope.launch {
            sourceController.selectLibrarySourceMode(mode)
        }
    }

    fun selectSimklAnimeIdPreference(preference: SimklAnimeIdPreference) {
        viewModelScope.launch {
            settingsDataStore.setSimklAnimeIdPreference(preference)
            simklSyncRepository.invalidateProjections(preference)
        }
    }
}
