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
import androidx.compose.ui.unit.dp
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
import com.nuvio.tv.core.player.CinemaSelectionMode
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

private enum class CinemaChoice { ACTIVATE, MODE, QUALITY, LANGUAGE, FALLBACK, FULL_HD, REMUX }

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
        val rowFocus = remember { CinemaChoice.entries.associateWith { FocusRequester() } }
        val scroll = rememberScrollState()
        var picker by remember(owner) { mutableStateOf<CinemaChoice?>(null) }
        var returnFocus by remember(owner) { mutableStateOf(CinemaChoice.ACTIVATE) }
        fun openPicker(choice: CinemaChoice) { returnFocus = choice; picker = choice }
        fun choose(next: CinemaPreferences) { draft = next; picker = null }
        var saving by remember { mutableStateOf(false) }
        var saveFailed by remember { mutableStateOf(false) }
        val unknown = stringResource(R.string.cinema_unknown)
        val network = when (device.metered) {
            true -> stringResource(R.string.cinema_network_metered)
            false -> stringResource(R.string.cinema_network_unmetered)
            null -> unknown
        }

        when (picker) {
            CinemaChoice.ACTIVATE -> CinemaBooleanPicker(
                R.string.cinema_activate, shown.enabled, R.string.cinema_activate_yes_desc, R.string.cinema_activate_no_desc,
                onSelected = { choose(shown.copy(enabled = it)) }, onDismiss = { picker = null }
            )
            CinemaChoice.MODE -> SettingsSingleChoiceDialog(
                title = stringResource(R.string.cinema_selection_mode),
                options = listOf(
                    SettingsPickerOption(CinemaSelectionMode.AUTOMATIC, stringResource(R.string.cinema_mode_automatic), stringResource(R.string.cinema_mode_automatic_desc)),
                    SettingsPickerOption(CinemaSelectionMode.ADVANCED, stringResource(R.string.cinema_mode_advanced), stringResource(R.string.cinema_mode_advanced_desc))
                ),
                selectedValue = shown.selectionMode,
                onOptionSelected = { choose(shown.copy(selectionMode = it)) },
                onDismiss = { picker = null }, width = 520.dp
            )
            CinemaChoice.QUALITY -> SettingsSingleChoiceDialog(
                title = stringResource(R.string.cinema_quality),
                options = CinemaQuality.entries.map {
                    SettingsPickerOption(it, stringResource(it.label), stringResource(it.description))
                },
                selectedValue = shown.quality,
                onOptionSelected = { choose(shown.copy(quality = it)) },
                onDismiss = { picker = null }, width = 520.dp
            )
            CinemaChoice.LANGUAGE -> SettingsSingleChoiceDialog(
                title = stringResource(R.string.cinema_language),
                options = listOf<CinemaLanguage?>(null, CinemaLanguage.DUBBED, CinemaLanguage.SUBTITLED).map {
                    SettingsPickerOption(it, stringResource(it.fixedLabel), stringResource(it.fixedDescription))
                },
                selectedValue = shown.language,
                onOptionSelected = { choose(shown.copy(language = it)) },
                onDismiss = { picker = null }, width = 520.dp
            )
            CinemaChoice.FALLBACK -> SettingsSingleChoiceDialog(
                title = stringResource(R.string.cinema_fallback),
                options = CinemaFallback.entries.map {
                    SettingsPickerOption(it, stringResource(it.label), stringResource(it.description))
                },
                selectedValue = shown.fallback,
                onOptionSelected = { choose(shown.copy(fallback = it)) },
                onDismiss = { picker = null }, width = 520.dp
            )
            CinemaChoice.FULL_HD -> CinemaBooleanPicker(
                R.string.cinema_limit_fhd, shown.limitToFullHd, R.string.cinema_fhd_yes_desc, R.string.cinema_fhd_no_desc,
                onSelected = { choose(shown.copy(limitToFullHd = it)) }, onDismiss = { picker = null }
            )
            CinemaChoice.REMUX -> CinemaBooleanPicker(
                R.string.cinema_allow_remux, shown.allowRemux, R.string.cinema_remux_yes_desc, R.string.cinema_remux_no_desc,
                onSelected = { choose(shown.copy(allowRemux = it)) }, onDismiss = { picker = null }
            )
            null -> NuvioDialog(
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
                modifier = Modifier.verticalScroll(scroll)
            ) {
                SettingsActionRow(
                    title = stringResource(R.string.cinema_activate),
                    subtitle = stringResource(if (shown.enabled) R.string.cinema_activate_yes_desc else R.string.cinema_activate_no_desc),
                    value = stringResource(if (shown.enabled) R.string.cinema_on else R.string.cinema_off),
                    onClick = { openPicker(CinemaChoice.ACTIVATE) },
                    modifier = Modifier.focusRequester(rowFocus.getValue(CinemaChoice.ACTIVATE)),
                    enabled = !saving
                )
                SettingsActionRow(
                    title = stringResource(R.string.cinema_selection_mode),
                    subtitle = stringResource(if (shown.selectionMode == CinemaSelectionMode.AUTOMATIC) R.string.cinema_mode_automatic_desc else R.string.cinema_mode_advanced_desc),
                    value = stringResource(if (shown.selectionMode == CinemaSelectionMode.AUTOMATIC) R.string.cinema_mode_automatic else R.string.cinema_mode_advanced),
                    onClick = { openPicker(CinemaChoice.MODE) },
                    modifier = Modifier.focusRequester(rowFocus.getValue(CinemaChoice.MODE)),
                    enabled = !saving
                )
                SettingsActionRow(
                    title = stringResource(R.string.cinema_quality),
                    subtitle = stringResource(shown.quality.description),
                    value = stringResource(shown.quality.label),
                    onClick = { openPicker(CinemaChoice.QUALITY) },
                    modifier = Modifier.focusRequester(rowFocus.getValue(CinemaChoice.QUALITY)),
                    enabled = !saving && shown.selectionMode == CinemaSelectionMode.ADVANCED
                )
                SettingsActionRow(
                    title = stringResource(R.string.cinema_language),
                    subtitle = stringResource(shown.language.fixedDescription),
                    value = stringResource(shown.language.fixedLabel),
                    onClick = { openPicker(CinemaChoice.LANGUAGE) },
                    modifier = Modifier.focusRequester(rowFocus.getValue(CinemaChoice.LANGUAGE)),
                    enabled = !saving
                )
                SettingsActionRow(
                    title = stringResource(R.string.cinema_fallback),
                    subtitle = stringResource(shown.fallback.description),
                    value = stringResource(shown.fallback.label),
                    onClick = { openPicker(CinemaChoice.FALLBACK) },
                    modifier = Modifier.focusRequester(rowFocus.getValue(CinemaChoice.FALLBACK)),
                    enabled = !saving
                )
                SettingsActionRow(
                    title = stringResource(R.string.cinema_limit_fhd),
                    subtitle = stringResource(if (shown.limitToFullHd) R.string.cinema_fhd_yes_desc else R.string.cinema_fhd_no_desc),
                    value = stringResource(if (shown.limitToFullHd) R.string.cinema_on else R.string.cinema_off),
                    onClick = { openPicker(CinemaChoice.FULL_HD) },
                    modifier = Modifier.focusRequester(rowFocus.getValue(CinemaChoice.FULL_HD)),
                    enabled = !saving && shown.selectionMode == CinemaSelectionMode.ADVANCED
                )
                SettingsActionRow(
                    title = stringResource(R.string.cinema_allow_remux),
                    subtitle = stringResource(if (shown.allowRemux) R.string.cinema_remux_yes_desc else R.string.cinema_remux_no_desc),
                    value = stringResource(if (shown.allowRemux) R.string.cinema_on else R.string.cinema_off),
                    onClick = { openPicker(CinemaChoice.REMUX) },
                    modifier = Modifier.focusRequester(rowFocus.getValue(CinemaChoice.REMUX)),
                    enabled = !saving && shown.selectionMode == CinemaSelectionMode.ADVANCED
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
            LaunchedEffect(returnFocus) {
                repeat(2) { androidx.compose.runtime.withFrameNanos { } }
                rowFocus.getValue(returnFocus).requestFocus()
            }
            }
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


@Composable
private fun CinemaBooleanPicker(
    title: Int, selected: Boolean, yesDescription: Int, noDescription: Int,
    onSelected: (Boolean) -> Unit, onDismiss: () -> Unit
) {
    SettingsSingleChoiceDialog(
        title = stringResource(title),
        options = listOf(
            SettingsPickerOption(true, stringResource(R.string.cinema_on), stringResource(yesDescription)),
            SettingsPickerOption(false, stringResource(R.string.cinema_off), stringResource(noDescription))
        ),
        selectedValue = selected, onOptionSelected = onSelected, onDismiss = onDismiss, width = 520.dp
    )
}

private val CinemaQuality.description: Int get() = when (this) {
    CinemaQuality.MAXIMUM -> R.string.cinema_max_desc
    CinemaQuality.BALANCED -> R.string.cinema_balanced_desc
    CinemaQuality.ECONOMY -> R.string.cinema_economy_desc
}

private val CinemaLanguage?.fixedDescription: Int get() = when (this) {
    null -> R.string.cinema_language_ask_desc
    CinemaLanguage.DUBBED -> R.string.cinema_dubbed_desc
    CinemaLanguage.SUBTITLED -> R.string.cinema_subtitled_desc
}

private val CinemaFallback.description: Int get() = when (this) {
    CinemaFallback.MANUAL -> R.string.cinema_manual_desc
    CinemaFallback.ASK -> R.string.cinema_fallback_ask_desc
    CinemaFallback.AUTOMATIC -> R.string.cinema_auto_desc
}
