package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.nuvio.tv.R
import com.nuvio.tv.core.assessment.*
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme

@Composable
internal fun AssessmentAudioInstallationRows(value: AssessmentAudioInstallation, enabled: Boolean,
                                             onChange: (AssessmentAudioInstallation, Boolean) -> Unit) {
    SettingsGroupCard(modifier = Modifier.fillMaxWidth(), title = stringResource(R.string.assessment_audio_topology)) {
        AssessmentAudioTopology.entries.forEach { topology ->
            val label = when (topology) {
                AssessmentAudioTopology.UNKNOWN -> R.string.assessment_audio_unknown
                AssessmentAudioTopology.TV -> R.string.assessment_audio_tv
                AssessmentAudioTopology.TV_STEREO -> R.string.assessment_audio_tv_stereo
                AssessmentAudioTopology.SOUNDBAR -> R.string.assessment_audio_soundbar
                AssessmentAudioTopology.RECEIVER -> R.string.assessment_audio_receiver
            }
            SettingsToggleRow(title = stringResource(label),
                subtitle = if (topology == AssessmentAudioTopology.TV_STEREO) stringResource(R.string.assessment_audio_tv_stereo_sub) else null,
                checked = value.topology == topology, enabled = enabled,
                onToggle = { onChange(value.withTopology(topology), true) })
        }
        if (value.external) {
            val connection = when (value.connection) {
                AssessmentAudioConnection.UNKNOWN -> R.string.assessment_answer_unknown
                AssessmentAudioConnection.DIRECT_HDMI -> R.string.assessment_connection_direct
                AssessmentAudioConnection.ARC -> R.string.assessment_connection_arc
                AssessmentAudioConnection.EARC -> R.string.assessment_connection_earc
                AssessmentAudioConnection.OPTICAL -> R.string.assessment_connection_optical
            }
            SettingsActionRow(title = stringResource(R.string.assessment_audio_connection),
                subtitle = stringResource(R.string.assessment_audio_change_answer), value = stringResource(connection),
                enabled = enabled, onClick = {
                    val choices = AssessmentAudioConnection.entries
                    onChange(value.copy(connection = choices[(value.connection.ordinal + 1) % choices.size]), false)
                })
            if (value.connection != AssessmentAudioConnection.OPTICAL) {
                SupportRow(R.string.assessment_audio_atmos_ddp, value.atmosDdPlus, enabled) {
                    onChange(value.copy(atmosDdPlus = it), false)
                }
            }
            if (value.connection != AssessmentAudioConnection.OPTICAL && value.connection != AssessmentAudioConnection.ARC) {
                SupportRow(R.string.assessment_audio_atmos_truehd, value.atmosTrueHd, enabled) {
                    onChange(value.copy(atmosTrueHd = it), false)
                }
                SupportRow(R.string.assessment_audio_dts_hd, value.dtsHd, enabled) {
                    onChange(value.copy(dtsHd = it), false)
                }
            }
            SupportRow(R.string.assessment_audio_dts, value.dts, enabled) { onChange(value.copy(dts = it), false) }

        }
    }

}

@Composable
private fun SupportRow(title: Int, value: AssessmentSupportAnswer, enabled: Boolean, change: (AssessmentSupportAnswer) -> Unit) {
    val answer = when (value) {
        AssessmentSupportAnswer.UNKNOWN -> R.string.assessment_answer_unknown
        AssessmentSupportAnswer.YES -> R.string.assessment_answer_yes
        AssessmentSupportAnswer.NO -> R.string.assessment_answer_no
    }
    SettingsActionRow(title = stringResource(title), subtitle = stringResource(R.string.assessment_audio_change_answer),
        value = stringResource(answer), enabled = enabled, onClick = {
            val choices = AssessmentSupportAnswer.entries
            change(choices[(value.ordinal + 1) % choices.size])
        })
}
