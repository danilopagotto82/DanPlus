package com.nuvio.tv.ui.screens.stream

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.player.CinemaLanguage
import com.nuvio.tv.core.player.CinemaRemember
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.settings.SettingsActionRow
import com.nuvio.tv.ui.theme.NuvioTheme

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun CinemaLanguageDialog(
    canRememberSeries: Boolean,
    onDismiss: () -> Unit,
    onChoose: (CinemaLanguage, CinemaRemember) -> Unit
) {
    val first = remember { FocusRequester() }
    var rememberChoice by remember { mutableStateOf(CinemaRemember.PLAYBACK) }
    var selected by remember { mutableStateOf<CinemaLanguage?>(null) }
    NuvioDialog(
        title = stringResource(R.string.cinema_choose_language),
        cinematicPageSurface = true,
        containerBorderColor = Color(0xFFD4AF37),
        onDismiss = onDismiss
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CinemaLanguageCard(CinemaLanguage.DUBBED, selected, Modifier.weight(1f).focusRequester(first)) {
                selected = CinemaLanguage.DUBBED
            }
            CinemaLanguageCard(CinemaLanguage.SUBTITLED, selected, Modifier.weight(1f)) {
                selected = CinemaLanguage.SUBTITLED
            }
        }
        SettingsActionRow(
            title = stringResource(R.string.cinema_remember_title),
            subtitle = null,
            value = stringResource(when (rememberChoice) {
                CinemaRemember.PLAYBACK -> R.string.cinema_remember_playback
                CinemaRemember.SERIES -> R.string.cinema_remember_series
                CinemaRemember.PROFILE -> R.string.cinema_remember
            }),
            onClick = {
                rememberChoice = when (rememberChoice) {
                    CinemaRemember.PLAYBACK -> if (canRememberSeries) CinemaRemember.SERIES else CinemaRemember.PROFILE
                    CinemaRemember.SERIES -> CinemaRemember.PROFILE
                    CinemaRemember.PROFILE -> CinemaRemember.PLAYBACK
                }
            }
        )
        Button(
            onClick = { selected?.let { onChoose(it, rememberChoice) } },
            enabled = selected != null,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.colors(
                containerColor = Color(0xFFD4AF37), contentColor = Color(0xFF171105),
                focusedContainerColor = Color(0xFFF3E5AB), focusedContentColor = Color(0xFF171105)
            )
        ) { Text(stringResource(R.string.cinema_watch)) }
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CinemaLanguageCard(
    language: CinemaLanguage, selected: CinemaLanguage?, modifier: Modifier, onClick: () -> Unit
) {
    val gold = Color(0xFFD4AF37)
    val isSelected = selected == language
    Button(
        onClick = onClick, modifier = modifier,
        colors = ButtonDefaults.colors(
            containerColor = if (isSelected) gold else NuvioTheme.colors.Background.copy(alpha = 0.9f),
            contentColor = if (isSelected) Color(0xFF171105) else gold,
            focusedContainerColor = Color(0xFFF3E5AB), focusedContentColor = Color(0xFF171105)
        )
    ) {
        Icon(if (language == CinemaLanguage.DUBBED) Icons.Default.VolumeUp else Icons.Default.Subtitles, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (language == CinemaLanguage.DUBBED) R.string.cinema_dubbed else R.string.cinema_subtitled))
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun CinemaDialogAction(title: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        colors = ButtonDefaults.colors(
            containerColor = NuvioTheme.colors.Background,
            contentColor = Color(0xFFD4AF37), focusedContainerColor = Color(0xFFF3E5AB), focusedContentColor = Color(0xFF171105)
        )
    ) {
        Text(stringResource(title))
    }
}
