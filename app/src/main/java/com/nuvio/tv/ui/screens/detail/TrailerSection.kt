package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.nuvio.tv.ui.components.FocusMarqueeText
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.data.trailer.OfficialTrailerQuota
import com.nuvio.tv.data.trailer.OfficialYoutubeUsage
import com.nuvio.tv.data.trailer.OfficialYoutubeOutcome
import com.nuvio.tv.ui.screens.settings.youtubeOutcomeRes
import kotlinx.coroutines.delay
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.CardDepthSurface
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.MetaTrailer
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.components.rememberScaledPosterCardStyle

@Composable
internal fun DetailCatalogStatus(
    label: String,
    sectionFocusRequester: FocusRequester,
    up: FocusRequester,
    down: FocusRequester?
) {
    val generic = stringResource(R.string.official_youtube_search_failed)
    val detail = if (label == generic) officialYoutubeFailureLabel() else label
    Text(detail, color = NuvioTheme.colors.TextSecondary,
        modifier = Modifier.padding(start = detailStartInset, top = 12.dp, bottom = 12.dp)
            .focusRequester(sectionFocusRequester)
            .focusProperties { this.up = up; this.down = down ?: FocusRequester.Default }
            .focusable())
}
@Composable
internal fun officialYoutubeFailureLabel(): String {
    val context = LocalContext.current.applicationContext
    var usage by remember(context) { mutableStateOf<OfficialYoutubeUsage?>(null) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(context) {
        while (true) {
            usage = OfficialTrailerQuota.snapshot(context)
            now = System.currentTimeMillis()
            delay(3000)
        }
    }
    val buckets = listOfNotNull(usage?.searches,usage?.details)
    val block = buckets.filter { it.blockedUntilMs > now }.maxByOrNull { it.blockedUntilMs }
    val failure = block?.last ?: buckets.mapNotNull { it.last }
        .filter { it.outcome != OfficialYoutubeOutcome.CONNECTED }.maxByOrNull { it.atMs }
    val effective = if (block != null && (failure == null || failure.outcome == OfficialYoutubeOutcome.CONNECTED))
        OfficialYoutubeOutcome.LOCAL_LIMIT else failure?.outcome
    val label = stringResource(effective?.let { youtubeOutcomeRes(it) } ?: R.string.official_youtube_search_failed)
    return if (block != null) {
        val minutes = ((block.blockedUntilMs-now+59_999L)/60_000L).coerceAtLeast(1L)
        label+" "+stringResource(R.string.official_youtube_usage_wait,(minutes/60).toInt(),(minutes%60).toInt())
    } else label
}
private data class TrailerListItem(
    val trailer: MetaTrailer,
    val preview: MetaPreview
)

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun TrailerSection(
    trailers: List<MetaTrailer>,
    listState: LazyListState,
    posterCardCornerRadius: Dp = NuvioTheme.spacing.md,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    sectionFocusRequester: FocusRequester? = null,
    restoreTrailerId: String? = null,
    restoreFocusToken: Int = 0,
    lastFocusedTrailerId: String? = null,
    onLastFocusedTrailerIdChange: (String) -> Unit = {},
    onRestoreFocusHandled: () -> Unit = {},
    onTrailerFocused: (MetaTrailer) -> Unit = {},
    onTrailerClick: (MetaTrailer) -> Unit,
    windowResetKey: String? = null,
    metadataOnlyIds: Set<String> = emptySet(),
    groupLabels: Map<String, String> = emptyMap(),
    onPreviewChanged: (String?) -> Unit = {}
) {
    if (trailers.isEmpty()) return

    val latestPreview by rememberUpdatedState(onPreviewChanged)
    DisposableEffect(windowResetKey) { onDispose { latestPreview(null) } }
    val trailerFallbackTitle = stringResource(R.string.detail_tab_trailer)
    val metadataOnlyLabel = stringResource(R.string.detail_extra_reference_pending)
    val trailerItems = remember(trailers, trailerFallbackTitle, metadataOnlyIds, metadataOnlyLabel) {
        trailers.mapNotNull { trailer ->
            val ytId = trailer.ytId?.trim().orEmpty()
            if (ytId.isBlank()) return@mapNotNull null
            val title = trailer.name?.takeIf { it.isNotBlank() }
                ?: ytId.takeIf { trailer.source == "Cinetab" }
                ?: trailer.type?.takeIf { it.isNotBlank() }
                ?: trailerFallbackTitle
            val subtitle = buildList {
                if (trailer.source == "Cinetab") add("Cinetab")
                trailer.type?.takeIf { it.isNotBlank() }?.let(::add)
                if (ytId in metadataOnlyIds) add(metadataOnlyLabel)
                else trailer.lang?.takeIf { it.isNotBlank() }?.uppercase()?.let(::add)
            }.joinToString(" • ")

            TrailerListItem(
                trailer = trailer,
                preview = MetaPreview(
                    id = ytId,
                    type = ContentType.MOVIE,
                    name = title,
                    poster = if (ytId in metadataOnlyIds) null else com.nuvio.tv.data.trailer.officialTrailerThumbnail(ytId),
                    posterShape = PosterShape.LANDSCAPE,
                    background = null,
                    logo = null,
                    description = null,
                    releaseInfo = subtitle.ifBlank { null },
                    imdbRating = null,
                    genres = emptyList(),
                    trailerYtIds = listOf(ytId),
                    trailers = listOf(trailer)
                )
            )
        }
    }

    if (trailerItems.isEmpty()) return

    val trailerIds = remember(trailerItems) { trailerItems.map { it.preview.id } }
    listState.keepDetailRowWindow(
        itemIds = trailerIds,
        lazyKeyAt = { index ->
            trailerItems.getOrNull(index)?.let { previewRowLazyKey(index, it.preview.id, it.preview.name) }
        },
        resetKey = windowResetKey
    )

    val firstItemFocusRequester = remember { FocusRequester() }
    val restoreFocusRequester = remember { FocusRequester() }
    val itemFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val lastFocusedRequester = remember(lastFocusedTrailerId, trailerItems, restoreTrailerId) {
        when {
            lastFocusedTrailerId == null -> firstItemFocusRequester
            lastFocusedTrailerId == restoreTrailerId -> restoreFocusRequester
            lastFocusedTrailerId == trailerItems.firstOrNull()?.preview?.id -> firstItemFocusRequester
            else -> itemFocusRequesters.getOrPut(lastFocusedTrailerId) { FocusRequester() }
        }
    }

    LaunchedEffect(trailerItems) {
        val validIds = trailerItems.mapTo(mutableSetOf()) { it.preview.id }
        itemFocusRequesters.keys.retainAll(validIds)
    }

    val suppressRestoreScroll = !restoreTrailerId.isNullOrBlank() && restoreFocusToken > 0
    var restorePending by remember(restoreTrailerId, restoreFocusToken) {
        mutableStateOf(suppressRestoreScroll)
    }
    var placedFocused by remember(restoreTrailerId, restoreFocusToken) { mutableStateOf(false) }
    LaunchedEffect(restoreFocusToken, restoreTrailerId, trailerItems) {
        if (restoreFocusToken <= 0 || restoreTrailerId.isNullOrBlank()) return@LaunchedEffect
        if (trailerItems.none { it.preview.id == restoreTrailerId }) return@LaunchedEffect
        restoreFocusRequester.requestFocusAfterFrames(frames = 0)
    }
    val restoreNoScrollResponder = remember {
        object : BringIntoViewResponder {
            override fun calculateRectForParent(localRect: Rect): Rect = Rect.Zero
            override suspend fun bringChildIntoView(localRect: () -> Rect?) {}
        }
    }
    val restoreItemModifier = if (suppressRestoreScroll) {
        Modifier.bringIntoViewResponder(restoreNoScrollResponder)
    } else {
        Modifier
    }

    val landscapeStyle = rememberScaledPosterCardStyle(remember(posterCardCornerRadius) {
        PosterCardStyle(
            width = 260.dp,
            height = 146.dp,
            cornerRadius = posterCardCornerRadius,
            focusedBorderWidth = NuvioTheme.spacing.xxs,
            focusedScale = 1.02f
        )
    })

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.sm)
    ) {
        LazyRow(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (sectionFocusRequester != null) Modifier.focusRequester(sectionFocusRequester) else Modifier)
                .onFocusChanged { if (!it.hasFocus) latestPreview(null) }
                .focusRestorer {
                    when {
                        restorePending -> restoreFocusRequester
                        else -> lastFocusedRequester
                    }
                }
                .focusGroup(),
            contentPadding = PaddingValues(start = detailStartInset, end = NuvioTheme.spacing.xxxl, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            itemsIndexed(
                items = trailerItems,
                key = { index, item -> previewRowLazyKey(index, item.preview.id, item.preview.name) }
            ) { index, item ->
                val isRestoreTarget = item.preview.id == restoreTrailerId
                val isFirstItem = index == 0
                val focusRequester = when {
                    isRestoreTarget && restoreFocusToken > 0 -> restoreFocusRequester
                    isFirstItem -> firstItemFocusRequester
                    else -> remember(item.preview.id) {
                        itemFocusRequesters.getOrPut(item.preview.id) { FocusRequester() }
                    }
                }

                var cardFocused by remember(item) { mutableStateOf(false) }
                val group = groupLabels[item.preview.id]
                val previousGroup = trailerItems.getOrNull(index - 1)?.let { groupLabels[it.preview.id] }
                val startsGroup = group != null && group != previousGroup
                Row {
                    if (startsGroup && index > 0) {
                        Box(Modifier.padding(end = 8.dp).width(1.dp)
                            .height(landscapeStyle.height + 24.dp).background(NuvioTheme.colors.TextTertiary.copy(alpha = 0.35f)))
                    }
                Column(
                    modifier = restoreItemModifier.onFocusChanged { cardFocused = it.hasFocus }.then(
                        if (isRestoreTarget && suppressRestoreScroll) {
                            Modifier.onPlaced {
                                if (placedFocused) return@onPlaced
                                placedFocused = true
                                runCatching { focusRequester.requestFocus() }
                            }
                        } else {
                            Modifier
                        }
                    )
                ) {
                    if (groupLabels.isNotEmpty()) {
                        Text(if (startsGroup) group.orEmpty() else "",
                            color = NuvioTheme.colors.TextSecondary,
                            style = MaterialTheme.typography.labelMedium, maxLines = 1,
                            modifier = Modifier.width(landscapeStyle.width).height(24.dp))
                    }
                    GridContentCard(
                        item = item.preview,
                        onClick = { onTrailerClick(item.trailer) },
                        posterCardStyle = landscapeStyle,
                        showLabel = true,
                        imageCrossfade = true,
                        focusRequester = focusRequester,
                        upFocusRequester = upFocusRequester,
                        downFocusRequester = downFocusRequester,
                        depthSurface = CardDepthSurface.TRAILERS,
                        onFocused = {
                            onLastFocusedTrailerIdChange(item.preview.id)
                            onTrailerFocused(item.trailer)
                            latestPreview(item.preview.poster)
                            if (isRestoreTarget && restoreFocusToken > 0) {
                                restorePending = false
                                onRestoreFocusHandled()
                            }
                        }
                    )

                    val subtitle = item.preview.releaseInfo
                    if (!subtitle.isNullOrBlank()) {
                        FocusMarqueeText(
                            text = subtitle,
                            focused = cardFocused,
                            style = MaterialTheme.typography.bodySmall,
                            color = NuvioTheme.colors.TextTertiary,
                            modifier = Modifier
                                .width(landscapeStyle.width)
                                .padding(start = NuvioTheme.spacing.xxs, end = NuvioTheme.spacing.xxs, top = NuvioTheme.spacing.xxs)
                        )
                    }
                }
                }
            }
        }
    }
}
