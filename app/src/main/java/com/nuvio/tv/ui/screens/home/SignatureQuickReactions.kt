package com.nuvio.tv.ui.screens.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.ScoutFeature
import com.nuvio.tv.domain.model.ScoutRating
import com.nuvio.tv.domain.model.ScoutTitle
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.components.SignatureSuccessPulse
import com.nuvio.tv.ui.components.PanelActionRow
import com.nuvio.tv.ui.scout.ScoutRatingViewModel
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal data class HomeSignatureReactionOwner(val profileId: Int, val revision: Long, val generation: Long)
internal fun HomeViewModel.signatureReactionOwner(): HomeSignatureReactionOwner? {
    if (!profileManager.activeProfileReady.value || !uiState.value.layoutPreferencesReady ||
        uiState.value.librarySourceMode != LibrarySourceMode.LOCAL) return null
    val owner = HomeSignatureReactionOwner(profileManager.activeProfileId.value,
        profileManager.profileSelectionRevision.value, profileManager.profileHistoryGenerationChanges.value)
    return owner.takeIf { profileManager.activeProfileReady.value &&
        profileManager.activeProfileId.value == it.profileId &&
        profileManager.profileSelectionRevision.value == it.revision &&
        profileManager.profileHistoryGenerationChanges.value == it.generation }
}
internal data class SignatureReactionTarget(val item: MetaPreview, val addonUrl: String, val owner: HomeSignatureReactionOwner)
internal class SignatureReactionScope(
    val capture: () -> HomeSignatureReactionOwner?,
    val current: (HomeSignatureReactionOwner) -> Boolean,
    val open: (MetaPreview, String, HomeSignatureReactionOwner) -> Unit
)
internal val LocalSignatureReactionScope = staticCompositionLocalOf<SignatureReactionScope?> { null }

internal class SignatureTapArbiter {
    companion object { const val WINDOW_MS = 230L }
    data class Release(val owner: HomeSignatureReactionOwner, val double: Boolean)
    private var pending: HomeSignatureReactionOwner? = null
    private var pendingAt = 0L
    private var pressed: HomeSignatureReactionOwner? = null
    private var second = false
    val active get() = pending != null || pressed != null
    fun down(owner: HomeSignatureReactionOwner?, now: Long) {
        second = owner != null && pending == owner && now - pendingAt in 0..WINDOW_MS
        if (!second) pending = null
        pressed = owner
    }
    fun up(now: Long): Release? {
        val owner = pressed ?: return null
        pressed = null
        if (second) {
            cancel()
            return Release(owner, true)
        }
        pending = owner
        pendingAt = now
        return Release(owner, false)
    }
    fun takeSingle(owner: HomeSignatureReactionOwner): Boolean {
        if (pending != owner || pressed != null || second) return false
        cancel()
        return true
    }
    fun cancel() {
        pending = null; pressed = null; second = false; pendingAt = 0L
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun SignatureQuickReactionsDialog(
    target: SignatureReactionTarget, viewModel: HomeViewModel, onDismiss: () -> Unit
) {
    val owner = target.owner
    val item = target.item
    val manager = viewModel.profileManager
    val active by manager.activeProfileId.collectAsStateWithLifecycle()
    val revision by manager.profileSelectionRevision.collectAsStateWithLifecycle()
    val generation by manager.profileHistoryGenerationChanges.collectAsStateWithLifecycle()
    val ready by manager.activeProfileReady.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val current = ready && owner.profileId == active && owner.revision == revision &&
        owner.generation == generation && state.layoutPreferencesReady &&
        state.librarySourceMode == LibrarySourceMode.LOCAL && viewModel.signatureReactionOwner() == owner
    if (!current) {
        LaunchedEffect(owner, active, revision, generation, ready, state.librarySourceMode) { onDismiss() }
        return
    }
    val scout: ScoutRatingViewModel = hiltViewModel()
    val scoutProfile by scout.profile.collectAsStateWithLifecycle()
    val rating = scoutProfile.rating(item.id)
    val likeReady = ScoutFeature.available && scoutProfile.profileId == owner.profileId &&
        scoutProfile.settings.ratingsEnabled && scoutProfile.ratings[item.id]?.imported != true &&
        (rating == null || rating == ScoutRating.LIKE)
    var saved by remember(target) { mutableStateOf<Boolean?>(null) }
    var watched by remember(target) { mutableStateOf<Boolean?>(null) }
    var busy by remember(target) { mutableStateOf(false) }
    var feedback by remember(target) { mutableStateOf<Boolean?>(null) }
    var confirmedAction by remember(target) { mutableStateOf(0) }
    val coroutine = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(target) {
        try {
            val a = viewModel.libraryRepository.isInLibrary(item.id, item.apiType).first()
            val b = viewModel.watchProgressRepository.isWatched(item.id, videoId = item.imdbId).first()
            if (viewModel.signatureReactionOwner() == owner) { saved = a; watched = b }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback = false }
    }
    LaunchedEffect(target) { focus.requestFocusAfterFrames() }
    fun runAction(action: suspend () -> Boolean, pulse: Int, success: () -> Unit = {}) {
        if (busy || viewModel.signatureReactionOwner() != owner) return
        busy = true
        feedback = null
        confirmedAction = 0
        coroutine.launch {
            try {
                val ok = action()
                if (viewModel.signatureReactionOwner() == owner) {
                    feedback = ok
                    if (ok) { success(); confirmedAction = pulse }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback = false }
            finally { busy = false }
        }
    }
    NuvioDialog(onDismiss = onDismiss, title = item.name,
        subtitle = stringResource(R.string.signature_reactions_title), width = 440.dp) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("\u2665", modifier = SignatureSuccessPulse(confirmedAction == 1), color = Color(0xFFF58CB5), style = MaterialTheme.typography.titleLarge)
            Text("\u25C6", modifier = SignatureSuccessPulse(confirmedAction == 2), color = Color(0xFFD4AF37), style = MaterialTheme.typography.titleLarge)
            Text("\u2713", modifier = SignatureSuccessPulse(confirmedAction == 3), color = Color(0xFF68D39B), style = MaterialTheme.typography.titleLarge)
        }
        PanelActionRow(
            label = stringResource(if (rating == ScoutRating.LIKE) R.string.signature_unlike else R.string.signature_like),
            icon = Icons.Default.Favorite, enabled = likeReady && !busy,
            onClick = { runAction({
                scout.toggleSignatureLike(ScoutTitle(item.id, item.apiType, item.name, item.poster),
                    owner.profileId, owner.revision, owner.generation, rating)
            }, pulse = if (rating == null) 1 else 0) }
        )
        PanelActionRow(
            label = stringResource(if (saved == true) R.string.hero_remove_from_library else R.string.hero_add_to_library),
            icon = Icons.Default.Bookmark, enabled = saved != null && !busy,
            onClick = { saved?.let { before ->
                runAction({ viewModel.signatureToggleLibrary(owner, item, target.addonUrl, before) },
                    pulse = if (!before) 2 else 0, success = { saved = !before })
            } }
        )
        PanelActionRow(
            label = stringResource(if (watched == true) R.string.hero_mark_unwatched else R.string.hero_mark_watched),
            icon = Icons.Default.Check, enabled = watched != null && !busy,
            onClick = { watched?.let { before ->
                runAction({ viewModel.signatureToggleWatched(owner, item, before) }, pulse = if (!before) 3 else 0, success = { watched = !before })
            } }
        )
        feedback?.let {
            Text(stringResource(if (it) R.string.signature_reaction_confirmed else R.string.signature_reaction_unconfirmed),
                color = if (it) Color(0xFF68D39B) else Color(0xFFF3C46A),
                style = MaterialTheme.typography.labelMedium)
        }
        PanelActionRow(label = stringResource(R.string.action_cancel), onClick = onDismiss, focusRequester = focus)
    }
}
