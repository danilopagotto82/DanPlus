package com.nuvio.tv.ui.screens.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import androidx.tv.material3.MaterialTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.nuvio.tv.data.trailer.OfficialYoutubeBucket
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.data.trailer.OfficialYoutubeOutcome
import com.nuvio.tv.data.trailer.OfficialYoutubeUsage
import com.nuvio.tv.R
import com.nuvio.tv.data.trailer.OFFICIAL_TRAILER_EDIT_MS
import com.nuvio.tv.data.trailer.OfficialTrailerAndroidAccess
import com.nuvio.tv.data.trailer.TrailerDeviceLock
import com.nuvio.tv.data.trailer.TrailerOwnerSetup
import com.nuvio.tv.data.trailer.TRAILER_OWNER_SETUP_MAX_LENGTH
import com.nuvio.tv.data.trailer.officialTrailerKey
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.account.InputField
import com.nuvio.tv.ui.screens.profile.ProfilePinOverlay
import com.nuvio.tv.ui.screens.profile.ProfilePinOverlayState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val LocalOfficialTrailerEditor = compositionLocalOf<OfficialTrailerAndroidAccess?> { null }

internal fun youtubeOutcomeRes(outcome: OfficialYoutubeOutcome): Int = when(outcome) {
    OfficialYoutubeOutcome.CONNECTED -> R.string.official_youtube_test_connected
    OfficialYoutubeOutcome.DAILY_QUOTA -> R.string.official_youtube_diag_daily
    OfficialYoutubeOutcome.RATE_LIMIT -> R.string.official_youtube_diag_rate
    OfficialYoutubeOutcome.INVALID_KEY -> R.string.official_youtube_diag_key
    OfficialYoutubeOutcome.API_DISABLED -> R.string.official_youtube_diag_disabled
    OfficialYoutubeOutcome.RESTRICTION -> R.string.official_youtube_diag_restriction
    OfficialYoutubeOutcome.FORBIDDEN -> R.string.official_youtube_diag_forbidden
    OfficialYoutubeOutcome.NETWORK -> R.string.official_youtube_diag_network
    OfficialYoutubeOutcome.SERVICE -> R.string.official_youtube_diag_service
    OfficialYoutubeOutcome.BAD_RESPONSE -> R.string.official_youtube_diag_response
    OfficialYoutubeOutcome.LOCAL_LIMIT -> R.string.official_youtube_test_limit
    OfficialYoutubeOutcome.STORAGE_ERROR -> R.string.official_youtube_diag_storage
}
private fun youtubeConnectionRes(status: OfficialTrailerAndroidAccess.ConnectionStatus): Int = when(status) {
    OfficialTrailerAndroidAccess.ConnectionStatus.NOT_CONFIGURED -> R.string.official_youtube_test_not_configured
    OfficialTrailerAndroidAccess.ConnectionStatus.LIMIT -> R.string.official_youtube_test_limit
    OfficialTrailerAndroidAccess.ConnectionStatus.UNAVAILABLE -> R.string.official_youtube_search_failed
    else -> youtubeOutcomeRes(OfficialYoutubeOutcome.valueOf(status.name))
}
@Composable
private fun YoutubeUsagePanel(runtime: OfficialTrailerAndroidAccess) {
    var usage by remember(runtime) { mutableStateOf<OfficialYoutubeUsage?>(null) }
    var read by remember(runtime) { mutableStateOf(false) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(runtime) {
        while (true) {
            usage = runtime.quotaUsage()
            read = true
            now = System.currentTimeMillis()
            delay(3000)
        }
    }
    val data = usage
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.official_youtube_usage_title), style = MaterialTheme.typography.titleMedium)
        if (data == null) {
            Text(stringResource(if (read) R.string.official_youtube_usage_unavailable else R.string.official_youtube_usage_reading),
                color = NuvioTheme.colors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                YoutubeUsageCard(R.string.official_youtube_card_search, data.searches, now,
                    Color(0xFF69B8FF), Modifier.weight(1f))
                YoutubeUsageCard(R.string.official_youtube_card_details, data.details, now,
                    Color(0xFF75DDB2), Modifier.weight(1f))
            }
            val minutes = ((data.searches.resetAtMs-now+59_999L)/60_000L).coerceAtLeast(0L)
            Row(Modifier.fillMaxWidth().background(Color(0xFF332919), RoundedCornerShape(12.dp))
                .border(1.dp, Color(0xFF806A38), RoundedCornerShape(12.dp)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.official_youtube_usage_reset,(minutes/60).toInt(),(minutes%60).toInt()),
                    color = Color(0xFFF3E5AB), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            Text(stringResource(R.string.official_youtube_usage_local), color = NuvioTheme.colors.TextSecondary,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun YoutubeUsageCard(label: Int, bucket: OfficialYoutubeBucket, now: Long, tone: Color, modifier: Modifier = Modifier) {
    val fraction = if (bucket.limit > 0) (bucket.used.toFloat() / bucket.limit).coerceIn(0f, 1f) else 0f
    val blocked = bucket.blockedUntilMs > now || bucket.used >= bucket.limit
    val accent = when {
        blocked -> Color(0xFFFF9A9A)
        fraction >= .80f -> Color(0xFFFFD47A)
        else -> tone
    }
    val shape = RoundedCornerShape(14.dp)
    Column(modifier.background(Color(0xFF111827), shape).border(1.dp, accent.copy(alpha = .55f), shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(label), color = accent, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.official_youtube_card_count, bucket.used, bucket.limit),
            color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(6.dp),
            color = accent, trackColor = Color(0xFF27354A))
        Text(stringResource(R.string.official_youtube_card_available, (bucket.limit-bucket.used).coerceAtLeast(0)),
            color = accent, style = MaterialTheme.typography.labelMedium)
        bucket.last?.let { diagnostic ->
            Text(stringResource(R.string.official_youtube_usage_last,stringResource(youtubeOutcomeRes(diagnostic.outcome))),
                color = Color(0xFFD4DEEA), style = MaterialTheme.typography.bodySmall)
            if (diagnostic.http > 0) Text(stringResource(R.string.official_youtube_usage_http,diagnostic.http),
                color = Color(0xFFD4DEEA), style = MaterialTheme.typography.bodySmall)
        }
        if (bucket.blockedUntilMs > now) {
            val minutes = ((bucket.blockedUntilMs-now+59_999L)/60_000L).coerceAtLeast(1L)
            Text(stringResource(R.string.official_youtube_usage_wait,(minutes/60).toInt(),(minutes%60).toInt()),
                color = accent, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CentralYoutubeSettings(runtime: OfficialTrailerAndroidAccess) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val enabled by runtime.centralEnabled.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var manage by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<OfficialTrailerAndroidAccess.ConnectionStatus?>(null) }
    var centralJob by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(lifecycle) {
        fun revokePending() {
            centralJob?.cancel()
            centralJob = null
            busy = false
            confirm = false
            manage = false
            failed = false
            result = null
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) revokePending()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            revokePending()
        }
    }
    var blockedReason by remember { mutableStateOf<String?>(null) }
    SettingsActionRow(
        title = stringResource(R.string.official_trailer_credentials),
        subtitle = stringResource(when (enabled) {
            true -> R.string.official_youtube_central_on
            false -> R.string.official_youtube_central_off
            null -> R.string.official_youtube_central_blocked
        }), signatureAccent = Color(0xFF72DCC0), shape = RoundedCornerShape(12.dp), leadingRawIconRes = R.raw.danplus_youtube_logo,
        enabled = !busy,
        onClick = {
            if (!busy) {
                if (enabled != null) manage = true
                else blockedReason = runtime.centralBlockReason()
                    ?: "Verifique sessão, perfil principal e configurações de segurança."
            }
        }
    )
    blockedReason?.let { reason ->
        NuvioDialog(
            title = stringResource(R.string.official_trailer_credentials),
            subtitle = reason,
            onDismiss = { blockedReason = null }
        ) {
            SettingsDialogActionButton(
                text = stringResource(R.string.official_trailer_close),
                onClick = { blockedReason = null }
            )
        }
    }
    if (manage && !confirm) NuvioDialog(
        title = stringResource(R.string.official_trailer_credentials),
        width = 620.dp, contentSpacing = 8.dp,
        subtitle = stringResource(if (enabled == true) R.string.official_youtube_central_on else R.string.official_youtube_central_off),
        onDismiss = { if (!busy) { manage = false; result = null; failed = false } }
    ) {
        YoutubeUsagePanel(runtime)
        if (busy) Text(stringResource(R.string.official_trailer_loading))
        else result?.let { Text(stringResource(youtubeConnectionRes(it))) }
        if (failed) Text(stringResource(R.string.official_trailer_credentials_error))
        SettingsDialogActionButton(text = stringResource(R.string.official_youtube_test_connection),
            enabled = enabled == true && !busy, onClick = {
                if (!busy) {
                    busy = true; result = null; failed = false
                    centralJob = scope.launch {
                        try { result = runtime.testConnection() } finally { busy = false; centralJob = null }
                    }
                }
            })
        SettingsDialogActionButton(text = stringResource(if (enabled == true)
            R.string.official_youtube_central_action_off else R.string.official_youtube_central_action_on),
            enabled = enabled != null && !busy, onClick = { confirm = true; result = null })
        SettingsDialogActionButton(text = stringResource(R.string.official_trailer_close),
            enabled = !busy, onClick = { manage = false; result = null; failed = false })
    }
    if (confirm) NuvioDialog(
        title = stringResource(R.string.official_trailer_credentials),
        subtitle = stringResource(if (enabled == true) R.string.official_youtube_central_disable
            else R.string.official_youtube_central_consent),
        onDismiss = { confirm = false }
    ) {
        SettingsDialogActionButton(text = stringResource(if (enabled == true)
            R.string.official_youtube_central_action_off else R.string.official_youtube_central_action_on),
            enabled = enabled != null && !busy, onClick = {
                val target = enabled
                if (target != null && !busy) {
                    confirm = false
                    busy = true
                    centralJob = scope.launch {
                        try { failed = !runtime.setCentralEnabled(!target) } finally { busy = false }
                    }
                }
            })
        SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = { confirm = false })
    }

}

@Composable
internal fun OfficialTrailerCredentialSettings(onManageProfiles: (() -> Unit)? = null) {
    val runtime = LocalOfficialTrailerEditor.current
    if (runtime == null) {
        SettingsActionRow(
            title = stringResource(R.string.official_trailer_credentials),
            subtitle = stringResource(R.string.official_trailer_runtime_unavailable),
            onClick = {},
            enabled = false,
            trailingIcon = null,
            signatureAccent = Color(0xFF72DCC0), shape = RoundedCornerShape(12.dp), leadingRawIconRes = R.raw.danplus_youtube_logo
        )
        return
    }
    if (runtime.centralMode && !runtime.isLocalCommissionProfile()) {
        CentralYoutubeSettings(runtime)
        return
    }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val title = stringResource(R.string.official_trailer_credentials)
    val support = stringResource(R.string.official_trailer_credentials_pin)
    val denied = stringResource(R.string.official_trailer_credentials_denied)
    var prompt by remember { mutableStateOf<ProfilePinOverlayState.Ask?>(null) }
    var edit by remember { mutableStateOf<OfficialTrailerAndroidAccess.Edit?>(null) }
    var commission by remember { mutableStateOf<OfficialTrailerAndroidAccess.Commission?>(null) }
    var confirming by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var failed by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf(false) }
    var submittedSetup by remember { mutableStateOf<TrailerOwnerSetup?>(null) }
    var manageYoutube by remember { mutableStateOf(false) }
    var testingConnection by remember { mutableStateOf(false) }
    var connectionResult by remember { mutableStateOf<OfficialTrailerAndroidAccess.ConnectionStatus?>(null) }

    fun dismiss() {
        job?.cancel()
        job = null
        prompt = null
        edit?.cancel()
        edit = null
        commission = null
        submittedSetup = null
        confirming = false
        failed = false
        testingConnection = false
        connectionResult = null
        manageYoutube = false
    }

    fun authorize(target: OfficialTrailerAndroidAccess.Commission, setup: TrailerOwnerSetup, confirmed: Boolean) {
        job = scope.launch {
            val ticket = runtime.verifyCommission(target, setup.proof, confirmed)
            if (commission !== target) {
                ticket?.cancel()
                job = null
                return@launch
            }
            if (ticket == null) {
                commission = null
                blocked = true
            } else if (setup.key == null) {
                commission = null
                edit = ticket
            } else {
                // Same one-use edit ticket, profile checks, encryption and device-lock checks as manual setup.
                val saved = try {
                    runtime.save(ticket, setup.key, setup.channels)
                } finally {
                    ticket.cancel()
                }
                if (commission === target) {
                    commission = null
                    if (!saved) blocked = true
                }
            }
            job = null
        }
    }
    val deviceCredential = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pending = commission
        val setup = submittedSetup
        submittedSetup = null
        val waiting = confirming
        confirming = false
        if (waiting && pending != null && setup != null) {
            if (result.resultCode == Activity.RESULT_OK) authorize(pending, setup, true)
            else dismiss()
        }
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !confirming) dismiss()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            // A composition can leave while the Activity stays resumed (navigation).
            // Revoke the edit ticket and discard pending proof on either exit path.
            dismiss()
        }
    }

    val local = runtime.localCommissionAvailable()
    val localProfile = runtime.isLocalCommissionProfile()
    SettingsActionRow(title = title, subtitle = if (localProfile) stringResource(R.string.official_trailer_owner_title) else support,
        signatureAccent = Color(0xFF72DCC0), shape = RoundedCornerShape(12.dp), leadingRawIconRes = R.raw.danplus_youtube_logo, onClick = {
            if (!confirming && job == null) manageYoutube = true
        })
    if (manageYoutube) NuvioDialog(title = title, subtitle = null, width = 620.dp, contentSpacing = 8.dp, onDismiss = ::dismiss) {
        YoutubeUsagePanel(runtime)
        if (testingConnection) Text(stringResource(R.string.official_trailer_loading))
        else connectionResult?.let { Text(stringResource(youtubeConnectionRes(it))) }
        SettingsDialogActionButton(text = stringResource(R.string.official_youtube_test_connection),
            enabled = job == null && !testingConnection, onClick = {
                if (job == null) {
                    testingConnection = true; connectionResult = null
                    job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        try { connectionResult = runtime.testConnection() }
                        finally { testingConnection = false; job = null }
                    }
                    job?.start()
                }
            })
        SettingsDialogActionButton(text = stringResource(R.string.official_youtube_configure_key),
            enabled = job == null && !testingConnection, onClick = {
                manageYoutube = false; connectionResult = null
                val owner = runtime.editorProfile()
                if (owner != null) prompt = ProfilePinOverlayState.Ask(owner, title, support)
                else if (local) job = scope.launch {
                    commission = runtime.startCommission()
                    job = null
                    if (commission == null) blocked = true
                } else blocked = true
            })
        SettingsDialogActionButton(text = stringResource(R.string.official_trailer_close), onClick = ::dismiss)
    }

    if (blocked) NuvioDialog(title = title,
        subtitle = if (localProfile) stringResource(R.string.official_trailer_owner_unavailable) else denied,
        onDismiss = { blocked = false }) {
        if (onManageProfiles != null && runtime.needsPrimaryPinSetup()) {
            SettingsDialogActionButton(text = stringResource(R.string.signature_trailer_manage_profiles), onClick = {
                blocked = false
                onManageProfiles()
            })
        }
        SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = { blocked = false })
    }

    prompt?.let { state ->
        ProfilePinOverlay(state, job != null, denied.takeIf { failed }, { failed = false }, ::dismiss) { pin ->
            if (job == null) job = scope.launch {
                val authorized = runtime.verifyEditor(pin)
                job = null
                if (prompt === state) {
                    if (authorized == null) failed = true
                    else {
                        failed = false
                        prompt = null
                        edit = authorized
                    }
                } else authorized?.cancel()
            }
        }
    }

    commission?.let { target ->
        LaunchedEffect(target) {
            delay(OFFICIAL_TRAILER_EDIT_MS)
            submittedSetup = null
            dismiss()
        }
        if (!confirming && job == null) {
            var reply by remember(target) { mutableStateOf("") }
            val setup = TrailerOwnerSetup.parse(reply)
            NuvioDialog(title = stringResource(R.string.official_trailer_owner_title),
                subtitle = stringResource(R.string.official_trailer_owner_instructions), onDismiss = ::dismiss) {
                Text(target.challenge.request)
                InputField(value = reply, onValueChange = { if (it.length <= TRAILER_OWNER_SETUP_MAX_LENGTH) reply = it },
                    placeholder = stringResource(R.string.official_trailer_owner_proof),
                    keyboardType = KeyboardType.Password, isPassword = true)
                SettingsDialogActionButton(text = stringResource(R.string.official_trailer_owner_confirm),
                    enabled = setup != null, onClick = confirm@{
                        val input = setup ?: return@confirm
                        reply = ""
                        if (target.challenge.lock == TrailerDeviceLock.UNAVAILABLE) authorize(target, input, false)
                        else {
                            val intent = runtime.confirmDeviceCredential(target, title)
                            if (intent == null) {
                                dismiss()
                                blocked = true
                            } else {
                                submittedSetup = input
                                confirming = true
                                try {
                                    deviceCredential.launch(intent)
                                } catch (_: ActivityNotFoundException) {
                                    confirming = false
                                    submittedSetup = null
                                    dismiss()
                                    blocked = true
                                } catch (_: SecurityException) {
                                    confirming = false
                                    submittedSetup = null
                                    dismiss()
                                    blocked = true
                                }
                            }
                        }
                    })
                SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = ::dismiss)
            }
        }
    }

    edit?.let { ticket ->
        LaunchedEffect(ticket) {
            delay(OFFICIAL_TRAILER_EDIT_MS)
            dismiss()
        }
        var key by remember(ticket) { mutableStateOf("") }
        fun save(value: String?) {
            if (job != null) return
            job = scope.launch {
                val saved = runtime.save(ticket, value, "")
                job = null
                if (saved || !runtime.canEdit(ticket)) dismiss()
                else failed = true
            }
        }
        NuvioDialog(title = title, subtitle = stringResource(R.string.official_trailer_credentials_local),
            onDismiss = ::dismiss) {
            InputField(value = key, onValueChange = { if (it.length <= 39) key = it },
                placeholder = stringResource(R.string.official_trailer_credentials_key),
                keyboardType = KeyboardType.Password, isPassword = true)
            if (failed) Text(stringResource(R.string.official_trailer_credentials_error))
            SettingsDialogActionButton(text = stringResource(R.string.action_save), onClick = { save(key) },
                enabled = job == null && officialTrailerKey.matches(key))
            SettingsDialogActionButton(text = stringResource(R.string.official_trailer_credentials_remove),
                onClick = { save(null) }, enabled = job == null)

        }
    }
}
