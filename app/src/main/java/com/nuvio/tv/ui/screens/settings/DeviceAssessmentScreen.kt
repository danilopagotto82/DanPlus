package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.core.player.CinemaPresetProposal
import com.nuvio.tv.core.player.CinemaQuality
import com.nuvio.tv.core.player.CinemaRemuxReadiness
import com.nuvio.tv.core.player.cinemaRemuxReadiness
import com.nuvio.tv.core.player.CINEMA_AUTOMATIC_HOMOLOGATED
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.core.assessment.AssessmentSourceField
import com.nuvio.tv.core.assessment.AssessmentAudioTopology
import com.nuvio.tv.core.assessment.AssessmentAudioInstallation
import com.nuvio.tv.data.local.DeviceLocalPlayerPreferences
import com.nuvio.tv.core.assessment.AssessmentAudioPreset
import com.nuvio.tv.data.local.DebridSettingsDataStore
import kotlinx.coroutines.flow.first
import android.app.Activity
import com.nuvio.tv.core.network.DiagnosticRunCoordinator
import com.nuvio.tv.core.network.displayMessage
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.assessment.AssessmentInputs
import com.nuvio.tv.core.assessment.AssessmentDeviceFacts
import com.nuvio.tv.core.assessment.AssessmentBitrateScope
import com.nuvio.tv.core.assessment.AssessmentItem
import com.nuvio.tv.core.network.StreamSweepEngine
import com.nuvio.tv.core.assessment.AssessmentResult
import com.nuvio.tv.core.assessment.AssessmentTier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.core.assessment.DeviceAssessmentApplier
import com.nuvio.tv.core.assessment.DeviceAssessmentEngine
import com.nuvio.tv.core.assessment.ProfileKind
import com.nuvio.tv.core.player.LastPlaybackDiagnostics
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Device Settings Assessment UI.
 *
 * State lives at the SCREEN level (rememberDeviceAssessmentState in
 * AdvancedSettingsContent) and the results render as MULTIPLE LazyColumn
 * items via deviceAssessmentItems. Both are deliberate: lazy items are
 * disposed when scrolled out of composition, so state held inside a single
 * tall item would die on scroll-away, and one tall item would also
 * cut cards off between focus stops. Per-card items scroll individually and
 * screen-level state survives recycling; the run coroutine launches on the
 * screen scope so a mid-run scroll can't cancel the sweep.
 */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
internal interface AssessmentDataStoreEntryPoint {
    fun playerSettingsDataStore(): com.nuvio.tv.data.local.PlayerSettingsDataStore
    fun debridSettingsDataStore(): DebridSettingsDataStore
    fun deviceLocalPlayerPreferences(): DeviceLocalPlayerPreferences
    fun cinemaSettingsStore(): com.nuvio.tv.data.local.CinemaSettingsStore
}

internal fun assessmentDeviceLocalStore(context: Context): DeviceLocalPlayerPreferences =
    dagger.hilt.android.EntryPointAccessors.fromApplication(
        context.applicationContext, AssessmentDataStoreEntryPoint::class.java
    ).deviceLocalPlayerPreferences()

internal fun assessmentDataStore(context: Context): com.nuvio.tv.data.local.PlayerSettingsDataStore =
    dagger.hilt.android.EntryPointAccessors.fromApplication(
        context.applicationContext,
        AssessmentDataStoreEntryPoint::class.java
    ).playerSettingsDataStore()

internal fun assessmentDebridStore(context: Context): DebridSettingsDataStore =
    dagger.hilt.android.EntryPointAccessors.fromApplication(
        context.applicationContext,
        AssessmentDataStoreEntryPoint::class.java
    ).debridSettingsDataStore()

// Assessment inner cards use a gently rounded rectangle instead of the
// settings pill: with multi-line content the pill's corner curvature
// clips first/last-line text at the card edges.
@Composable
private fun assessmentCardShape() = RoundedCornerShape(12.dp)

internal class DeviceAssessmentState {
    val run = DiagnosticUiRun()
    val running get() = run.running
    fun cancel() {
        run.cancel()
        passRows = emptyList(); passNotes = emptyMap(); sweepState = ""
        result = null; selectedProfile = null; runError = null; applyArmed = false; assessedProfileId = null
        networkIdentity = null; assessedNetwork = null; appliedCount = null
        assessedInputs = null; inputIdentity = null; deviceFactsCurrent = null; networkLabel = null
        sourceFields = emptySet(); profileCurrent = null; assessedAudioRoute = null
        cinemaPreview = null
    }
    var cinemaPreview by mutableStateOf<CinemaPresetProposal?>(null)
    var cinemaApplied by mutableStateOf<CinemaPresetProposal?>(null)
    var cinemaNotice by mutableStateOf<String?>(null)
    var includeSources by mutableStateOf(false)
    var audioInstallation by mutableStateOf(AssessmentAudioInstallation())
    var audioInstallationReady by mutableStateOf(true)
    var assessedAudioRoute: String? = null
    var sourceFields by mutableStateOf<Set<AssessmentSourceField>>(emptySet())
    var profileCurrent: (() -> Boolean)? = null
    var sweepState by mutableStateOf("")
    var runError by mutableStateOf<String?>(null)
    var passRows by mutableStateOf(listOf<Pair<String, Double?>>())
    // Why a row has no number, keyed by row label.
    var passNotes by mutableStateOf(mapOf<String, StreamSweepEngine.PassNote>())
    var result by mutableStateOf<AssessmentResult?>(null)
    var selectedProfile by mutableStateOf<ProfileKind?>(null)
    var applyArmed by mutableStateOf(false)
    val mutation = DiagnosticUiRun()
    val applying get() = mutation.running
    var assessedProfileId: Int? = null
    var networkIdentity: (() -> Any?)? = null
    var assessedNetwork: Any? = null
    fun networkValid(): Boolean = networkIdentity?.let { assessedNetwork != null && assessedNetwork == it() } ?: true
    fun invalidateNetwork(context: Context) {
        if (networkValid()) return
        cancel(); runError = context.getString(R.string.network_test_network_changed)
    }
    var networkLabel: String? = null
    var assessedInputs: AssessmentInputs? = null
    var inputIdentity: (() -> AssessmentInputs)? = null
    var deviceFactsCurrent: ((AssessmentDeviceFacts) -> Boolean)? = null
    fun inputsValid(): Boolean = inputIdentity?.let { provider ->
        assessedInputs?.sameAs(provider()) == true
    } ?: true
    fun factsValid(result: AssessmentResult): Boolean = deviceFactsCurrent?.let { check ->
        result.deviceFacts?.let { runCatching { check(it) }.getOrDefault(false) } == true
    } ?: true
    fun invalidateInputs(context: Context) {
        // Own Apply writes change settings too; its captured final guard handles queued changes.
        if (applying || inputsValid()) return
        cancel(); runError = context.getString(R.string.assessment_inputs_changed)
    }
    var appliedCount by mutableStateOf<Int?>(null)
    var manualRestored by mutableStateOf(false)
}

/** A copy for the test run only; the saved diagnostics never hold these headers. */
private fun LastPlaybackDiagnostics.withHeaders(extra: Map<String, String>): LastPlaybackDiagnostics {
    if (extra.isEmpty()) return this
    val merged = runCatching { org.json.JSONObject(headersJson?.takeIf { it.isNotBlank() } ?: "{}") }
        .getOrElse { org.json.JSONObject() }
    extra.forEach { (name, value) -> merged.put(name, value) }
    return copy(headersJson = merged.toString())
}

@Composable
internal fun rememberDeviceAssessmentState(): DeviceAssessmentState =
    remember { DeviceAssessmentState() }

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun runDeviceAssessment(
    scope: CoroutineScope,
    context: Context,
    state: DeviceAssessmentState,
    settings: PlayerSettings,
    diagnostics: LastPlaybackDiagnostics,
    profileId: Int? = null,
    networkIdentity: (() -> Any?)? = null,
    inputIdentity: (() -> AssessmentInputs)? = null,
    deviceFactsCurrent: ((AssessmentDeviceFacts) -> Boolean)? = null,
    networkLabel: String? = null,
    extraHeaders: Map<String, String> = emptyMap(),
    profileCurrent: (() -> Boolean)? = null,
    deepEvidence: com.nuvio.tv.core.formatcheck.SavedFormatCheck? = null
) {
    if (state.running || state.applying || !state.audioInstallationReady) return
    state.cinemaPreview = null
    state.cinemaNotice = null
    state.networkIdentity = networkIdentity
    state.assessedNetwork = networkIdentity?.invoke()
    if (!state.networkValid()) {
        state.cancel(); state.runError = context.getString(R.string.network_test_route_unavailable); return
    }
    state.assessedInputs = inputIdentity?.let { AssessmentInputs.capture(settings, diagnostics) }
    state.inputIdentity = inputIdentity
    state.deviceFactsCurrent = deviceFactsCurrent
    state.networkLabel = networkLabel
    if (!state.inputsValid()) { state.invalidateInputs(context); return }
    state.assessedProfileId = profileId
    state.profileCurrent = profileCurrent
    state.sourceFields = emptySet()
    val includeSources = state.includeSources
    val route = AssessmentAudioInstallation.routeFingerprint(context)
    val audioInstallation = state.audioInstallation.forRoute(route)
    state.audioInstallation = audioInstallation
    state.assessedAudioRoute = route
    state.passRows = emptyList()
    state.passNotes = emptyMap()
    state.sweepState = ""
    state.runError = null
    state.selectedProfile = null
    state.result = null
    state.applyArmed = false
    state.appliedCount = null
    state.run.start(scope) execute@{ current ->
        try {
            if (!state.inputsValid()) { state.invalidateInputs(context); return@execute }
            if (profileCurrent?.invoke() == false) {
                state.cancel(); state.runError = context.getString(R.string.assessment_profile_changed)
                return@execute
            }
            val sourcePreferences = if (includeSources && profileId != null) {
                assessmentDebridStore(context).settingsForProfile(profileId).first().streamPreferences
            } else null
            if (profileCurrent?.invoke() == false) {
                state.cancel(); state.runError = context.getString(R.string.assessment_profile_changed)
                return@execute
            }
            if (deepEvidence != null && !com.nuvio.tv.core.assessment.AssessmentDeepEvidence.usable(
                    deepEvidence, formatAssessmentFingerprint(context))) {
                state.runError = context.getString(R.string.assessment_deep_stale)
                return@execute
            }
            val outcome = DeviceAssessmentEngine.run(
                context = context,
                activity = context.findActivity(),
                settings = settings,
                diagnostics = diagnostics.withHeaders(extraHeaders),
                onSweepState = { if (current()) state.sweepState = it },
                onSweepPassAdded = { label ->
                    if (current()) state.passRows = state.passRows + (label to null)
                },
                onSweepPassResult = { label, mbps, note -> if (current()) {
                    state.passRows = state.passRows.map { if (it.first == label) label to mbps else it }
                    if (note != null) state.passNotes = state.passNotes + (label to note)
                } },
                sourcePreferences = sourcePreferences,
                audioInstallation = audioInstallation,
                deepEvidence = deepEvidence
            )
            if (current() && deepEvidence != null && !com.nuvio.tv.core.assessment.AssessmentDeepEvidence.usable(
                    deepEvidence, formatAssessmentFingerprint(context))) {
                state.cancel()
                state.runError = context.getString(R.string.assessment_deep_stale)
                return@execute
            }
            if (current() && profileCurrent?.invoke() == false) {
                state.cancel(); state.runError = context.getString(R.string.assessment_profile_changed)
            } else if (current() && !state.networkValid()) { state.invalidateNetwork(context) }
            else if (current() && (!state.inputsValid() || !state.factsValid(outcome))) {
                state.cancel(); state.runError = context.getString(R.string.assessment_inputs_changed)
            } else if (current()) {
                state.result = outcome
                state.selectedProfile = outcome.suggestedProfile
                if (includeSources) state.sourceFields = outcome.sourcePlan?.fields.orEmpty()
            }
        } catch (e: DiagnosticRunCoordinator.Unavailable) {
            if (current()) state.runError = e.displayMessage(context)
        }
    }
}

/** Separate action: does not alter the existing player assessment transaction or its rollback. */
internal fun runCinemaPresetAction(
    scope: CoroutineScope, context: Context, state: DeviceAssessmentState,
    owner: () -> Pair<Int, Long>?, liveSources: () -> DebridStreamPreferences?,
    requested: CinemaQuality? = null, confirm: Boolean = false, revert: Boolean = false
) {
    if (!CINEMA_AUTOMATIC_HOMOLOGATED || state.running || state.applying) return
    val identity = owner() ?: return
    val result = state.result
    val plan = result?.sourcePlan
    val store = dagger.hilt.android.EntryPointAccessors.fromApplication(
        context.applicationContext, AssessmentDataStoreEntryPoint::class.java).cinemaSettingsStore()
    val preview = state.cinemaPreview
    val applied = state.cinemaApplied
    if (revert && applied == null) return
    if (confirm && preview == null) return
    fun assessmentCurrent(): Boolean =
        result != null && plan != null && state.result === result &&
            (!confirm || state.cinemaPreview === preview) &&
            state.assessedProfileId == identity.first && owner() == identity &&
            state.profileCurrent?.invoke() == true && state.networkIdentity != null &&
            state.inputIdentity != null && state.deviceFactsCurrent != null &&
            state.networkValid() && state.inputsValid() && state.factsValid(result) &&
            state.assessedAudioRoute != null &&
            state.assessedAudioRoute == AssessmentAudioInstallation.routeFingerprint(context) &&
            liveSources() == plan.before &&
            (System.currentTimeMillis() - result.timestampMs) in 0L..600_000L
    state.cinemaNotice = null
    state.mutation.start(scope) { current ->
        try {
            if (revert && applied != null) {
                val ok = store.revertAssessedPreset(applied, true) { owner().takeIf { current() } }
                if (current()) {
                    if (ok) state.cinemaApplied = null
                    state.cinemaNotice = context.getString(if (ok) R.string.cinema_preset_reverted else R.string.cinema_preset_stale)
                }
            } else if (!assessmentCurrent() || plan == null ||
                assessmentDebridStore(context).settingsForProfile(identity.first).first().streamPreferences != plan.before) {
                if (current()) { state.cinemaPreview = null; state.cinemaNotice = context.getString(R.string.cinema_preset_stale) }
            } else if (confirm && preview != null) {
                val ok = store.applyAssessedPreset(preview, true, { owner().takeIf { current() } }, ::assessmentCurrent)
                if (current()) {
                    state.cinemaPreview = null
                    if (ok) state.cinemaApplied = preview
                    state.cinemaNotice = context.getString(if (ok) R.string.cinema_preset_applied else R.string.cinema_preset_stale)
                }
            } else if (requested != null) {
                val before = store.preferences(identity.first).first()
                if (current() && assessmentCurrent()) {
                    state.cinemaPreview = CinemaPresetProposal.fromAssessment(identity.first, identity.second, before, plan, requested)
                        ?.takeIf { it.before != it.after }
                    if (state.cinemaPreview == null) state.cinemaNotice = context.getString(R.string.cinema_preset_unavailable)
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (current()) { state.cinemaPreview = null; state.cinemaNotice = context.getString(R.string.cinema_preset_stale) }
        }
    }
}

@Composable
internal fun CinemaAssessmentPresetRows(
    state: DeviceAssessmentState, onPreview: (CinemaQuality) -> Unit,
    onConfirm: () -> Unit, onRevert: () -> Unit
) {
    if (!CINEMA_AUTOMATIC_HOMOLOGATED) return
    val preview = state.cinemaPreview
    val ready = !state.running && !state.applying
    SettingsGroupCard(modifier = Modifier.fillMaxWidth(), title = stringResource(R.string.cinema_preset_title)) {
        if (state.result?.sourcePlan != null) {
            SettingsActionRow(title = stringResource(R.string.cinema_preset_economy),
                subtitle = stringResource(R.string.cinema_preset_economy_sub), enabled = ready,
                onClick = { onPreview(CinemaQuality.ECONOMY) })
            SettingsActionRow(title = stringResource(R.string.cinema_preset_balanced),
                subtitle = stringResource(R.string.cinema_preset_balanced_sub), enabled = ready,
                onClick = { onPreview(CinemaQuality.BALANCED) })
        }
        if (preview != null) {
            SettingsActionRow(title = stringResource(R.string.cinema_preset_confirm),
                subtitle = stringResource(if (preview.after.quality == CinemaQuality.ECONOMY)
                    R.string.cinema_preset_economy_sub else R.string.cinema_preset_balanced_sub),
                enabled = ready, onClick = onConfirm)
            SettingsActionRow(title = stringResource(R.string.action_cancel), subtitle = null, enabled = ready,
                onClick = { state.cinemaPreview = null })
        }
        if (state.cinemaApplied != null) SettingsActionRow(title = stringResource(R.string.cinema_preset_revert),
            subtitle = stringResource(R.string.cinema_preset_revert_sub), enabled = ready, onClick = onRevert)
        state.cinemaNotice?.let { Text(it, modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall) }
        val assessed = state.result?.takeIf {
            !state.running && state.profileCurrent?.invoke() == true && state.networkValid() &&
                (System.currentTimeMillis() - it.timestampMs) in 0L..600_000L
        }
        val remux = cinemaRemuxReadiness(assessed?.sourcePlan, assessed?.stabilityAssessment,
            assessed?.audioTransportEvidence)
        val message = when (remux) {
            CinemaRemuxReadiness.NO_ASSESSMENT -> R.string.cinema_remux_readiness_no_assessment
            CinemaRemuxReadiness.RESOLUTION_NOT_PROVEN -> R.string.cinema_remux_readiness_resolution
            CinemaRemuxReadiness.FILTER_BLOCKED -> R.string.cinema_remux_readiness_filter
            CinemaRemuxReadiness.NETWORK_UNMEASURED -> R.string.cinema_remux_readiness_unmeasured
            CinemaRemuxReadiness.NETWORK_LIMITED -> R.string.cinema_remux_readiness_network
            CinemaRemuxReadiness.AUDIO_NOT_DETECTED -> R.string.cinema_remux_readiness_audio
            CinemaRemuxReadiness.CANDIDATE -> R.string.cinema_remux_readiness_candidate
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(if (remux == CinemaRemuxReadiness.CANDIDATE)
                R.string.cinema_remux_candidate_title else R.string.cinema_remux_evidence_title),
                color = if (remux == CinemaRemuxReadiness.CANDIDATE) Color(0xFF83DFA2) else Color(0xFFF3E5AB),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(stringResource(message), color = NuvioTheme.colors.TextSecondary,
                style = MaterialTheme.typography.bodyMedium)
            assessed?.measuredBaselineMbps?.takeIf { it.isFinite() && it > 0.0 }?.let { speed ->
                Text(stringResource(R.string.cinema_remux_measured_speed, speed),
                    color = NuvioTheme.colors.TextSecondary, style = MaterialTheme.typography.labelMedium)
            }
            if (remux == CinemaRemuxReadiness.CANDIDATE) Text(
                stringResource(R.string.cinema_remux_candidate_limit),
                color = NuvioTheme.colors.TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

internal fun runApplyAssessment(
    scope: CoroutineScope,
    context: Context,
    state: DeviceAssessmentState,
    dataStore: com.nuvio.tv.data.local.PlayerSettingsDataStore = assessmentDataStore(context)
) {
    val res = state.result ?: return
    if (state.applying || state.running) return
    if (!state.networkValid()) { state.invalidateNetwork(context); return }
    if (!state.inputsValid() || !state.factsValid(res)) {
        state.cancel(); state.runError = context.getString(R.string.assessment_inputs_changed); return
    }
    val profileId = state.assessedProfileId
    val scopeCurrent = state.profileCurrent
    if (profileId == null || profileId != dataStore.activeProfileId || scopeCurrent?.invoke() == false) {
        state.appliedCount = null
        state.applyArmed = false
        state.runError = context.getString(R.string.assessment_profile_changed)
        return
    }
    val observedNetwork = state.assessedNetwork
    val networkIdentity = state.networkIdentity
    fun networkCurrent() = networkIdentity == null || (observedNetwork != null && observedNetwork == networkIdentity())
    // Retain guards independently of mutable UI state/cancellation.
    val observedInputs = state.assessedInputs
    val inputIdentity = state.inputIdentity
    val factsCheck = state.deviceFactsCurrent
    val observedFacts = if (factsCheck != null) res.deviceFacts else null
    fun inputsCurrent() = inputIdentity == null || (observedInputs != null && observedInputs.sameAs(inputIdentity()))
    val observedAudioRoute = state.assessedAudioRoute
    fun factsCurrent() = (factsCheck == null || (observedFacts != null && runCatching { factsCheck(observedFacts) }.getOrDefault(false))) &&
        (observedAudioRoute == null || observedAudioRoute == AssessmentAudioInstallation.routeFingerprint(context))
    fun ownerCurrent() = profileId == dataStore.activeProfileId && scopeCurrent?.invoke() != false
    fun stillCurrent() = ownerCurrent() && networkCurrent() && inputsCurrent() && factsCurrent()
    val sourcePlan = if (state.includeSources) {
        res.sourcePlan?.select(state.sourceFields)?.takeIf { it.fields.isNotEmpty() }
    } else null
    val selectedProfile = res.profiles.firstOrNull { it.kind == state.selectedProfile }
    state.runError = null
    state.appliedCount = null
    state.manualRestored = false
    state.applyArmed = false
    state.mutation.start(scope) { current ->
        try {
            // Recheck after dispatch: queued Apply must not start after a profile switch.
            if (!networkCurrent()) {
                state.invalidateNetwork(context)
                state.runError = context.getString(R.string.network_test_network_changed)
            } else if (!ownerCurrent()) {
                state.runError = context.getString(R.string.assessment_profile_changed)
            } else if (!inputsCurrent() || !factsCurrent()) {
                state.cancel(); state.runError = context.getString(R.string.assessment_inputs_changed)
            } else {
                val outcome = if (sourcePlan != null) DeviceAssessmentApplier.applyWithSources(
                    dataStore, assessmentDebridStore(context), res.applyPlan, sourcePlan, selectedProfile,
                    res.header.safeLimitMb, profileId, observedInputs, ::stillCurrent
                )
                else if (observedInputs != null) DeviceAssessmentApplier.applyValidated(
                    dataStore, res.applyPlan, selectedProfile, res.header.safeLimitMb, profileId, observedInputs, ::stillCurrent)
                else if (networkIdentity != null) DeviceAssessmentApplier.applyIfCurrent(
                    dataStore, res.applyPlan, selectedProfile, res.header.safeLimitMb, profileId, ::stillCurrent)
                else DeviceAssessmentApplier.apply(dataStore, res.applyPlan,
                    selectedProfile, res.header.safeLimitMb, profileId)
                if (current() && networkCurrent() && ownerCurrent()) {
                    state.appliedCount = outcome.writtenCount
                    if (observedInputs != null) {
                        state.result = null; state.selectedProfile = null; state.assessedInputs = null
                        state.inputIdentity = null; state.deviceFactsCurrent = null
                        state.passRows = emptyList(); state.passNotes = emptyMap(); state.sweepState = ""
                    }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: DeviceAssessmentApplier.StaleAssessment) {
            if (current()) {
                val message = when {
                    !ownerCurrent() -> R.string.assessment_profile_changed
                    !networkCurrent() -> R.string.network_test_network_changed
                    else -> R.string.assessment_inputs_changed
                }
                state.cancel(); state.runError = context.getString(message)
            }
        } catch (_: Exception) {
            if (current()) state.runError = context.getString(R.string.assessment_update_failed)
        } finally {
            state.applyArmed = false
        }
    }
}

internal fun runRevertAssessment(
    scope: CoroutineScope,
    context: Context,
    state: DeviceAssessmentState,
    dataStore: com.nuvio.tv.data.local.PlayerSettingsDataStore = assessmentDataStore(context),
    sourceStore: DebridSettingsDataStore? = null,
    profileCurrent: (() -> Boolean)? = null
) {
    if (state.applying || state.running) return
    val profileId = dataStore.activeProfileId
    fun ownerCurrent() = profileId == dataStore.activeProfileId && profileCurrent?.invoke() != false
    state.runError = null
    state.appliedCount = null
    state.manualRestored = false
    state.applyArmed = false
    state.mutation.start(scope) { current ->
        try {
            if (!ownerCurrent()) {
                state.runError = context.getString(R.string.assessment_profile_changed)
            } else {
                val restored = if (sourceStore == null) DeviceAssessmentApplier.revert(dataStore, profileId)
                else DeviceAssessmentApplier.revertWithSources(dataStore, sourceStore, profileId, ::ownerCurrent)
                if (current()) {
                    if (restored) {
                        state.appliedCount = null
                        state.selectedProfile = null
                        state.applyArmed = false
                        state.result = null
                        state.manualRestored = true
                    } else {
                        state.runError = context.getString(R.string.assessment_restore_manual_unavailable)
                    }
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (current()) state.runError = context.getString(R.string.assessment_update_failed)
        } finally {
            state.applyArmed = false
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun LazyListScope.deviceAssessmentItems(
    state: DeviceAssessmentState,
    diagnostics: LastPlaybackDiagnostics,
    onRun: () -> Unit,
    onCancel: () -> Unit,
    onApply: () -> Unit,
    onRevert: () -> Unit,
    onAudioInstallationChanged: (AssessmentAudioInstallation) -> Unit = {},
    onIncludeSourcesChanged: (Boolean) -> Unit = {},
    onDeepRun: (com.nuvio.tv.core.formatcheck.SavedFormatCheck) -> Unit = {}
) {
    item(key = "signature_quick_calibration") { SignatureCalibrationSettingsRow(!state.running && !state.applying) }
    item(key = "format_check") { FormatCheckAssessmentRow() }
    item(key = "assessment_deep") {
        val context = LocalContext.current
        val saved by remember(context) { com.nuvio.tv.core.formatcheck.FormatCheckStore.results(context) }
            .collectAsState(initial = null)
        val deepCompleted by com.nuvio.tv.core.formatcheck.FormatCheckSession.deepCompletedEvidence.collectAsState()
        var currentFingerprint by remember(context) { mutableStateOf<String?>(null) }
        var currentRouteKey by remember(context) { mutableStateOf<String?>(null) }
        LaunchedEffect(context, state.audioInstallation, state.audioInstallationReady) {
            currentFingerprint = formatAssessmentFingerprint(context)
            currentRouteKey = com.nuvio.tv.ui.screens.player.AudioOutputRouteDetector.detect(context)?.key
        }
        val full = saved?.takeIf {
            com.nuvio.tv.core.formatcheck.FormatCheckSession.isCompleteFor(it, currentFingerprint, currentRouteKey)
        }
        LaunchedEffect(deepCompleted, state.running, state.applying, state.audioInstallationReady) {
            if (deepCompleted != null && !state.running && !state.applying && state.audioInstallationReady) {
                val fp = formatAssessmentFingerprint(context)
                val route = com.nuvio.tv.ui.screens.player.AudioOutputRouteDetector.detect(context)?.key
                currentFingerprint = fp
                currentRouteKey = route
                val candidate = com.nuvio.tv.core.formatcheck.FormatCheckSession.consumeDeepCompletedEvidence()
                if (com.nuvio.tv.core.formatcheck.FormatCheckSession.isCompleteFor(candidate, fp, route)) {
                    onDeepRun(requireNotNull(candidate))
                }
            }
        }
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionRow(
                title = stringResource(R.string.assessment_deep_title),
                subtitle = stringResource(R.string.assessment_deep_subtitle),
                enabled = !state.running && !state.applying && state.audioInstallationReady,
                onClick = {
                    if (full == null) com.nuvio.tv.core.formatcheck.FormatCheckSession.requestOpenForDeepAssessment()
                    else onDeepRun(full)
                }
            )
        }
    }
    item(key = "assessment_include_sources") {
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsToggleRow(
                title = stringResource(R.string.assessment_include_sources),
                subtitle = stringResource(R.string.assessment_include_sources_sub),
                checked = state.includeSources,
                enabled = !state.running && !state.applying && state.audioInstallationReady,
                onToggle = {
                    state.cancel()
                    state.includeSources = !state.includeSources
                    onIncludeSourcesChanged(state.includeSources)
                }
            )
        }
    }
    item(key = "assessment_audio_topology") {
        val context = LocalContext.current
        AssessmentAudioInstallationRows(state.audioInstallation,
            !state.running && !state.applying && state.audioInstallationReady) { value, explicitTopology ->
            val route = AssessmentAudioInstallation.routeFingerprint(context)
            val current = state.audioInstallation
            val next = if (route != current.routeFingerprint) {
                AssessmentAudioInstallation(routeFingerprint = route,
                    topology = if (explicitTopology) value.topology else AssessmentAudioTopology.UNKNOWN)
            } else value.copy(routeFingerprint = route)
            state.cancel()
            state.audioInstallation = next
            onAudioInstallationChanged(next)
        }
    }
    item(key = "assessment_run") {
        val hasStream = !diagnostics.streamUrl.isNullOrBlank()
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionRow(
                // The three-line subtitle crowds the CLASSIC pill's curved corner;
                // match the screen's own 12 dp results-card shape instead.
                shape = assessmentCardShape(),
                title = stringResource(
                    if (state.running) R.string.action_cancel else R.string.assessment_run_title
                ),
                subtitle = if (state.running) {
                    null
                } else {
                    stringResource(
                        if (hasStream) R.string.assessment_run_subtitle else R.string.assessment_no_stream
                    ) + if (hasStream) "\n" + stringResource(R.string.diagnostic_comparison_limits) else ""
                },
                value = if (state.running && state.sweepState.isNotBlank()) state.sweepState else null,
                enabled = state.running || (!state.applying && state.audioInstallationReady),
                onClick = if (state.running) onCancel else onRun
            )
        }
    }

    if (state.passRows.isNotEmpty()) {
        item(key = "assessment_passes") {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(NuvioTheme.spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
                ) {
                    state.passRows.forEach { (label, speed) ->
                        AssessmentPassRow(
                            label = label,
                            speed = speed,
                            note = state.passNotes[label],
                            isRunning = state.running && state.sweepState == label &&
                                speed == null && state.passNotes[label] == null
                        )
                    }
                }
            }
        }
    }

    state.runError?.let { error ->
        item(key = "assessment_run_error") {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                Text(text = error, style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.Error, modifier = Modifier.padding(NuvioTheme.spacing.sm))
            }
        }
    }
    val res = state.result
    if (res == null) {
        assessmentMutationItems(state, onApply, onRevert)
        return
    }

    item(key = "assessment_summary") {
        SettingsGroupCard(
            modifier = Modifier.fillMaxWidth(),
            title = stringResource(R.string.assessment_summary_title)
        ) {
            Column(
                modifier = Modifier.padding(NuvioTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
            ) {
                AssessmentPlaybackNetworkSummary(res.measuredBaselineMbps)
                val action = when {
                    res.measuredBaselineMbps == null -> R.string.assessment_summary_measure
                    res.measuredBaselineMbps < 120.0 -> R.string.assessment_summary_check_network
                    res.applyPlan.touchedCount > 0 -> R.string.assessment_summary_review
                    else -> R.string.assessment_summary_keep
                }
                Text(
                    text = stringResource(action),
                    style = MaterialTheme.typography.bodyMedium,
                    color = NuvioTheme.colors.TextPrimary
                )
            }
        }
    }

    res.errorText?.let { err ->
        item(key = "assessment_error") {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.assessment_error_prefix, err),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.Error,
                    modifier = Modifier.padding(NuvioTheme.spacing.sm)
                )
            }
        }
    }

    item(key = "assessment_facts") {
        SettingsGroupCard(
            modifier = Modifier.fillMaxWidth(),
            title = stringResource(R.string.assessment_header_title)
        ) {
            // Focusable shell, so DPAD brings the facts block fully into view
            // instead of leaving it straddling the viewport between focus stops.
            AssessmentFocusCard {
            Column(
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
            ) {
                AssessmentFactRow(
                    label = stringResource(R.string.assessment_header_device),
                    value = stringResource(
                        R.string.assessment_header_device_auto,
                        res.header.deviceRamLabel,
                        res.header.autoBufferMb,
                        res.header.warningLimitMb
                    )
                )
                AssessmentFactRow(
                    label = stringResource(R.string.assessment_header_display),
                    value = res.header.displaySummary
                        ?: stringResource(R.string.assessment_header_display_unknown)
                )
                AssessmentFactRow(
                    label = stringResource(R.string.assessment_header_stream),
                    value = res.header.streamLabel
                        ?: stringResource(R.string.assessment_header_stream_none),
                    valueMaxLines = 2
                )
                res.header.streamBitrateMbps?.let { mbps ->
                    AssessmentFactRow(
                        label = stringResource(when (res.header.bitrateScope) {
                            AssessmentBitrateScope.VIDEO_TRACK -> R.string.assessment_bitrate_video
                            AssessmentBitrateScope.FILE_AVERAGE -> R.string.assessment_bitrate_file
                            AssessmentBitrateScope.UNKNOWN -> R.string.assessment_header_bitrate
                        }),
                        value = "%.1f Mbps".format(mbps)
                    )
                }
                AssessmentFactRow(
                    label = stringResource(R.string.assessment_test_observed),
                    value = res.timestampMs.takeIf { it > 0 }?.let {
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                            .format(java.util.Date(it))
                    } ?: stringResource(R.string.assessment_observation_unknown)
                )
                state.networkLabel?.let { label ->
                    AssessmentFactRow(label = stringResource(R.string.assessment_network_observed), value = label, valueMaxLines = 2)
                }
                AssessmentFactRow(
                    label = stringResource(R.string.assessment_source_observed),
                    value = res.header.sourceObservedAtMs.takeIf { it > 0 }?.let {
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                            .format(java.util.Date(it))
                    } ?: stringResource(R.string.assessment_observation_unknown)
                )
                Text(text = stringResource(R.string.assessment_measurement_scope), style = MaterialTheme.typography.bodySmall)
                val hdrBits = listOfNotNull(res.header.streamDvProfile, res.header.streamHdrType)
                if (hdrBits.isNotEmpty()) {
                    AssessmentFactRow(
                        label = stringResource(R.string.assessment_header_hdr),
                        value = hdrBits.joinToString(" \u00b7 ")
                    )
                }
            }
            }
        }
    }

    item(key = "assessment_sec_measured") {
        AssessmentSectionLabel(stringResource(R.string.assessment_section_measured))
    }
    item(key = "assessment_measured") {
        val measured = res.items.filter { it.tier == AssessmentTier.MEASURED }
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            if (res.sweepRan && measured.isNotEmpty()) {
                measured.forEach { AssessmentItemRow(it) }
                res.sweepVerdictText?.let { verdict ->
                    Text(
                        text = verdict,
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.colors.TextSecondary,
                        modifier = Modifier.padding(
                            horizontal = NuvioTheme.spacing.sm,
                            vertical = NuvioTheme.spacing.xs
                        )
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.assessment_measured_skipped),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary,
                    modifier = Modifier.padding(NuvioTheme.spacing.sm)
                )
            }
        }
    }

    item(key = "assessment_sec_calculated") {
        AssessmentSectionLabel(stringResource(R.string.assessment_section_calculated))
    }
    res.items.filter { it.tier == AssessmentTier.CALCULATED }.forEach { calcItem ->
        item(key = "assessment_calc_${calcItem.key}") {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                AssessmentItemRow(calcItem)
            }
        }
    }

    item(key = "assessment_sec_priority") {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
        ) {
            AssessmentSectionLabel(stringResource(R.string.assessment_section_priority))
            SettingsHelpButton(R.string.assessment_section_priority, R.string.dan_help_buffer_profiles)
        }
    }
    item(key = "assessment_priority") {
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            val recommendation = when (res.suggestedProfile) {
                ProfileKind.STALL_RESISTANT -> R.string.dan_buffer_variable
                ProfileKind.BALANCED, ProfileKind.FAST_START -> R.string.dan_buffer_stable
                null -> R.string.dan_buffer_no_measurement
            }
            Text(
                text = stringResource(recommendation),
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.colors.TextPrimary,
                modifier = Modifier.padding(NuvioTheme.spacing.md)
            )
            res.profiles.forEach { profile ->
                val values = if (profile.minCappedFromMs != null) {
                    stringResource(
                        R.string.assessment_profile_values_capped,
                        profile.initialBufferMs / 1000,
                        profile.rebufferMs / 1000,
                        profile.minBufferMs / 1000,
                        profile.minCappedFromMs / 1000
                    )
                } else {
                    stringResource(
                        R.string.assessment_profile_values,
                        profile.initialBufferMs / 1000,
                        profile.rebufferMs / 1000,
                        profile.minBufferMs / 1000
                    )
                }
                val suggested = res.suggestedProfile == profile.kind
                if (suggested) Text(stringResource(R.string.assessment_profile_suggested_tag),
                    color = Color(0xFFD4AF37), style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                SettingsToggleRow(
                    title = if (suggested) {
                        profile.title + " \u00b7 " + stringResource(R.string.assessment_profile_suggested_tag)
                    } else {
                        profile.title
                    },
                    subtitle = profile.subtitle + "\n" + values,
                    expandSubtitleOnFocus = true,
                    titleTrailingIcon = if (suggested) Icons.Default.CheckCircle else null,
                    titleTrailingIconTint = Color(0xFFD4AF37),
                    checked = state.selectedProfile == profile.kind,
                    onToggle = {
                        state.selectedProfile =
                            if (state.selectedProfile == profile.kind) null else profile.kind
                    }
                )
            }
            run {
                val measured = res.stabilityAssessment?.stabilityMeasured ?: (res.stabilityPassCount >= 2)
                val cov = res.stabilityCoV?.takeIf { measured }
                Text(
                    text = if (cov != null) {
                        stringResource(
                            R.string.assessment_stability_line,
                            "%.2f".format(cov),
                            res.stabilityPassCount
                        )
                    } else {
                        stringResource(
                            R.string.assessment_stability_insufficient,
                            res.stabilityPassCount
                        )
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = NuvioTheme.colors.TextSecondary.copy(alpha = 0.6f),
                    modifier = Modifier.padding(
                        horizontal = NuvioTheme.spacing.sm,
                        vertical = NuvioTheme.spacing.xs
                    )
                )
            }
        }
    }

    if (res.applyPlan.audioPreset != null) {
        item(key = "assessment_pcm_recommendation") {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(stringResource(R.string.assessment_audio_pcm_title), color = Color(0xFFD4AF37),
                        style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.assessment_audio_pcm_sub), color = NuvioTheme.colors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    res.sourcePlan?.let { plan ->
        item(key = "assessment_sources_review") {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth(), title = stringResource(R.string.assessment_sources_review)) {
                AssessmentSourceField.entries.filter { it.ordinal < 4 || it in plan.fields }.forEach { field ->
                    val title = when (field) {
                        AssessmentSourceField.RESOLUTION -> R.string.assessment_sources_resolution
                        AssessmentSourceField.VIDEO_FORMAT -> R.string.assessment_sources_video_format
                        AssessmentSourceField.VIDEO_CODEC -> R.string.assessment_sources_video_codec
                        AssessmentSourceField.AUDIO_FORMAT -> R.string.assessment_sources_audio_format
                        AssessmentSourceField.RESOLUTION_LIMIT -> R.string.signature_calibration_resolution
                        AssessmentSourceField.QUALITY -> R.string.signature_calibration_quality
                        AssessmentSourceField.CACHE -> R.string.signature_calibration_cache
                    }
                    if (field !in plan.fields) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(stringResource(title), style = MaterialTheme.typography.bodyMedium,
                                color = NuvioTheme.colors.TextPrimary)
                            Text(plan.currentLabels(field).joinToString(", "),
                                style = MaterialTheme.typography.bodySmall,
                                color = NuvioTheme.colors.TextSecondary)
                            val evaluated = field in plan.evaluatedFields
                            Text(
                                stringResource(if (evaluated) R.string.assessment_already_set
                                    else R.string.assessment_source_not_evaluated),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (evaluated) NuvioTheme.colors.Success else NuvioTheme.colors.TextSecondary
                            )
                        }
                    } else SettingsToggleRow(
                        title = stringResource(title),
                        subtitle = stringResource(
                            R.string.assessment_sources_order,
                            plan.currentLabels(field).joinToString(", "),
                            plan.recommendedLabels(field).joinToString(", ")
                        ),
                        expandSubtitleOnFocus = true,
                        checked = field in state.sourceFields,
                        enabled = !state.applying,
                        onToggle = {
                            state.applyArmed = false
                            state.sourceFields = if (field in state.sourceFields) state.sourceFields - field
                                else state.sourceFields + field
                        }
                    )
                }
            }
        }
    }

    item(key = "assessment_sec_verify") {
        AssessmentSectionLabel(stringResource(R.string.assessment_section_verify))
    }
    res.items.filter { it.tier == AssessmentTier.VERIFY }.forEach { verifyItem ->
        item(key = "assessment_verify_${verifyItem.key}") {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                AssessmentItemRow(verifyItem)
            }
        }
    }

    assessmentMutationItems(state, onApply, onRevert)

    item(key = "assessment_footer") {
        Text(
            text = stringResource(R.string.assessment_footer),
            style = MaterialTheme.typography.labelSmall,
            color = NuvioTheme.colors.TextSecondary.copy(alpha = 0.6f)
        )
    }
}

/** Rollback stays reachable after result invalidation and when reopening settings. */
private fun LazyListScope.assessmentMutationItems(
    state: DeviceAssessmentState, onApply: () -> Unit, onRevert: () -> Unit
) {
    item(key = "assessment_apply") {
        val context = LocalContext.current
        val dataStore = remember { assessmentDataStore(context) }
        val snapshotJson by dataStore.assessmentRevertSnapshot.collectAsStateWithLifecycle(
            initialValue = null
        )
        val ciAuraActive by dataStore.ciAuraActive.collectAsStateWithLifecycle(
            initialValue = false
        )
        val hasValidManualSnapshot = remember(snapshotJson) {
            DeviceAssessmentApplier.hasValidManualSnapshot(snapshotJson)
        }
        val res = state.result
        if (res != null || hasValidManualSnapshot || ciAuraActive || state.appliedCount != null || state.manualRestored) {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                if (ciAuraActive && hasValidManualSnapshot) {
                    Text(
                        text = stringResource(R.string.assessment_ci_aura_active_tag),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFD4AF37),
                        modifier = Modifier.padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs)
                    )
                }
                if (state.manualRestored && !hasValidManualSnapshot && !ciAuraActive) {
                    Text(
                        text = stringResource(R.string.assessment_restore_manual_done),
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.colors.Success,
                        modifier = Modifier.padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs)
                    )
                }
                if (res == null) state.appliedCount?.let {
                    Text(text = stringResource(R.string.assessment_apply_done_sub, it), style = MaterialTheme.typography.bodySmall)
                }
                if (res != null) {
                    val previewCount = res.applyPlan.touchedCount + state.sourceFields.size +
                        (if (state.selectedProfile != null) 3 else 0)
                    SettingsActionRow(
                        title = stringResource(
                            if (state.applying) R.string.assessment_apply_applying
                            else R.string.assessment_apply_title
                        ),
                        subtitle = when {
                            state.appliedCount != null -> stringResource(
                                R.string.assessment_apply_done_sub, state.appliedCount ?: 0
                            )
                            state.applyArmed -> stringResource(
                                R.string.assessment_apply_confirm_sub, previewCount
                            )
                            else -> stringResource(R.string.assessment_apply_arm_sub)
                        },
                        enabled = !state.applying && previewCount > 0,
                        onClick = {
                            if (state.applyArmed) onApply() else state.applyArmed = true
                        }
                    )
                }
                if (hasValidManualSnapshot) {
                    SettingsActionRow(
                        title = stringResource(R.string.assessment_restore_manual_title),
                        subtitle = stringResource(R.string.assessment_restore_manual_sub),
                        enabled = !state.applying,
                        onClick = onRevert
                    )
                }
            }
        }
    }
}

/** Focusable read-only recommendation row: title + recommended value, grounds, current. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun AssessmentItemRow(item: AssessmentItem) {
    var isFocused by remember { mutableStateOf(false) }
    val zen = isFlatSettingsStyle()
    val footer = assessmentRowFooter(
        item,
        stringResource(R.string.assessment_value_your_call),
        stringResource(R.string.assessment_value_leave_as_is)
    )
    val valueColor = when (item.memoryStatus) {
        com.nuvio.tv.ui.screens.settings.MemoryUsageStatus.DANGER -> NuvioTheme.colors.Error
        com.nuvio.tv.ui.screens.settings.MemoryUsageStatus.WARNING ->
            NuvioTheme.colors.Error.copy(alpha = 0.75f)
        else -> NuvioTheme.colors.TextPrimary
    }
    Card(
        onClick = {},
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused },
        colors = CardDefaults.colors(
            containerColor = if (zen) androidx.compose.ui.graphics.Color.Transparent
            else NuvioTheme.colors.Background,
            focusedContainerColor = if (zen) settingsFocusFillColor()
            else NuvioTheme.colors.Background
        ),
        border = if (zen) {
            CardDefaults.border(border = Border.None, focusedBorder = Border.None)
        } else {
            CardDefaults.border(
                focusedBorder = Border(
                    border = BorderStroke(NuvioTheme.spacing.xxs, Color.White),
                    shape = assessmentCardShape()
                )
            )
        },
        shape = CardDefaults.shape(assessmentCardShape()),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = NuvioTheme.spacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(NuvioTheme.spacing.md))
                Text(
                    text = if (item.changeNeeded) {
                        suggestedValueText(
                            stringResource(R.string.assessment_suggested, item.recommendedValue),
                            item.recommendedValue,
                            NuvioTheme.colors.TextSecondary
                        )
                    } else {
                        AnnotatedString(item.recommendedValue)
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = valueColor
                )
            }
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xxs))
            Text(
                text = item.grounds,
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextSecondary,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis
            )
            if (footer == AssessmentRowFooter.CURRENTLY) {
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.xxs))
                Text(
                    text = stringResource(R.string.assessment_currently, item.currentValue.orEmpty()),
                    style = MaterialTheme.typography.labelSmall,
                    color = NuvioTheme.colors.TextTertiary
                )
            } else if (footer == AssessmentRowFooter.ALREADY_SET) {
                // Endorsement marker: the row asserts a concrete value and the
                // device already holds it. "No change" stays reserved for rows
                // where the assessment declines to recommend at all.
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.xxs))
                Text(
                    text = stringResource(R.string.assessment_already_set),
                    style = MaterialTheme.typography.labelSmall,
                    color = NuvioTheme.colors.Success
                )
            }
        }
    }
}

internal enum class AssessmentRowFooter { CURRENTLY, ALREADY_SET, NONE }

/** "Currently" under a suggested change, a tick when the setting already matches, nothing for advice-only rows. */
internal fun assessmentRowFooter(item: AssessmentItem, yourCall: String, leaveAsIs: String): AssessmentRowFooter = when {
    item.currentValue.isNullOrBlank() -> AssessmentRowFooter.NONE
    item.changeNeeded -> AssessmentRowFooter.CURRENTLY
    item.recommendedValue != yourCall && item.recommendedValue != leaveAsIs -> AssessmentRowFooter.ALREADY_SET
    else -> AssessmentRowFooter.NONE
}

/** The "Suggested:" wording in a quieter colour and regular weight, the value itself as before. */
internal fun suggestedValueText(formatted: String, value: String, labelColor: Color): AnnotatedString {
    val start = formatted.indexOf(value)
    if (start < 0) return AnnotatedString(formatted)
    val label = SpanStyle(color = labelColor, fontWeight = FontWeight.Normal)
    return buildAnnotatedString {
        append(formatted)
        if (start > 0) addStyle(label, 0, start)
        if (start + value.length < formatted.length) addStyle(label, start + value.length, formatted.length)
    }
}

@Composable
private fun AssessmentFocusCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val zen = isFlatSettingsStyle()
    Card(
        onClick = {},
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.colors(
            containerColor = if (zen) androidx.compose.ui.graphics.Color.Transparent
            else NuvioTheme.colors.Background,
            focusedContainerColor = if (zen) settingsFocusFillColor()
            else NuvioTheme.colors.Background
        ),
        border = if (zen) {
            CardDefaults.border(border = Border.None, focusedBorder = Border.None)
        } else {
            CardDefaults.border(
                focusedBorder = Border(
                    border = BorderStroke(NuvioTheme.spacing.xxs, Color.White),
                    shape = assessmentCardShape()
                )
            )
        },
        shape = CardDefaults.shape(assessmentCardShape()),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = NuvioTheme.spacing.sm),
            content = content
        )
    }
}

@Composable
private fun AssessmentFactRow(label: String, value: String, valueMaxLines: Int = 1) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = NuvioTheme.colors.TextSecondary
        )
        Spacer(modifier = Modifier.width(NuvioTheme.spacing.md))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = NuvioTheme.colors.TextPrimary,
            maxLines = valueMaxLines,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun AssessmentSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = NuvioTheme.colors.TextTertiary,
        modifier = Modifier.padding(top = NuvioTheme.spacing.xs)
    )
}

@Composable
private fun AssessmentPassRow(
    label: String,
    speed: Double?,
    note: StreamSweepEngine.PassNote? = null,
    isRunning: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.colors.TextSecondary
            )
            note?.detail?.let { detail ->
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextTertiary
                )
            }
        }
        Text(
            text = when {
                isRunning -> stringResource(R.string.stream_test_btn_running)
                speed != null -> "%.1f Mbps".format(speed)
                note != null -> note.state
                else -> "---"
            },
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (speed != null && !isRunning) {
                NuvioTheme.colors.TextPrimary
            } else {
                NuvioTheme.colors.TextTertiary
            }
        )
    }
}

internal fun assessmentFactsCurrent(context: Context, settings: PlayerSettings, assessed: AssessmentDeviceFacts): Boolean =
    runCatching {
        assessed.sameAs(AssessmentDeviceFacts.capture(
            context, context.findActivity(), settings, includeSourceCapabilities = assessed.sourceCapabilities != null
        ))
    }.getOrDefault(false)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun FormatCheckAssessmentRow() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val saved by remember { com.nuvio.tv.core.formatcheck.FormatCheckStore.results(context) }
        .collectAsState(initial = null)
    val verdicts = saved?.results?.map { it.verdict }.orEmpty()
    SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
        SettingsActionRow(
            shape = assessmentCardShape(),
            title = stringResource(R.string.format_check_title),
            subtitle = stringResource(R.string.format_check_row_subtitle),
            value = if (verdicts.isEmpty()) null else stringResource(
                R.string.format_check_summary,
                verdicts.count(com.nuvio.tv.core.formatcheck.FormatCheckVerdicts::isFine),
                verdicts.count(com.nuvio.tv.core.formatcheck.FormatCheckVerdicts::isCatch),
                verdicts.count { it == com.nuvio.tv.core.formatcheck.FormatVerdict.FAILED }
            ),
            onClick = { com.nuvio.tv.core.formatcheck.FormatCheckSession.requestOpen() }
        )
    }
}
