@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Text
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.scout.FamilyMatchLocalService
import com.nuvio.tv.data.local.FamilyConsentPreference
import com.nuvio.tv.ui.components.NuvioDialog
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

internal data class FamilyMatchUiState(val open: Boolean = false, val busy: Boolean = false,
    val canRevoke: Boolean = false,
    val unavailable: Boolean = false, val published: Boolean = false, val page: Int = 0,
    val preference: FamilyConsentPreference? = null,
    val results: List<FamilyMatchLocalService.Result> = emptyList())

@HiltViewModel
class FamilyMatchViewModel @Inject constructor(private val service: FamilyMatchLocalService) : ViewModel() {
    private val mutable = MutableStateFlow(FamilyMatchUiState())
    internal val state = mutable.asStateFlow()
    private var owner: FamilyMatchLocalService.Owner? = null
    private var job: Job? = null
    private var guard: Job? = null
    private var resultStamp: Long? = null
    private var request = 0L
    fun open() {
        close()
        val token = request
        mutable.value = FamilyMatchUiState(open = true, busy = true)
        job = viewModelScope.launch {
            try {
                val captured = service.capture()
                if (request != token) return@launch
                owner = captured
                val preference = captured?.let { service.readConsent(it) }
                if (request != token || owner !== captured) return@launch
                mutable.value = FamilyMatchUiState(open = true, unavailable = preference == null,
                    canRevoke = preference?.enabled == true, preference = preference)
                if (captured != null && preference != null) {
                    guard = viewModelScope.launch {
                        // Clear the UI promptly if security scope changes. No network.
                        try {
                            while (request == token) {
                                delay(500)
                                val stamp = resultStamp
                                if (!service.stillCurrent(captured, stamp) && request == token && stamp == resultStamp) {
                                    close()
                                    break
                                }
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { if (request == token) close() }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (request == token) mutable.value = FamilyMatchUiState(open = true, unavailable = true) }
        }
    }
    fun publish() {
        val captured = owner ?: return
        if (mutable.value.busy) return
        val expected = mutable.value.preference ?: return
        resultStamp = null
        job?.cancel()
        mutable.value = FamilyMatchUiState(open = true, busy = true)
        job = viewModelScope.launch {
            try {
                val result = service.publishAndCompare(captured, expected)
                if (owner !== captured) return@launch
                resultStamp = result?.stamp
                mutable.value = FamilyMatchUiState(open = true, unavailable = result == null,
                    canRevoke = true, published = result != null, preference = result?.preference, results = result?.results.orEmpty())
                // Results expire; the individual preference remains until explicitly revoked or retired.
                delay(30_000)
                if (owner === captured) close()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (owner === captured) mutable.value = FamilyMatchUiState(open = true, unavailable = true, canRevoke = true) }
        }
    }
    fun revoke() {
        val captured = owner ?: return
        if (mutable.value.busy || !mutable.value.canRevoke) return
        // Revoking changes the session stamp before the preference write finishes.
        resultStamp = null
        guard?.cancel()
        guard = null
        job?.cancel()
        mutable.value = FamilyMatchUiState(open = true, busy = true)
        job = viewModelScope.launch {
            try {
                val revoked = service.revoke(captured)
                if (owner === captured) {
                    if (revoked) close() else mutable.value = FamilyMatchUiState(open = true, unavailable = true, canRevoke = true)
                }
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (owner === captured) mutable.value = FamilyMatchUiState(open = true, unavailable = true, canRevoke = true) }
        }
    }
    fun next() { val s = mutable.value; if (s.results.size > (s.page+1)*4) mutable.value = s.copy(page = s.page+1) }
    fun previous() { val s = mutable.value; if (s.page > 0) mutable.value = s.copy(page = s.page-1) }
    fun close() {
        request++
        owner = null
        resultStamp = null
        job?.cancel(); job = null
        guard?.cancel(); guard = null
        mutable.value = FamilyMatchUiState()
    }
}

@Composable
internal fun FamilyMatchDialog(state: FamilyMatchUiState, vm: FamilyMatchViewModel) {
    NuvioDialog(onDismiss = vm::close, title = stringResource(R.string.family_match_title)) {
        Text(stringResource(R.string.family_match_consent))
        SettingsActionRow(title = stringResource(android.R.string.cancel), subtitle = null, onClick = vm::close)
        if (state.unavailable) Text(stringResource(R.string.family_match_unavailable))
        if (!state.busy && !state.unavailable) SettingsActionRow(
            title = stringResource(if (state.preference?.enabled == true) R.string.family_match_compare else R.string.family_match_publish),
            subtitle = null, onClick = vm::publish)
        if (!state.busy && state.canRevoke) SettingsActionRow(title = stringResource(R.string.family_match_revoke), subtitle = null, onClick = vm::revoke)
        if (state.published && state.results.isEmpty()) Text(stringResource(R.string.family_match_empty))
        if (state.published) {
            state.results.drop(state.page*4).take(4).forEach {
                Text(stringResource(R.string.family_match_result, it.title, it.matchCount, it.likeCount),
                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            if (state.page > 0) SettingsActionRow(title = stringResource(R.string.personal_history_previous), subtitle = null, onClick = vm::previous)
            if (state.results.size > (state.page+1)*4) SettingsActionRow(title = stringResource(R.string.personal_history_next), subtitle = null, onClick = vm::next)
        }
    }
}
