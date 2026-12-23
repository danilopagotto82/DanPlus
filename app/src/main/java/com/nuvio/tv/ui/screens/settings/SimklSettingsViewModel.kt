package com.nuvio.tv.ui.screens.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.simkl.SimklAuthError
import com.nuvio.tv.data.simkl.SimklAuthException
import com.nuvio.tv.data.simkl.SimklAuthRepository
import com.nuvio.tv.data.simkl.SimklAuthScope
import com.nuvio.tv.data.simkl.SimklConnectionMode
import com.nuvio.tv.data.simkl.SimklPinPollResult
import com.nuvio.tv.data.simkl.SimklSyncRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SimklSettingsUiState(
    val mode: SimklConnectionMode = SimklConnectionMode.DISCONNECTED,
    val credentialsConfigured: Boolean = true,
    val isLoading: Boolean = false,
    val isPolling: Boolean = false,
    val username: String? = null,
    val userCode: String? = null,
    val verificationUri: String? = null,
    val expiresAtEpochMs: Long? = null,
    val pollIntervalSeconds: Int = 5,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val owner: SimklAuthScope? = null,
    val cleanupPending: Boolean = false
)

@HiltViewModel
class SimklSettingsViewModel @Inject constructor(
    private val authRepository: SimklAuthRepository,
    private val syncRepository: SimklSyncRepository,
    @ApplicationContext private val context: Context,
    private val profiles: ProfileManager
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        SimklSettingsUiState(credentialsConfigured = authRepository.hasRequiredCredentials())
    )
    val uiState: StateFlow<SimklSettingsUiState> = _uiState.asStateFlow()
    private var connectJob: Job? = null
    private var identityRefreshJob: Job? = null
    private var pollJob: Job? = null
    private var syncJob: Job? = null

    init {
        viewModelScope.launch {
            authRepository.observeActiveProfile(profiles.activeProfileId).collectLatest { (owner, state) ->
                if (owner != _uiState.value.owner) {
                    cancelConnectionJobs()
                    identityRefreshJob?.cancel()
                    identityRefreshJob = null
                    syncJob?.cancel()
                    syncJob = null
                    _uiState.value = SimklSettingsUiState(credentialsConfigured = authRepository.hasRequiredCredentials())
                }
                _uiState.update { current ->
                    current.copy(
                        mode = state.mode,
                        credentialsConfigured = authRepository.hasRequiredCredentials(),
                        isPolling = state.mode == SimklConnectionMode.AWAITING_APPROVAL && current.isPolling,
                        username = state.username,
                        userCode = state.pinSession?.userCode,
                        verificationUri = state.pinSession?.verificationUri,
                        expiresAtEpochMs = state.pinSession?.expiresAtEpochMs,
                        pollIntervalSeconds = state.pinSession?.intervalSeconds ?: 5,
                        errorMessage = state.error?.message() ?: current.errorMessage.takeIf { current.cleanupPending },
                        owner = owner
                    )
                }
                if (
                    owner != null && authRepository.hasRequiredCredentials() &&
                    shouldRefreshMissingSimklIdentity(
                        state = state,
                        isRefreshBlocked = identityRefreshJob?.isActive == true || pollJob?.isActive == true
                    )
                ) {
                    identityRefreshJob = viewModelScope.launch {
                        try {
                            authRepository.refreshUserSettings(scope = owner)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Throwable) {
                            Unit
                        } finally {
                            identityRefreshJob = null
                        }
                    }
                }
                if (owner != null && state.mode == SimklConnectionMode.AWAITING_APPROVAL) {
                    startPolling(owner, false)
                } else if (shouldCancelSimklPolling(state.mode)) {
                    pollJob?.cancel()
                    pollJob = null
                }
            }
        }
    }

    fun onConnect(owner: SimklAuthScope? = _uiState.value.owner) {
        if (connectJob?.isActive == true || _uiState.value.isLoading) return
        if (owner != null && _uiState.value.cleanupPending) {
            onDisconnect(owner)
            return
        }
        if (!authRepository.hasRequiredCredentials()) {
            _uiState.update {
                it.copy(
                    credentialsConfigured = false,
                    errorMessage = context.getString(R.string.simkl_missing_credentials)
                )
            }
            return
        }
        if (owner == null || !isCurrent(owner)) return
        _uiState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = null) }
        connectJob = viewModelScope.launch {
            try {
                authRepository.startPinAuth(owner)
                updateFor(owner) {
                    it.copy(
                        statusMessage = context.getString(R.string.simkl_status_enter_code)
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                updateFor(owner) {
                    it.copy(errorMessage = error.toUserMessage())
                }
            } finally {
                if (isCurrent(owner)) {
                    connectJob = null
                    updateFor(owner) { it.copy(isLoading = false) }
                }
            }
        }
    }

    fun onRetryPolling(owner: SimklAuthScope? = _uiState.value.owner) {
        if (owner != null) startPolling(owner, true)
    }

    fun onCancel(owner: SimklAuthScope? = _uiState.value.owner) {
        if (owner == null || !isCurrent(owner) || authRepository.state.value.isAuthenticated) return
        cancelConnectionJobs()
        authRepository.cancelPinAuth(owner)
        updateFor(owner) {
            it.copy(isLoading = false, isPolling = false, statusMessage = null, errorMessage = null)
        }
    }

    fun onDisconnect(owner: SimklAuthScope) {
        if (!isCurrent(owner)) return
        cancelConnectionJobs()
        identityRefreshJob?.cancel()
        syncJob?.cancel()
        viewModelScope.launch {
            val removed = syncRepository.disconnect(owner)
            // Disconnect advances the auth generation. Use the new scope only for the status.
            val disconnected = authRepository.currentScope()
            if (disconnected.profileId == owner.profileId && disconnected.generation in owner.generation..(owner.generation + 1L) &&
                isCurrent(disconnected) && authRepository.state.value.mode == SimklConnectionMode.DISCONNECTED
            ) {
                _uiState.value = SimklSettingsUiState(
                    credentialsConfigured = authRepository.hasRequiredCredentials(),
                    statusMessage = context.getString(R.string.simkl_status_disconnected).takeIf { removed },
                    errorMessage = context.getString(R.string.account_error_generic_retry).takeUnless { removed },
                    owner = disconnected,
                    cleanupPending = !removed
                )
            }
        }
    }

    fun onSyncNow(owner: SimklAuthScope? = _uiState.value.owner) {
        if (owner == null || !isCurrent(owner) || !authRepository.hasRequiredCredentials()) return
        if (syncJob?.isActive == true) return
        syncJob = viewModelScope.launch {
            updateFor(owner) {
                it.copy(
                    isLoading = true,
                    errorMessage = null,
                    statusMessage = context.getString(R.string.simkl_status_syncing)
                )
            }
            try {
                syncRepository.refresh(TrackingRefreshIntent.USER_INITIATED, owner)
                if (profiles.savedActiveProfileId() != owner.profileId) return@launch
                val error = syncRepository.state.value.errorMessage
                updateFor(owner) {
                    it.copy(
                        statusMessage = if (error == null) context.getString(R.string.simkl_status_synced) else null,
                        errorMessage = error
                    )
                }
            } finally {
                updateFor(owner) { it.copy(isLoading = false) }
            }
        }
    }

    private fun startPolling(owner: SimklAuthScope, force: Boolean) {
        if (!isCurrent(owner) || !authRepository.hasRequiredCredentials()) return
        if (authRepository.state.value.pinSession == null || (pollJob?.isActive == true && !force)) return
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            updateFor(owner) { it.copy(isPolling = true, errorMessage = null) }
            while (isActive && isCurrent(owner)) {
                val session = authRepository.state.value.pinSession ?: break
                val remaining = (session.expiresAtEpochMs - System.currentTimeMillis()).coerceAtLeast(0L)
                delay((session.intervalSeconds * 1_000L).coerceAtMost(remaining))
                if (!isCurrent(owner)) break
                try {
                    when (authRepository.pollPin(owner)) {
                        SimklPinPollResult.Pending -> updateFor(owner) {
                            it.copy(statusMessage = context.getString(R.string.simkl_status_waiting))
                        }
                        SimklPinPollResult.Authorized -> {
                            if (!isCurrent(owner)) break
                            syncRepository.refresh(TrackingRefreshIntent.INVALIDATED, owner)
                            updateFor(owner) {
                                it.copy(isPolling = false, statusMessage = context.getString(R.string.simkl_status_connected))
                            }
                            break
                        }
                        SimklPinPollResult.Expired,
                        SimklPinPollResult.Invalidated -> {
                            updateFor(owner) {
                                it.copy(isPolling = false, errorMessage = context.getString(R.string.simkl_error_code_expired))
                            }
                            break
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    updateFor(owner) { it.copy(isPolling = false, errorMessage = error.toUserMessage()) }
                    break
                }
            }
        }
    }

    private fun cancelConnectionJobs() {
        connectJob?.cancel()
        connectJob = null
        pollJob?.cancel()
        pollJob = null
    }

    private fun isCurrent(owner: SimklAuthScope): Boolean =
        owner.profileId == profiles.activeProfileId.value && authRepository.isCurrent(owner)

    private fun updateFor(owner: SimklAuthScope, update: (SimklSettingsUiState) -> SimklSettingsUiState) {
        _uiState.update { current ->
            if (current.owner == owner && isCurrent(owner)) update(current) else current
        }
    }

    private fun SimklAuthError.message(): String = when (this) {
        SimklAuthError.MISSING_CLIENT_ID -> context.getString(R.string.simkl_missing_credentials)
        SimklAuthError.PIN_EXPIRED,
        SimklAuthError.PIN_INVALIDATED -> context.getString(R.string.simkl_error_code_expired)
        SimklAuthError.AUTHORIZATION_REVOKED -> context.getString(R.string.simkl_error_authorization_revoked)
        SimklAuthError.INVALID_PIN_RESPONSE,
        SimklAuthError.NETWORK -> context.getString(R.string.simkl_error_network)
    }

    private fun Throwable.toUserMessage(): String =
        (this as? SimklAuthException)?.error?.message()
            ?: message?.takeIf(String::isNotBlank)
            ?: context.getString(R.string.simkl_error_network)
}
