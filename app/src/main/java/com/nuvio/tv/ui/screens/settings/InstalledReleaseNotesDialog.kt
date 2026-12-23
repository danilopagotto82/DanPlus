package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R

@Composable
internal fun InstalledReleaseNotesDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val notes = remember(context) {
        runCatching {
            context.assets.open("release-notes/${BuildConfig.VERSION_CODE}.md")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
                .let { com.nuvio.tv.updater.ReleaseSelector.installedNotes(it, BuildConfig.VERSION_CODE) }
        }.getOrDefault("")
    }
    ReleaseNotesDialog(
        title = stringResource(R.string.danplus_installed_notes_title),
        subtitle = "${BuildConfig.VERSION_NAME} / ${BuildConfig.VERSION_CODE}",
        notes = notes,
        onDismiss = onDismiss
    )
}
