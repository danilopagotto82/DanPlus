package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.R
import com.nuvio.tv.core.player.CinemaDevice
import com.nuvio.tv.core.player.CinemaFallback
import com.nuvio.tv.core.player.CinemaLanguage
import com.nuvio.tv.core.player.CinemaPreferences
import com.nuvio.tv.core.player.CinemaQuality
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CinemaSettingsStore
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import javax.inject.Inject

internal data class CinemaSettingsOwner(val profileId: Int, val revision: Long)

@HiltViewModel
class CinemaSettingsViewModel @Inject constructor(
    private val profiles: ProfileManager,
    private val store: CinemaSettingsStore
) : ViewModel() {
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val settings = combine(profiles.activeProfileId, profiles.profileSelectionRevision, ::CinemaSettingsOwner)
        .flatMapLatest { owner ->
            store.preferences(owner.profileId).map<CinemaPreferences, Pair<CinemaSettingsOwner, CinemaPreferences>?> { owner to it }
                .onStart { emit(null) }
        }

    internal fun isCurrent(owner: CinemaSettingsOwner) =
        profiles.activeProfileId.value == owner.profileId &&
            profiles.profileSelectionRevision.value == owner.revision

    internal suspend fun save(owner: CinemaSettingsOwner, settings: CinemaPreferences): Boolean {
        if (!isCurrent(owner) || profiles.savedActiveProfileId() != owner.profileId || !isCurrent(owner)) return false
        store.save(owner.profileId, settings)
        return isCurrent(owner)
    }
}

@Composable
internal fun CinemaSettingsRow(
    modifier: Modifier = Modifier,
    viewModel: CinemaSettingsViewModel = hiltViewModel()
) {
    val current by viewModel.settings.collectAsStateWithLifecycle(initialValue = null)
    val owner = current?.first
    val settings = current?.second
    val scope = rememberCoroutineScope()
    var draft by remember(owner) { mutableStateOf<CinemaPreferences?>(null) }

    SettingsActionRow(
        title = stringResource(R.string.cinema_title),
        subtitle = stringResource(R.string.cinema_settings_subtitle),
        value = stringResource(if (settings?.enabled == true) R.string.cinema_on else R.string.cinema_off),
        onClick = { draft = settings },
        leadingIcon = Icons.Default.Movie,
        modifier = modifier
    )

    val shown = draft
    if (shown != null && owner != null) {
        val context = LocalContext.current
        val device = remember { CinemaDevice.capture(context) }
        val focus = remember { FocusRequester() }
        var saving by remember { mutableStateOf(false) }
        var saveFailed by remember { mutableStateOf(false) }
        val unknown = stringResource(R.string.cinema_unknown)
        val network = when (device.metered) {
            true -> stringResource(R.string.cinema_network_metered)
            false -> stringResource(R.string.cinema_network_unmetered)
            null -> unknown
        }

        NuvioDialog(
            title = stringResource(R.string.cinema_title),
            subtitle = stringResource(
                R.string.cinema_device_summary,
                device.model.ifBlank { unknown },
                device.maxHeight?.let { "${it}p" } ?: unknown,
                network,
                device.audioRoute ?: unknown
            ),
            onDismiss = { if (!saving) draft = null }
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                SettingsToggleRow(
                    title = stringResource(R.string.cinema_activate),
                    subtitle = null,
                    checked = shown.enabled,
                    onToggle = { draft = shown.copy(enabled = !shown.enabled) },
                    modifier = Modifier.focusRequester(focus),
                    enabled = !saving
                )
                SettingsActionRow(
                    title = stringResource(R.string.cinema_quality),
                    subtitle = null,
                    value = stringResource(shown.quality.label),
                    onClick = {
                        draft = shown.copy(quality = CinemaQuality.entries[(shown.quality.ordinal + 1) % CinemaQuality.entries.size])
                    },
                    enabled = !saving
                )
                SettingsActionRow(
                    title = stringResource(R.string.cinema_language),
                    subtitle = null,
                    value = stringResource(shown.language.fixedLabel),
                    onClick = {
                        draft = shown.copy(language = when (shown.language) {
                            null -> CinemaLanguage.DUBBED
                            CinemaLanguage.DUBBED -> CinemaLanguage.SUBTITLED
                            CinemaLanguage.SUBTITLED -> null
                        })
                    },
                    enabled = !saving
                )
                SettingsActionRow(
                    title = stringResource(R.string.cinema_fallback),
                    subtitle = null,
                    value = stringResource(shown.fallback.label),
                    onClick = {
                        draft = shown.copy(fallback = CinemaFallback.entries[(shown.fallback.ordinal + 1) % CinemaFallback.entries.size])
                    },
                    enabled = !saving
                )
                SettingsToggleRow(
                    title = stringResource(R.string.cinema_limit_fhd),
                    subtitle = null,
                    checked = shown.limitToFullHd,
                    onToggle = { draft = shown.copy(limitToFullHd = !shown.limitToFullHd) },
                    enabled = !saving
                )
                SettingsToggleRow(
                    title = stringResource(R.string.cinema_allow_remux),
                    subtitle = stringResource(R.string.cinema_remux_hint),
                    checked = shown.allowRemux,
                    onToggle = { draft = shown.copy(allowRemux = !shown.allowRemux) },
                    enabled = !saving
                )
                SettingsActionRow(
                    title = stringResource(R.string.cinema_save),
                    subtitle = if (saveFailed) stringResource(R.string.cinema_save_failed) else null,
                    onClick = {
                        if (!saving) {
                            saving = true
                            saveFailed = false
                            scope.launch {
                                try {
                                    if (viewModel.save(owner, shown)) draft = null else saveFailed = true
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    saveFailed = true
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    },
                    enabled = !saving
                )
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}

private val CinemaQuality.label: Int get() = when (this) {
    CinemaQuality.MAXIMUM -> R.string.cinema_quality_maximum
    CinemaQuality.BALANCED -> R.string.cinema_quality_balanced
    CinemaQuality.ECONOMY -> R.string.cinema_quality_economy
}

private val CinemaLanguage?.fixedLabel: Int get() = when (this) {
    null -> R.string.cinema_ask
    CinemaLanguage.DUBBED -> R.string.cinema_always_dubbed
    CinemaLanguage.SUBTITLED -> R.string.cinema_always_subtitled
}

private val CinemaFallback.label: Int get() = when (this) {
    CinemaFallback.MANUAL -> R.string.cinema_manual
    CinemaFallback.ASK -> R.string.cinema_ask
    CinemaFallback.AUTOMATIC -> R.string.cinema_automatic_notice
}
