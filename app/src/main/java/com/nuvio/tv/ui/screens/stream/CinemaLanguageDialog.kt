package com.nuvio.tv.ui.screens.stream

import androidx.compose.foundation.layout.fillMaxWidth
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
    NuvioDialog(
        title = stringResource(R.string.cinema_choose_language),
        onDismiss = onDismiss
    ) {
        CinemaDialogAction(R.string.cinema_dubbed, Modifier.focusRequester(first)) {
            onChoose(CinemaLanguage.DUBBED, rememberChoice)
        }
        CinemaDialogAction(R.string.cinema_subtitled) { onChoose(CinemaLanguage.SUBTITLED, rememberChoice) }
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
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun CinemaDialogAction(title: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        colors = ButtonDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundCard,
            contentColor = NuvioTheme.colors.TextPrimary
        )
    ) {
        Text(stringResource(title))
    }
}
