package com.nuvio.tv.ui.components.posteroptions

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.*
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.*
import com.nuvio.tv.data.local.TitleArtworkDataStore
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TitleArtworkPickerEntryPoint {
    fun profileManager(): ProfileManager
    fun artworkStore(): TitleArtworkDataStore
    fun tmdbIds(): TmdbService
    fun tmdbMetadata(): TmdbMetadataService
    fun tmdbSettings(): TmdbSettingsDataStore
}

// Unqualified numeric addon IDs are not proof of TMDB identity.
private fun MetaPreview.explicitArtworkId(): String? =
    id.trim().takeIf { it.matches(Regex("tmdb:[1-9][0-9]*")) || it.matches(Regex("tt[0-9]+")) }
        ?: imdbId?.trim()?.takeIf { it.matches(Regex("tt[0-9]+")) }

internal fun supportsArtworkPicker(item: MetaPreview): Boolean =
    item.type in setOf(ContentType.MOVIE, ContentType.SERIES, ContentType.TV) && item.explicitArtworkId() != null

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun TitleArtworkPickerDialog(item: MetaPreview, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val services = remember(app) { EntryPointAccessors.fromApplication(app, TitleArtworkPickerEntryPoint::class.java) }
    val profiles = services.profileManager()
    val owner = remember { profiles.activeProfileId.value }
    val revision = remember { profiles.profileSelectionRevision.value }
    val activeId by profiles.activeProfileId.collectAsState()
    val activeRevision by profiles.profileSelectionRevision.collectAsState()
    val scope = rememberCoroutineScope()
    var identity by remember { mutableStateOf<ArtworkTitleIdentity?>(null) }
    var baseline by remember { mutableStateOf<ArtworkSelection?>(null) }
    var draft by remember { mutableStateOf(ArtworkSelection()) }
    var candidates by remember { mutableStateOf<ArtworkCandidateSet?>(null) }
    var kind by remember { mutableStateOf(ArtworkKind.POSTER) }
    var language by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(activeId, activeRevision) {
        if (activeId != owner || activeRevision != revision) onDismiss()
    }
    LaunchedEffect(item.id, item.type, owner, revision) {
        try {
            if (!profiles.activeProfileReady.value || profiles.savedActiveProfileId() != owner) return@LaunchedEffect
            val explicit = item.explicitArtworkId() ?: return@LaunchedEffect
            val id = services.tmdbIds().ensureTmdbId(explicit, item.apiType, item.imdbId) ?: return@LaunchedEffect
            val resolved = ArtworkTitleIdentity.create(id, item.type) ?: return@LaunchedEffect
            if (profiles.activeProfileId.value != owner || profiles.profileSelectionRevision.value != revision) return@LaunchedEffect
            identity = resolved
            val saved = services.artworkStore().observe(owner, resolved).first()
            baseline = saved
            draft = saved
            val preferred = services.tmdbSettings().observeLanguage(owner).first()
            val original = services.tmdbMetadata().fetchPosterArt(id, item.type, preferred)?.originalLanguage
            candidates = services.tmdbMetadata().fetchArtworkCandidates(id, item.type, preferred, original)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    val available = when (kind) {
        ArtworkKind.POSTER -> candidates?.posters
        ArtworkKind.BACKDROP -> candidates?.backdrops
        ArtworkKind.LOGO -> candidates?.logos
    }.orEmpty()
    val languageTags = listOf<String?>(null) + available.map { it.language ?: "untagged" }.distinct()
    val filtered = available.filter { language == null || (it.language ?: "untagged") == language }
    fun save() {
        val target = identity ?: return
        val previous = baseline ?: return
        val selected = draft
        saving = true
        failed = false
        scope.launch {
            try {
                services.artworkStore().save(owner, revision, target, previous, selected)
                onDismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                saving = false
            }
        }
    }

    NuvioDialog(onDismiss = { if (!saving) onDismiss() }, title = stringResource(R.string.danplus_artwork_title),
        width = 760.dp, usePlatformDefaultWidth = false, contentSpacing = 8.dp, solidWithoutBlur = true) {
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
        Box(Modifier.fillMaxWidth().height(128.dp)) {
            AsyncImage(model = draft.preview(ArtworkKind.BACKDROP, item.backdropUrl), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Row(Modifier.fillMaxSize().padding(8.dp), verticalAlignment = Alignment.Bottom) {
                AsyncImage(model = draft.preview(ArtworkKind.POSTER, item.poster), contentDescription = null,
                    modifier = Modifier.width(72.dp).height(108.dp), contentScale = ContentScale.Crop)
                Spacer(Modifier.width(12.dp))
                val logo = draft.preview(ArtworkKind.LOGO, item.logo)
                if (logo != null) AsyncImage(model = logo, contentDescription = item.name,
                    modifier = Modifier.width(184.dp).height(64.dp), contentScale = ContentScale.Fit)
                else Text(item.name, style = MaterialTheme.typography.titleLarge)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((value, label) in listOf(ArtworkKind.POSTER to R.string.danplus_artwork_poster,
                ArtworkKind.BACKDROP to R.string.danplus_artwork_backdrop, ArtworkKind.LOGO to R.string.danplus_artwork_logo)) {
                Button(onClick = { kind = value; language = null }, enabled = !saving,
                    modifier = if (value == ArtworkKind.POSTER) Modifier.focusRequester(focus) else Modifier) {
                    Text((if (kind == value) "✓ " else "") + stringResource(label))
                }
            }
            Button(onClick = { language = languageTags[(languageTags.indexOf(language) + 1).mod(languageTags.size)] },
                enabled = !saving && languageTags.size > 1) {
                Text(stringResource(R.string.danplus_artwork_language) + ": " + when (language) {
                    null -> stringResource(R.string.danplus_artwork_all)
                    "untagged" -> stringResource(R.string.danplus_artwork_untagged)
                    else -> language.orEmpty()
                })
            }
        }
        if (loading) Text(stringResource(R.string.danplus_artwork_loading))
        else if (candidates == null) Text(stringResource(R.string.danplus_artwork_unavailable))
        else if (filtered.isEmpty()) Text(stringResource(R.string.danplus_artwork_empty))
        if (failed) Text(stringResource(R.string.danplus_artwork_failed), color = NuvioTheme.colors.Error)
        if (filtered.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(filtered, key = { it.path }) { candidate ->
                    Button(onClick = { draft = draft.withPath(kind, candidate.path) }, enabled = !saving && !loading) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            AsyncImage(model = candidate.previewUrl, contentDescription = null,
                                modifier = Modifier.width(if (kind == ArtworkKind.POSTER) 52.dp else 108.dp).height(64.dp),
                                contentScale = ContentScale.Fit)
                            Text((if (draft.path(kind) == candidate.path) "✓ " else "") +
                                (candidate.language ?: stringResource(R.string.danplus_artwork_untagged)))
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { draft = draft.withPath(kind, null) }, enabled = baseline != null && !saving && !loading) {
                Text(stringResource(R.string.danplus_artwork_reset_one))
            }
            Button(onClick = { draft = ArtworkSelection() }, enabled = baseline != null && !saving && !loading) {
                Text(stringResource(R.string.danplus_artwork_reset_all))
            }
            Button(onClick = { save() }, enabled = baseline != null && draft != baseline && !saving && !loading) {
                Text(stringResource(R.string.danplus_artwork_save))
            }
            Button(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.collections_cancel)) }
        }
    }
}
