package com.nuvio.tv.ui.components

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.core.tmdb.ArtworkSelection
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.ui.components.posteroptions.TitleArtworkPickerEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch

/** Profile-keyed local observation without network calls or mutations of source metadata. */
@Composable
internal fun rememberPersonalArtwork(id: String?, type: ContentType?, imdbId: String? = null): ArtworkSelection {
    if (id == null || type == null || type !in setOf(ContentType.MOVIE, ContentType.SERIES, ContentType.TV)) return ArtworkSelection()
    if (!id.matches(Regex("tmdb:[1-9][0-9]*|tt[0-9]+")) && imdbId?.matches(Regex("tt[0-9]+")) != true) return ArtworkSelection()
    val app = LocalContext.current.applicationContext
    val services = remember(app) { EntryPointAccessors.fromApplication(app, TitleArtworkPickerEntryPoint::class.java) }
    val profiles = services.profileManager()
    val owner by profiles.activeProfileId.collectAsState()
    val revision by profiles.profileSelectionRevision.collectAsState()
    val ready by profiles.activeProfileReady.collectAsState()
    if (!ready) return ArtworkSelection()
    return key(owner, revision, id, type, imdbId) {
        val flow = remember {
            services.artworkStore().observeItem(owner, id, type, imdbId).catch {
                if (it is CancellationException) throw it
                emit(ArtworkSelection())
            }
        }
        flow.collectAsState(initial = ArtworkSelection()).value
    }
}
