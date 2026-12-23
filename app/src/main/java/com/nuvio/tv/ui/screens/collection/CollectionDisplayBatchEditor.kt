package com.nuvio.tv.ui.screens.collection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.tv.material3.*
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.Collection
import com.nuvio.tv.domain.model.CollectionCardFormat
import com.nuvio.tv.domain.model.FolderViewMode
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun CollectionDisplayBatchEditor(
    collections: List<Collection>,
    initialSelection: Set<String>,
    onCancel: () -> Unit,
    onApply: suspend (Set<String>, FolderViewMode?, CollectionCardFormat?) -> Result<Int>,
    onDone: () -> Unit
) {
    var selection by remember(initialSelection) { mutableStateOf(initialSelection) }
    var layout by remember { mutableStateOf<FolderViewMode?>(null) }
    var format by remember { mutableStateOf<CollectionCardFormat?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val visibleIds = collections.map { it.id }.toSet()
    val selectedIds = selection.intersect(visibleIds)
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { firstFocus.requestFocus() } }
    BackHandler { if (!busy) onCancel() }
    Column(
        Modifier.fillMaxSize().padding(NuvioTheme.spacing.xxxl),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
    ) {
        Text(stringResource(R.string.danplus_collection_quick_display), style = MaterialTheme.typography.headlineMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
            Button(
                onClick = { selection = if (selectedIds == visibleIds) emptySet() else visibleIds },
                enabled = !busy && visibleIds.isNotEmpty(),
                modifier = Modifier.focusRequester(firstFocus)
            ) {
                Text(stringResource(if (selectedIds == visibleIds && visibleIds.isNotEmpty()) R.string.danplus_collection_unselect_all else R.string.danplus_collection_select_all))
            }
            Text(stringResource(R.string.danplus_collection_selected_count, selectedIds.size))
            Button(onClick = onCancel, enabled = !busy) { Text(stringResource(R.string.collections_cancel)) }
            Button(
                enabled = !busy && selectedIds.isNotEmpty() && (layout != null || format != null),
                onClick = {
                    busy = true
                    failed = false
                    scope.launch {
                        val result = onApply(selectedIds, layout, format)
                        busy = false
                        if (result.isSuccess) onDone() else failed = true
                    }
                }
            ) { Text(stringResource(R.string.danplus_collection_apply)) }
        }
        if (failed) Text(stringResource(R.string.danplus_collection_batch_failed), color = NuvioTheme.colors.Error)
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xl)) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
                items(collections, key = { it.id }) { collection ->
                    val checked = collection.id in selectedIds
                    BatchChoice(collection.title, checked, !busy, Modifier.fillMaxWidth(), multi = true) {
                        selection = if (checked) selection - collection.id else selection + collection.id
                    }
                }
            }
            LazyColumn(Modifier.weight(1.2f), verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
                item { Text(stringResource(R.string.collections_editor_view_mode), style = MaterialTheme.typography.titleMedium) }
                item {
                    BatchChoice(stringResource(R.string.danplus_collection_keep), layout == null, !busy) { layout = null }
                }
                val layouts = listOf(
                    FolderViewMode.TABBED_GRID to R.string.collections_editor_view_mode_tabs,
                    FolderViewMode.ROWS to R.string.collections_editor_view_mode_rows,
                    FolderViewMode.FOLLOW_LAYOUT to R.string.collections_editor_view_mode_follow,
                    FolderViewMode.PREVIEW_GRID to R.string.dan_folder_preview_grid,
                    FolderViewMode.SHOWCASE to R.string.dan_folder_showcase,
                    FolderViewMode.SIGNATURE to R.string.dan_folder_signature
                )
                items(layouts) { (value, label) ->
                    BatchChoice(stringResource(label), layout == value, !busy) { layout = value }
                }
                item { Text(stringResource(R.string.danplus_collection_card_format), style = MaterialTheme.typography.titleMedium) }
                item { BatchChoice(stringResource(R.string.danplus_collection_keep), format == null, !busy) { format = null } }
                val formats = listOf(
                    CollectionCardFormat.INHERIT to R.string.danplus_collection_format_inherit,
                    CollectionCardFormat.NATIVE to R.string.danplus_collection_format_native,
                    CollectionCardFormat.PORTRAIT to R.string.danplus_collection_format_portrait,
                    CollectionCardFormat.LANDSCAPE to R.string.danplus_collection_format_landscape
                )
                items(formats) { (value, label) ->
                    BatchChoice(stringResource(label), format == value, !busy) { format = value }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun BatchChoice(label: String, checked: Boolean, enabled: Boolean, modifier: Modifier = Modifier.fillMaxWidth(), multi: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { role = if (multi) Role.Checkbox else Role.RadioButton; selected = checked },
        colors = ButtonDefaults.colors(
            containerColor = if (checked) NuvioTheme.colors.Secondary.copy(alpha = 0.3f) else NuvioTheme.colors.BackgroundCard,
            contentColor = NuvioTheme.colors.TextPrimary,
            focusedContainerColor = NuvioTheme.colors.FocusBackground,
            focusedContentColor = NuvioTheme.colors.Primary
        )
    ) { Text(if (checked) "✓  $label" else label) }
}
