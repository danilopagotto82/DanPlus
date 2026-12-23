@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.os.SystemClock
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import com.nuvio.tv.ui.v2.diagnostics.LocalUiDiagnosticPreview
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.v2.appearance.LocalUiScaleDecision
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.v2.diagnostics.deviceUiDiagnosticReport

@Composable
internal fun UiDiagnosticsSettingsRow() {
    val context = LocalContext.current
    val activityView = LocalView.current
    val scale = LocalUiScaleDecision.current
    val quality = com.nuvio.tv.ui.v2.quality.LocalVisualQuality.current
    val glass = com.nuvio.tv.ui.v2.quality.LocalGlassTokens.current
    val launchFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var preview by remember { mutableStateOf<LocalUiDiagnosticPreview?>(null) }
    var restoreFocus by remember { mutableStateOf(false) }
    fun capture() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val report = deviceUiDiagnosticReport(context, activityView, scale.percent, scale.reason) +
            "\n" + context.getString(R.string.v2_ui_diag_quality, quality.tier.name, quality.reason) +
            "\n" + context.getString(R.string.v2_ui_diag_glass,
                context.getString(if (glass.liveBlur) R.string.v2_ui_diag_yes else R.string.v2_ui_diag_no),
                glass.blurRadiusDp.toString(), glass.inputScale.toString())
        preview = LocalUiDiagnosticPreview.create(report, SystemClock.elapsedRealtime())
    }
    fun dismiss() {
        preview = null
        restoreFocus = true
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                if (preview != null) dismiss()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            preview = null
        }
    }
    LaunchedEffect(preview) {
        val current = preview ?: return@LaunchedEffect
        delay(current.remainingMs(SystemClock.elapsedRealtime()))
        if (preview === current) dismiss()
    }
    val report = preview?.visibleAt(SystemClock.elapsedRealtime())
    LaunchedEffect(report != null, restoreFocus) {
        if (report != null) closeFocus.requestFocusAfterFrames()
        else if (restoreFocus) {
            launchFocus.requestFocusAfterFrames()
            restoreFocus = false
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        SettingsActionRow(
            title = stringResource(R.string.v2_ui_diagnostics_title),
            subtitle = stringResource(R.string.v2_ui_diagnostics_subtitle),
            onClick = ::capture,
            modifier = Modifier.weight(1f).focusRequester(launchFocus)
        )
        SettingsHelpButton(R.string.v2_ui_diagnostics_title, R.string.dan_help_ui_diagnostics)
    }
    report?.let { text ->
        NuvioDialog(
            title = stringResource(R.string.v2_ui_diagnostics_title),
            onDismiss = ::dismiss,
            width = 680.dp,
            solidWithoutBlur = true
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState()).focusable()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_close),
                    onClick = ::dismiss,
                    modifier = Modifier.focusRequester(closeFocus)
                )
                SettingsDialogActionButton(
                    text = stringResource(R.string.display_mode_refresh),
                    onClick = ::capture
                )
            }
        }
    }
}
