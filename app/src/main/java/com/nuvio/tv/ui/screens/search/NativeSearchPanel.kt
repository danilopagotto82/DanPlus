package com.nuvio.tv.ui.screens.search

import com.nuvio.tv.core.ordemcerta.searchUniverses
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.theme.NuvioTheme
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.nuvio.tv.R

@OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
@Composable
internal fun SearchSourcePicker(source: SearchSource, tmdbFirst: Boolean, firstFocus: FocusRequester,
    onEvent: (SearchEvent) -> Unit, availability: SearchSourceAvailability = SearchSourceAvailability()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 52.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val options = listOf(SearchSource.TMDB, SearchSource.ADDONS, SearchSource.BOTH).filter(availability::allows)
        options.forEach { option ->
            val label = when (option) {
                SearchSource.ADDONS -> "Addons"
                SearchSource.TMDB -> "TMDB"
                SearchSource.BOTH -> stringResource(R.string.dp401_both)
            }
            Button(modifier = if (option == options.first()) Modifier.focusRequester(firstFocus) else Modifier,
                onClick = { onEvent(SearchEvent.SelectSource(option)) }) {
                Text(if (option == source) "✓ $label" else label)
            }
        }
        if (source == SearchSource.BOTH) {
            Button(onClick = { onEvent(SearchEvent.ReverseSourceOrder) }) {
                Text(stringResource(if (tmdbFirst) R.string.dp401_tmdb_first else R.string.dp401_addons_first))
            }
        }
    }
}

@OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
@Composable
internal fun NativeSearchPanel(
    state: NativeSearchState,
    posterCardStyle: PosterCardStyle,
    showPosterLabels: Boolean,
    isTitleWatched: (NativeSearchHit.Title) -> Boolean,
    onEvent: (SearchEvent) -> Unit,
    restoreKey: String? = null,
    onRestore: (Boolean) -> Unit = {},
    onGridFocusChanged: (Boolean) -> Unit = {},
    onHit: (NativeSearchHit) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 52.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NativeSearchScope.entries.forEach { scope ->
                val label = stringResource(when (scope) {
                    NativeSearchScope.MOVIES -> R.string.danplus_search_movies
                    NativeSearchScope.SERIES -> R.string.danplus_search_series
                    NativeSearchScope.PEOPLE -> R.string.danplus_search_people
                    NativeSearchScope.COLLECTIONS -> R.string.danplus_search_collections
                })
                Button(
                    onClick = { onEvent(SearchEvent.SelectNativeScope(scope)) }
                ) { Text(if (scope == state.scope) "✓ $label" else label) }
            }
        }
        state.openedCollection?.let { collection ->
            Text(collection.label)
            Button(onClick = { onEvent(SearchEvent.CloseNativeCollection) }) {
                Text(stringResource(R.string.danplus_search_back_to_collections))
            }
        }
        if (UNIVERSAL_SEARCH_HOMOLOGATED && com.nuvio.tv.core.ordemcerta.ORDEM_CERTA_NATIVE_HOMOLOGATED &&
            !state.blocked && state.profile != null && state.profile.limit == null && state.openedCollection == null &&
            state.query.isNotBlank()) {
            val session = com.nuvio.tv.ui.screens.ordemcerta.ocAdmittedEntry("menu", "", "")
            if (session != null && session.profileId == state.profile.id.toString() &&
                session.profileRevision == state.profile.revision && session.historyGeneration == state.profile.generation) {
                val matches = androidx.compose.runtime.remember(session, state.query) { session.searchUniverses(state.query) }
                val open = com.nuvio.tv.ui.screens.ordemcerta.LocalOcOpenEntry.current
                if (matches.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(matches, key = { it.id }) { card ->
                        Button(onClick = { open("search", card.id, "") }) {
                            Text("Ordem Certa · ${card.title}", maxLines = 1)
                        }
                    }
                }
            }
        }
        val hits: List<NativeSearchHit> = if (state.openedCollection == null) state.items else state.collectionItems
        if (state.blocked) Text(stringResource(R.string.danplus_search_blocked))
        if (state.loading) Text(stringResource(R.string.danplus_search_loading))
        if (state.failed) {
            Button(onClick = { onEvent(SearchEvent.RetryNativeSearch) }) {
                Text(stringResource(R.string.danplus_search_retry))
            }
        }
        if (!state.loading && !state.failed && !state.blocked && state.query.isNotBlank() && hits.isEmpty()) {
            Text(stringResource(R.string.danplus_search_empty))
        }
        val rowState = rememberLazyListState()
        val gridState = rememberLazyGridState()
        val posterGrid = hits.isNotEmpty() && !com.nuvio.tv.ui.components.LocalLandscapePosterMode.current &&
            hits.all { it is NativeSearchHit.Title && it.item.posterShape == com.nuvio.tv.domain.model.PosterShape.POSTER }
        val restoreFocus = remember(restoreKey) { FocusRequester() }
        LaunchedEffect(restoreKey, hits, posterGrid) {
            if (restoreKey != null) {
                val index = hits.indexOfFirst { it.key == restoreKey }
                if (index >= 0) {
                    if (posterGrid) gridState.scrollToItem(index) else rowState.scrollToItem(index)
                    repeat(2) { withFrameNanos { } }
                }
                val focused = index >= 0 && runCatching { restoreFocus.requestFocus() }.getOrDefault(false)
                onRestore(focused)
            }
        }
        if (posterGrid) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val gap = 10.dp
                val width = ((maxWidth - gap * 5) / 6).coerceAtLeast(1.dp)
                val style = posterCardStyle.copy(width = width, height = width * 1.5f)
                val total = hits.size + if (state.hasMore && state.openedCollection == null && !state.loading) 1 else 0
                val rows = ((total + 5) / 6).coerceIn(1, 3)
                val height = (style.height + if (showPosterLabels) 48.dp else 12.dp) * rows + gap * (rows - 1)
                LazyVerticalGrid(columns = GridCells.Fixed(6), state = gridState, modifier = Modifier.height(height).onFocusChanged { onGridFocusChanged(it.hasFocus) },
                    horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap),
                    contentPadding = PaddingValues(vertical = 4.dp)) {
                    gridItems(hits, key = { it.key }) { hit ->
                        if (hit is NativeSearchHit.Title) com.nuvio.tv.ui.components.ContentCard(
                            item = hit.item, onClick = { onHit(hit) }, modifier = Modifier.padding(top = 3.dp),
                            posterCardStyle = style, showLabels = showPosterLabels, isWatched = isTitleWatched(hit),
                            onFocus = { if (hits.indexOf(hit) in 0..5 && (gridState.firstVisibleItemIndex != 0 || gridState.firstVisibleItemScrollOffset != 0)) gridState.requestScrollToItem(0, 0) },
                            focusRequester = if (hit.key == restoreKey) restoreFocus else null
                        )
                    }
                    if (state.hasMore && state.openedCollection == null && !state.loading) item(key = "more_native") {
                        Button(onClick = { onEvent(SearchEvent.LoadNextNativePage) }) {
                            Text(stringResource(R.string.danplus_search_more))
                        }
                    }
                }
            }
        } else LazyRow(state = rowState, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(hits, key = { it.key }) { hit ->
                val focus = if (hit.key == restoreKey) Modifier.focusRequester(restoreFocus) else Modifier
                if (hit is NativeSearchHit.Title) {
                    com.nuvio.tv.ui.components.ContentCard(
                        item = hit.item, onClick = { onHit(hit) },
                        modifier = Modifier.padding(top = 3.dp),
                        posterCardStyle = posterCardStyle,
                        showLabels = showPosterLabels,
                        isWatched = isTitleWatched(hit),
                        focusRequester = if (hit.key == restoreKey) restoreFocus else null
                    )
                } else {
                    Column(Modifier.width(posterCardStyle.width)) {
                        Card(onClick = { onHit(hit) },
                            modifier = focus.size(posterCardStyle.width, posterCardStyle.height),
                            shape = CardDefaults.shape(RoundedCornerShape(posterCardStyle.cornerRadius))) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                val images = hit.previewImages()
                                var imageIndex by remember(hit.key, images) { mutableIntStateOf(0) }
                                val image = images.getOrNull(imageIndex)
                                if (image != null) {
                                    val context = LocalContext.current
                                    val request = remember(context, image) {
                                        coil3.request.ImageRequest.Builder(context).data(image)
                                            .diskCachePolicy(coil3.request.CachePolicy.DISABLED).build()
                                    }
                                    coil3.compose.AsyncImage(model = request, contentDescription = hit.label,
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                        onError = { if (images.getOrNull(imageIndex) == image) imageIndex++ })
                                } else Text(stringResource(R.string.cw_no_artwork),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = NuvioTheme.colors.TextSecondary, modifier = Modifier.padding(8.dp))
                            }
                        }
                        Text(hit.label, modifier = Modifier.padding(top = NuvioTheme.spacing.sm),
                            style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (state.hasMore && state.openedCollection == null && !state.loading) {
                item(key = "more_native") {
                    Button(onClick = { onEvent(SearchEvent.LoadNextNativePage) }) {
                        Text(stringResource(R.string.danplus_search_more))
                    }
                }
            }
        }
    }
}

internal fun nativePosterScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
    when {
        containerSize <= 0f || size <= 0f -> 0f
        offset >= 0f && offset + size <= containerSize -> 0f
        offset < 0f -> offset
        else -> offset + size - containerSize
    }
