package com.nuvio.tv.ui.screens.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import androidx.tv.material3.MaterialTheme
import com.nuvio.tv.core.assessment.*
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.ui.components.NuvioDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalSignatureHomeVisible = staticCompositionLocalOf<MutableState<Boolean>?> { null }

@Composable
internal fun SignatureCalibrationHomeSignal(contentShown: Boolean) {
    val signal = LocalSignatureHomeVisible.current ?: return
    val lifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val visible = contentShown && lifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    LaunchedEffect(signal, visible) { signal.value = visible }
    DisposableEffect(signal) { onDispose { signal.value = false } }
}

private tailrec fun Context.calibrationActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.calibrationActivity()
    else -> null
}

private fun SignatureQuality.label(): String = when (this) {
    SignatureQuality.BASIC -> "Essencial · 720p"
    SignatureQuality.ESSENTIAL -> "Essencial · 1080p"
    SignatureQuality.CINEMA -> "Cinema 4K · WEB-DL"
    SignatureQuality.ULTRA -> "Cinema Ultra · Remux"
}

/** Home first, once per profile entry; the only automatic work on subsequent starts is a read-only comparison. */
@Composable
internal fun SignatureCalibrationHome(profileManager: ProfileManager, canShow: Boolean) {
    SignatureCalibrationHost(profileManager, canShow, explicit = false)
}

@Composable
internal fun SignatureCalibrationSettingsRow(enabled: Boolean) {
    val context = LocalContext.current
    val manager = remember(context) {
        dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext,
            com.nuvio.tv.ui.screens.ordemcerta.OcProfileRouteEntryPoint::class.java).profileManager()
    }
    var open by remember { mutableStateOf(false) }
    SettingsActionRow(title = "Calibração rápida de reprodução",
        subtitle = "Configure fontes, cache e buffer conforme seu aparelho. Sem precisar assistir primeiro.",
        enabled = enabled && !open, onClick = { open = true })
    if (open) SignatureCalibrationHost(manager, enabled, explicit = true, onClosed = { open = false })
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun SignatureCalibrationHost(profileManager: ProfileManager, canShow: Boolean, explicit: Boolean,
    onClosed: () -> Unit = {}) {
    val context = LocalContext.current
    val activity = context.calibrationActivity() ?: return
    // Freeze owner identity in each effect closure. Delegated State reads could follow a
    // different profile after suspension, defeating the stale-owner guard.
    val id = profileManager.activeProfileId.collectAsState().value
    val revision = profileManager.profileSelectionRevision.collectAsState().value
    val ready by profileManager.activeProfileReady.collectAsState()
    val visible by rememberUpdatedState(canShow)
    val store = remember(context) { assessmentDataStore(context) }
    val debrid = remember(context) { assessmentDebridStore(context) }
    // Local-only metadata. No stream URL, SSID or HDMI identity stored in clear text.
    val local = remember(context) { context.applicationContext.getSharedPreferences("signature_quick_calibration_v1", Context.MODE_PRIVATE) }
    val prefix = "profile_$id:"
    val scope = rememberCoroutineScope()
    var checked by remember(id, revision) { mutableStateOf(false) }
    var environment by remember(id, revision) { mutableStateOf<SignatureEnvironment?>(null) }
    var prompt by remember(id, revision) { mutableStateOf<String?>(null) }
    var preview by remember(id, revision) { mutableStateOf<SignatureQuickPlan?>(null) }
    var hasRevertSnapshot by remember(id, revision) { mutableStateOf(false) }
    var request by remember(id, revision) { mutableIntStateOf(0) }
    var automaticRequest by remember(id, revision) { mutableStateOf(false) }
    var selected by remember(id, revision) { mutableStateOf<SignatureQuality?>(null) }
    var stage by remember(id, revision) { mutableStateOf("") }
    var writing by remember(id, revision) { mutableStateOf(false) }
    var applied by remember(id, revision) { mutableStateOf<SignatureQuality?>(null) }
    fun current() = visible && profileManager.activeProfileReady.value &&
        profileManager.activeProfileId.value == id && profileManager.profileSelectionRevision.value == revision
    fun close() { prompt = null; preview = null; stage = ""; writing = false; request = 0; automaticRequest = false; onClosed() }

    LaunchedEffect(canShow, ready, id, revision) {
        if (!canShow || !ready || checked) return@LaunchedEffect
        // Yield a frame to navigation/Home before reading platform facts.
        withFrameNanos { }
        try {
            val env = withContext(Dispatchers.IO) { signatureEnvironment(activity) }
            if (!current()) return@LaunchedEffect
            environment = env
            val previous = withContext(Dispatchers.IO) { local.getString(prefix + "environment", null) }
            val dismissed = withContext(Dispatchers.IO) { local.getString(prefix + "dismissed", null) }
            checked = true
            if (!explicit && env.key == null) return@LaunchedEffect
            if (!explicit && (previous == env.key || dismissed == env.key)) return@LaunchedEffect
            val (settings, diagnostics) = store.assessmentInputValuesForProfile(id).first()
            val sources = debrid.settingsForProfile(id).first().streamPreferences
            val revertSnap = store.assessmentRevertSnapshotForProfile(id).first()
            hasRevertSnapshot = revertSnap != null
            if (!current()) return@LaunchedEffect
            prompt = when {
                explicit || previous == null -> "Calibrar sua reprodução"
                previous.substringBefore(':') != env.network && previous.substringAfter(':') != env.hdmi -> "Sua rede e o HDMI mudaram"
                previous.substringBefore(':') != env.network -> "Sua conexão mudou"
                else -> "Seu sistema de vídeo ou áudio mudou"
            }
            preview = withContext(Dispatchers.IO) { signatureQuickPlan(activity, settings, sources, env) }
        } catch (c: CancellationException) { throw c }
        catch (_: Exception) { checked = true; if (explicit) prompt = "Não foi possível ler o aparelho" }
    }

    LaunchedEffect(request, canShow, id, revision) {
        if (request == 0 || !canShow || !current()) return@LaunchedEffect
        val generation = request
        val automatic = automaticRequest
        prompt = null; preview = null
        writing = false
        stage = "Identificando hardware, HDMI e rede"
        try {
            val env = withContext(Dispatchers.IO) { signatureEnvironment(activity) }
            val (settings, diagnostics) = store.assessmentInputValuesForProfile(id).first()
            val source = debrid.settingsForProfile(id).first().streamPreferences
            // Auto-apply was queued after the initial read. Check the pristine baseline again
            // before building a plan so a manual adjustment in that interval is never overwritten.
            if (automatic && (diagnostics.timestampMs != 0L ||
                    store.assessmentRevertSnapshotForProfile(id).first() != null ||
                    !AssessmentInputs.capture(PlayerSettings(), diagnostics).matches(settings, diagnostics) ||
                    source != DebridStreamPreferences())) {
                if (current()) prompt = "Calibrar sua reprodução"
                return@LaunchedEffect
            }
            val inputs = AssessmentInputs.capture(settings, diagnostics)
            val plan = withContext(Dispatchers.IO) { signatureQuickPlan(activity, settings, source, env, selected) }
                ?: error("No compatible configuration")
            if (!current() || generation != request) return@LaunchedEffect
            stage = "Aplicando fontes, cache e buffer"
            writing = true
            // Use the same owned, serialized applier as the existing Settings screen.
            // A navigation cancellation may not interrupt a setter sequence halfway through.
            withContext(NonCancellable + Dispatchers.IO) {
                if (!current() || signatureEnvironment(activity).key != env.key) error("Environment changed")
                DeviceAssessmentApplier.applyWithSources(store, debrid, plan.settings, plan.sources,
                    plan.buffer, plan.safeLimitMb, id, inputs, ::current)
                val live = store.playerSettingsForProfile(id).first()
                val liveSources = debrid.settingsForProfile(id).first().streamPreferences
                val cfg = plan.settings
                check(AssessmentSourcePlan(liveSources, plan.sources.recommended).fields.isEmpty())
                check(cfg.bufferEngineEnabled == null || live.bufferEngineEnabled == cfg.bufferEngineEnabled)
                check(cfg.bufferBudgetManaged == null || live.bufferBudgetManaged == cfg.bufferBudgetManaged)
                check(cfg.vodCacheEnabled == null || live.vodCacheEnabled == cfg.vodCacheEnabled)
                check(cfg.vodCacheSizeMode == null || live.vodCacheSizeMode == cfg.vodCacheSizeMode)
                check(cfg.allowLargeTargetBuffer == null || live.allowLargeTargetBuffer == cfg.allowLargeTargetBuffer)
                check(cfg.maxBufferMs == null || live.bufferSettings.maxBufferMs == cfg.maxBufferMs)
                check(cfg.audioPreset == null || AssessmentAudioPreset.capture(live) == cfg.audioPreset)
                plan.buffer?.let { b ->
                    check(live.bufferSettings.minBufferMs == b.minBufferMs)
                    check(live.bufferSettings.bufferForPlaybackMs == b.initialBufferMs)
                    check(live.bufferSettings.bufferForPlaybackAfterRebufferMs == b.rebufferMs)
                }
                if (env.key != null) check(local.edit().putString(prefix + "environment", env.key)
                    .remove(prefix + "dismissed").commit())
            }
            if (current()) {
                hasRevertSnapshot = true
                applied = plan.quality
                stage = "Tudo pronto para o cinema"
                delay(850) // A brief completion acknowledgement, Home is already loaded.
            }
        } catch (c: CancellationException) { throw c }
        catch (_: Exception) { if (current()) prompt = "Calibração não confirmada. Confira os ajustes." }
        finally { stage = ""; writing = false; applied = null; request = 0; automaticRequest = false; if (prompt == null) onClosed() }
    }

    if (canShow && ready && stage.isNotEmpty()) {
        NuvioDialog(onDismiss = { if (!writing && applied == null) close() }, title = "DANPLUS · SIGNATURE", solidWithoutBlur = true) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(132.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawCircle(Color(0xFF26334B), radius = size.minDimension * .46f, style = Stroke(2f))
                        drawCircle(Color(0xFFD4AF37), radius = size.minDimension * .34f, style = Stroke(2f))
                    }
                    if (applied == null) CircularProgressIndicator(color = Color(0xFFD4AF37), modifier = Modifier.size(104.dp))
                    else Text("OK", color = Color(0xFFF3E5AB), style = MaterialTheme.typography.headlineLarge)
                }
                Text(if (applied == null) "Calibrando sua reprodução" else "Tudo pronto para o cinema",
                    color = Color(0xFFF3E5AB), style = MaterialTheme.typography.headlineSmall)
                Text(applied?.label() ?: stage)
                if (applied != null) {
                    Text("Configurações verificadas · retornando automaticamente")
                } else if (!writing) {
                    Button(onClick = { close() }) { Text("Cancelar") }
                }
            }
        }
    } else if (canShow && ready && prompt != null) {
        NuvioDialog(onDismiss = ::close, title = requireNotNull(prompt), solidWithoutBlur = true) {
            Text("Detectamos o hardware e a rede deste aparelho. Você pode escolher qualquer perfil (sem bloquear Remux em 4K) ou manter seus ajustes manuais.")
            val recommended = preview?.quality
            if (recommended != null) {
                Text("Sugestão para este aparelho: " + recommended.label(), color = Color(0xFFF3E5AB))
            }
            val options = listOfNotNull(
                SignatureQuality.ULTRA,
                SignatureQuality.CINEMA,
                SignatureQuality.ESSENTIAL,
                SignatureQuality.BASIC.takeIf { recommended == SignatureQuality.BASIC }
            )
            options.forEach { quality ->
                val isRec = quality == recommended
                val buttonText = if (isRec) "★ ${quality.label()} (Recomendado)" else quality.label()
                Button(onClick = { automaticRequest = false; selected = quality; request++ }) { Text(buttonText) }
            }
            if (hasRevertSnapshot) {
                Button(onClick = {
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                DeviceAssessmentApplier.revertWithSources(store, debrid, id, ::current)
                                environment?.key?.let { local.edit().putString(prefix + "dismissed", it).apply() }
                            }
                        }
                        hasRevertSnapshot = false
                        close()
                    }
                }) { Text("Desfazer calibração anterior") }
            }
            Button(onClick = {
                environment?.key?.let { local.edit().putString(prefix + "dismissed", it).apply() }
                close()
            }) { Text("Manter meus ajustes (Agora não)") }
        }
    }
}
