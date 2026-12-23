@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
package com.nuvio.tv.ui.screens.home

import androidx.compose.runtime.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Movie
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import coil3.compose.AsyncImage
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.legacyKey
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.R
import com.nuvio.tv.core.scout.ScoutCatalogProvider
import com.nuvio.tv.core.scout.ScoutMosaicOrder
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.CollectionWatchedFilter
import com.nuvio.tv.domain.model.collectionWatchedFilter
import com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.components.PanelActionRow
import com.nuvio.tv.ui.components.posteroptions.PersonalCollectionsDialog
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsViewModel
import com.nuvio.tv.ui.screens.addon.CatalogOrderViewModel
import com.nuvio.tv.ui.screens.settings.OrderDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map

internal val LocalOrganizeFolder = staticCompositionLocalOf<(String, String) -> Unit> { { _, _ -> } }
internal data class HomeRowTarget(
    val owner: Pair<Int, Long>, val generation: Long, val key: String, val theme: String?
) {
    fun current(id: Int, revision: Long, generation: Long, ready: Boolean): Boolean =
        ready && owner == (id to revision) && this.generation == generation
}

internal fun savedThemeId(row: CatalogRow): String? {
    if (row.addonId != ScoutCatalogProvider.ADDON_ID || !row.catalogId.startsWith(ScoutCatalogProvider.CATALOG_SAVED)) return null
    return row.catalogId.removePrefix(ScoutCatalogProvider.CATALOG_SAVED).takeIf { ScoutMosaicOrder.accepted(listOf(it)) }
}

internal fun HomeViewModel.rowTarget(key: String, theme: String?): HomeRowTarget? = with(profileManager) {
    if (!activeProfileReady.value) null
    else HomeRowTarget(activeProfileId.value to profileSelectionRevision.value,
        profileHistoryGenerationChanges.value, key, theme)
}

private data class HomeOrderCover(val title: String, val image: String?, val shape: PosterShape)

private fun homeOrderCovers(state: HomeUiState): Map<String, List<HomeOrderCover>> {
    val result = mutableMapOf<String, List<HomeOrderCover>>()
    // Match only unambiguous persisted keys, not title strings or visible positions.
    state.catalogRows.groupBy { it.legacyKey() }.forEach { (key, rows) ->
        rows.singleOrNull()?.let { row ->
            result[key] = row.items.take(6).map { item ->
                val shape = if (state.modernLandscapePostersEnabled) PosterShape.LANDSCAPE else item.posterShape
                val image = if (shape == PosterShape.LANDSCAPE) item.landscapePoster ?: item.background ?: item.poster
                    else item.poster ?: item.background
                HomeOrderCover(item.name, image, shape)
            }
        }
    }
    state.homeRows.filterIsInstance<HomeRow.CollectionRow>().groupBy { "collection_${it.collection.id}" }
        .forEach { (key, rows) ->
            rows.singleOrNull()?.collection?.let { collection ->
                result[key] = collection.folders.take(6).map { folder ->
                    HomeOrderCover(folder.title, folder.coverImageUrl ?: collection.backdropImageUrl, folder.tileShape)
                }
            }
        }
    return result
}

/** Move relative to the visible rows; hidden rows remain in the full draft. */
internal fun moveVisibleHomeRow(draft: OrderDraft, key: String, visibleKeys: Set<String>, direction: Int): OrderDraft {
    if (direction != -1 && direction != 1) return draft
    val visible = draft.keys.filter { it in visibleKeys }
    val index = visible.indexOf(key)
    if (index < 0) return draft
    val neighbor = visible.getOrNull(index + direction) ?: return draft
    return draft.move(key, draft.keys.indexOf(neighbor))
}

@Composable
private fun HomeOrderCoverStrip(covers: List<HomeOrderCover>) {
    if (covers.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(56.dp).background(Color(0xFF182437), RoundedCornerShape(7.dp)),
            contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.signature_organize_no_art), color = Color(0xFFB5C0CE),
                style = MaterialTheme.typography.labelMedium)
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 6.dp
        val ratios = covers.sumOf { it.shape.aspectRatio().toDouble() }.toFloat().coerceAtLeast(1f)
        val height = ((maxWidth - gap * (covers.size - 1)) / ratios).coerceIn(12.dp, 74.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            covers.forEach { cover ->
                Box(Modifier.size(height * cover.shape.aspectRatio(), height)
                    .clip(RoundedCornerShape(6.dp)).background(Color(0xFF25344A)),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Movie, null, Modifier.size(20.dp), tint = Color(0xFF73879D))
                    if (!cover.image.isNullOrBlank()) {
                        AsyncImage(cover.image, cover.title, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    } else {
                        Text(cover.title, Modifier.padding(4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall, color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomeRowEditor(target: HomeRowTarget, home: HomeViewModel, close: () -> Unit) {
    val model: CatalogOrderViewModel = hiltViewModel()
    val state by model.uiState.collectAsStateWithLifecycle()
    val id by home.profileManager.activeProfileId.collectAsStateWithLifecycle()
    val revision by home.profileManager.profileSelectionRevision.collectAsStateWithLifecycle()
    val generation by home.profileManager.profileHistoryGenerationChanges.collectAsStateWithLifecycle()
    val ready by home.profileManager.activeProfileReady.collectAsStateWithLifecycle()
    if (!target.current(id, revision, generation, ready)) {
        LaunchedEffect(Unit) { close() }
        return
    }
    if (state.isLoading) {
        NuvioDialog(onDismiss = close, title = stringResource(R.string.dp401_organize)) {
            PanelActionRow(stringResource(R.string.action_cancel), close)
        }
        return
    }
    val expected = remember(target) { model.homeBaseline(target.owner) }
    // Snapshot only the active Home's existing data. No extra catalog requests or account access.
    val coversByKey = remember(target) { homeOrderCovers(home.uiState.value) }
    val window = LocalWindowInfo.current.containerSize
    val dialogWidth = with(LocalDensity.current) {
        if (window.width > 0) (window.width.toDp() - 48.dp).coerceIn(320.dp, 1100.dp) else 860.dp
    }
    val row = state.items.singleOrNull { it.key == target.key && !it.isDisabled }
    var draft by remember(target) { mutableStateOf(OrderDraft(target.owner, state.items.map { it.key })) }
    var grabbed by remember(target) { mutableStateOf(false) }
    var moveKey by remember(target) { mutableStateOf(target.key) }
    var hide by remember { mutableStateOf(false) }
    var mosaic by remember { mutableStateOf<Boolean?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var choosingFilter by remember(target) { mutableStateOf(false) }
    val membership = remember(target) { target.theme?.let { home.scoutFolders?.mosaicMembership(it) } }
    val included = membership?.collectAsStateWithLifecycle<Boolean?>(initialValue = null)?.value
    val scout = home.scoutFolders
    val slice = target.theme
    val filters: kotlinx.coroutines.flow.Flow<com.nuvio.tv.core.scout.ScoutWatchVisibility?>? = remember(target, scout) {
        if (COLLECTION_PERSONAL_TITLES_HOMOLOGATED && slice != null && scout?.supportsThemeOverride(slice) == true) {
            scout.themeVisibility(slice) { profileId ->
                home.layoutPreferenceDataStore.watchedTitlesModeForProfile(profileId).map { it.collectionWatchedFilter() }
            }
        } else null
    }
    val visibility = filters?.collectAsStateWithLifecycle(initialValue = null)?.value
    val scope = rememberCoroutineScope()
    val cancel = remember { FocusRequester() }
    val moved = draft.keys != draft.baseline
    val index = draft.keys.indexOf(moveKey)
    val changed = hide || moved || mosaic != null
    val obsolete = expected == null || row == null || draft.baseline != state.items.map { it.key } ||
        model.homeBaseline(target.owner) != expected
    val byKey = remember(state.items) { state.items.associateBy { it.key } }
    val visibleKeys = remember(byKey) { byKey.values.filterNot { it.isDisabled }.map { it.key }.toSet() }
    fun stillCurrent() = home.rowTarget(target.key, target.theme) == target
    fun back() {
        if (grabbed) {
            grabbed = false
            draft = OrderDraft(target.owner, state.items.map { it.key })
        } else if (choosingFilter) choosingFilter = false else close()
    }
    fun commit() {
        if (saving || obsolete || expected == null || !stillCurrent()) return
        if (!changed) { grabbed = false; return }
        saving = true
        scope.launch {
            try {
                val theme = target.theme
                val wasIncluded = mosaic
                val ok = if (wasIncluded != null && theme != null) {
                    home.scoutFolders?.setMosaicMembership(theme, wasIncluded, id, revision, ::stillCurrent) == true
                } else model.commitHomeRow(expected, draft, if (hide) target.key else moveKey, hide, ::stillCurrent)
                if (ok) close() else { failed = true; grabbed = false; draft = OrderDraft(target.owner, state.items.map { it.key }) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true; grabbed = false; draft = OrderDraft(target.owner, state.items.map { it.key }) }
            finally { saving = false }
        }
    }
    NuvioDialog(onDismiss = { if (!saving) back() },
        title = stringResource(R.string.dp401_organize),
        subtitle = if (obsolete || failed) stringResource(R.string.danplus_personal_failed) else null,
        width = dialogWidth, usePlatformDefaultWidth = false, solidWithoutBlur = true,
        cinematicPageSurface = true, contentPadding = 12.dp, contentSpacing = 8.dp) {
        if (!obsolete && expected != null && index >= 0) {
            if (choosingFilter && scout != null && slice != null && visibility != null && scout.isCurrentVisibility(visibility)) {
                val choices = listOf(
                    CollectionWatchedFilter.ALL to R.string.library_watched_filter_all,
                    CollectionWatchedFilter.WATCHED to R.string.library_watched_filter_watched,
                    CollectionWatchedFilter.UNWATCHED to R.string.library_watched_filter_unwatched,
                    null to R.string.danplus_collection_format_inherit
                )
                for ((filter, label) in choices) PanelActionRow(stringResource(label), {
                    if (!saving) {
                        saving = true
                        scope.launch {
                            try {
                                if (scout.setThemeFilter(slice, visibility, filter, ::stillCurrent)) close()
                                else failed = true
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { failed = true }
                            finally { saving = false }
                        }
                    }
                }, enabled = !saving && filter != visibility.themeFilter)
            } else if (!choosingFilter && !hide && mosaic == null) {
                val listState = rememberLazyListState()
                val anchor = remember(target) { FocusRequester() }
                // One cancellable focus/scroll effect follows the stable row key, including after Back.
                LaunchedEffect(target, grabbed, draft.keys, moveKey) {
                    val next = draft.keys.indexOf(moveKey)
                    if (next >= 0) {
                        if (listState.layoutInfo.visibleItemsInfo.none { it.key == moveKey }) {
                            listState.scrollToItem(next)
                        }
                        anchor.requestFocusAfterFrames()
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (grabbed) {
                        Icon(Icons.Default.KeyboardArrowUp, null, tint = Color(0xFFF3E5AB))
                        Icon(Icons.Default.KeyboardArrowDown, null, tint = Color(0xFFF3E5AB))
                    }
                    Text(stringResource(if (grabbed) R.string.signature_organize_moving else R.string.signature_organize_pick),
                        color = Color(0xFFF3E5AB), style = MaterialTheme.typography.labelLarge, maxLines = 2)
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = listState,
                    contentPadding = PaddingValues(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(draft.display(state.items) { it.key }, key = { it.key }) { item ->
                        val active = grabbed && moveKey == item.key
                        val shape = RoundedCornerShape(10.dp)
                        Row(Modifier.fillMaxWidth()
                            .animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = tween(160))
                            .alpha(if (grabbed && !active) .24f else 1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                if (!saving && !grabbed && !changed && stillCurrent()) {
                                    saving = true
                                    scope.launch {
                                        try {
                                            if (model.commitHomeVisibility(expected, draft, item.key, item.isDisabled, ::stillCurrent)) close()
                                            else failed = true
                                        } catch (error: CancellationException) { throw error }
                                        catch (_: Exception) { failed = true }
                                        finally { saving = false }
                                    }
                                }
                            }, enabled = !saving && !grabbed && !changed && item.disableKey == item.key) {
                                Icon(if (item.isDisabled) Icons.Default.VisibilityOff else Icons.Default.CheckCircle,
                                    contentDescription = stringResource(if (item.isDisabled) R.string.catalog_order_enable else R.string.catalog_order_disable),
                                    tint = if (item.isDisabled) Color(0xFF94A3B8) else Color(0xFF75C99A))
                            }
                            val canActivate = !saving && !item.isDisabled && item.disableKey == item.key && (!grabbed || active)
                            Card(onClick = {
                                if (canActivate && active) commit()
                                else if (canActivate && !active && stillCurrent()) {
                                    moveKey = item.key
                                    grabbed = true
                                }
                            }, modifier = Modifier.weight(1f)
                                .focusProperties { canFocus = canActivate }
                                .then(if (item.key == moveKey) Modifier.focusRequester(anchor) else Modifier)
                                .onPreviewKeyEvent { event ->
                                    if (!active) false
                                    else when (event.key) {
                                        Key.DirectionUp, Key.DirectionDown -> {
                                            if (event.type == KeyEventType.KeyDown && !saving && stillCurrent()) {
                                                draft = moveVisibleHomeRow(draft, moveKey, visibleKeys,
                                                    if (event.key == Key.DirectionUp) -1 else 1)
                                            }
                                            true
                                        }
                                        Key.DirectionLeft, Key.DirectionRight -> true
                                        else -> false
                                    }
                                },
                                shape = CardDefaults.shape(shape),
                                colors = CardDefaults.colors(containerColor = if (active) Color(0xFF202C3E) else Color(0xFF111827),
                                    focusedContainerColor = Color(0xFF202C3E)),
                                border = CardDefaults.border(
                                    border = Border(BorderStroke(if (active) 2.dp else 1.dp,
                                        if (active) Color(0xFFD4AF37) else Color(0xFF29374A)), shape = shape),
                                    focusedBorder = Border(BorderStroke(2.dp, Color(0xFFF3E5AB)), shape = shape)),
                                scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)) {
                                Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(item.catalogName, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                                            color = if (active) Color(0xFFF3E5AB) else Color.White,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (active) {
                                            Icon(Icons.Default.KeyboardArrowUp, null, tint = Color(0xFFD4AF37))
                                            Icon(Icons.Default.KeyboardArrowDown, null, tint = Color(0xFFD4AF37))
                                        }
                                    }
                                    HomeOrderCoverStrip(coversByKey[item.key].orEmpty())
                                }
                            }
                        }
                    }
                }
            }
            if (!choosingFilter && !changed && !grabbed) {
                if (included != null) {
                    PanelActionRow(stringResource(if (included) R.string.danplus_theme_mosaic_remove else R.string.danplus_theme_mosaic_add),
                        { mosaic = included }, enabled = !saving)
                }
                if (visibility != null && scout?.isCurrentVisibility(visibility) == true) {
                    PanelActionRow(stringResource(R.string.library_watched_filter_watched), { choosingFilter = true },
                        enabled = !saving)
                }
            } else if (!choosingFilter && !grabbed) {
                val label = when {
                    hide -> R.string.dp401_hide_confirm
                    mosaic != null -> R.string.dp401_theme_confirm
                    expected.followAddonsOrder -> R.string.dp401_manual
                    else -> R.string.action_save
                }
                PanelActionRow(stringResource(label), ::commit, enabled = !saving)
            }
        }
        if (!grabbed) PanelActionRow(stringResource(R.string.action_cancel), ::back, enabled = !saving, focusRequester = cancel)
        LaunchedEffect(hide, mosaic, obsolete, failed, choosingFilter) {
            if (hide || mosaic != null || obsolete || failed || choosingFilter) {
                withFrameNanos { }
                runCatching { cancel.requestFocus() }
            }
        }
    }
}

@Composable
internal fun homePersonalPicker(item: MetaPreview, origin: String): (() -> Unit)? {
    val controller = hiltViewModel<PosterOptionsViewModel>().controller
    val state by controller.state.collectAsStateWithLifecycle()
    DisposableEffect(controller, item, origin) {
        controller.show(item, origin)
        onDispose { controller.dismiss() }
    }
    if (!state.personalCollectionAvailable || state.originalItemId != item.id) return null
    state.personalCollectionPicker?.let { picker ->
        PersonalCollectionsDialog(picker, controller::togglePersonalCollection, controller::dismissPersonalCollections,
            controller::createPersonalCollectionDestination, controller::refreshPersonalCollections,
            controller::changePersonalAutomaticExclusion, onLocate = null)
    }
    return controller::openPersonalCollections
}
