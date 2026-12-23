package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R
import com.nuvio.tv.core.scout.ask.CredentialPairingTarget
import com.nuvio.tv.core.player.thumbnail.SeekrPreviews
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.account.InputField
import kotlinx.coroutines.launch

@Composable
internal fun SeekrSettingsRow(enabled: Boolean, signatureAccent: Color? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val configured by SeekrPreviews.configured.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    SettingsActionRow(
        title = stringResource(R.string.seekr_key_title),
        leadingDrawableRes = R.drawable.seekr_logo,
        signatureAccent = signatureAccent, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        subtitle = stringResource(R.string.seekr_key_description),
        value = stringResource(if (configured) R.string.seekr_key_configured else R.string.seekr_key_unconfigured),
        enabled = enabled,
        onClick = { open = true }
    )
    if (open) {
        var key by remember { mutableStateOf("") }
        var pairingOpen by remember { mutableStateOf((BuildConfig.DANPLUS_ASK_LAN_PAIRING_LAB_ENABLED || BuildConfig.DANPLUS_ASK_LAN_PAIRING_PRIVATE_ENABLED)) }
        var keyAdmission by remember { mutableStateOf<(() -> Boolean)?>(null) }
        var saving by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        var checking by remember { mutableStateOf(false) }
        var keyCheck by remember { mutableStateOf<SeekrPreviews.KeyCheck?>(null) }
        fun save(value: String?) {
            saving = true
            failed = false
            val allowed: () -> Boolean = if (value == null) ({ true }) else keyAdmission ?: ({ true })
            scope.launch {
                val saved = SeekrPreviews.save(context, value, allowed)
                saving = false
                if (saved) open = false else failed = true
            }
        }
        NuvioDialog(
            title = stringResource(R.string.seekr_key_title),
            subtitle = stringResource(R.string.seekr_key_description),
            onDismiss = { if (!saving && !checking) open = false }
        ) {
            if (pairingOpen) {
                CredentialLanKeyPanel(target = CredentialPairingTarget.SEEKR,
                    onAccepted = { received, admission ->
                        pairingOpen = false
                        if (SeekrPreviews.hasValidFormat(received)) {
                            key = received; keyAdmission = admission; keyCheck = null; failed = false
                        } else { key = ""; keyAdmission = null; failed = true; keyCheck = SeekrPreviews.KeyCheck.Invalid }
                    }, onCancel = { pairingOpen = false }, cancelLabelRes = R.string.scout_ai_manual_entry)
            } else {
            InputField(
                value = key,
                onValueChange = { if (!checking && !saving) { key = it.take(1024); keyAdmission = null; keyCheck = null; failed = false } },
                placeholder = stringResource(R.string.seekr_key_input_label),
                keyboardType = KeyboardType.Password,
                isPassword = true
            )
            if ((BuildConfig.DANPLUS_ASK_LAN_PAIRING_LAB_ENABLED || BuildConfig.DANPLUS_ASK_LAN_PAIRING_PRIVATE_ENABLED)) {
                SettingsDialogActionButton(
                    text = stringResource(R.string.credential_lan_start),
                    onClick = { pairingOpen = true },
                    enabled = !saving && !checking
                )
            }
            if (failed) Text(stringResource(R.string.seekr_key_error))
            if (checking) {
                Text(stringResource(R.string.seekr_key_checking))
            } else {
                keyCheck?.let { result ->
                    val label = when (result) {
                        SeekrPreviews.KeyCheck.Valid -> R.string.seekr_key_valid
                        SeekrPreviews.KeyCheck.Invalid -> R.string.seekr_key_invalid
                        SeekrPreviews.KeyCheck.Unavailable -> R.string.seekr_key_unavailable
                        SeekrPreviews.KeyCheck.RateLimited -> R.string.seekr_key_rate_limit
                    }
                    Text(
                        text = stringResource(label),
                        color = if (result == SeekrPreviews.KeyCheck.Valid) Color(0xFF89DCAB)
                        else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsDialogActionButton(
                    text = stringResource(R.string.seekr_key_test),
                    onClick = {
                        checking = true
                        failed = false
                        scope.launch {
                            try {
                                keyCheck = if (keyAdmission?.invoke() == false) SeekrPreviews.KeyCheck.Unavailable
                                    else if (key.isBlank()) SeekrPreviews.checkSavedKey() else SeekrPreviews.checkKey(key)
                            } finally {
                                checking = false
                            }
                        }
                    },
                    enabled = !saving && !checking && (key.isNotBlank() || configured)
                )
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_save),
                    onClick = { save(key) },
                    enabled = !saving && !checking && SeekrPreviews.hasValidFormat(key)
                )
                if (configured) {
                    SettingsDialogActionButton(
                        text = stringResource(R.string.seekr_key_remove),
                        onClick = { save(null) },
                        enabled = !saving && !checking
                    )
                }
            }
            }
        }
    }
}
