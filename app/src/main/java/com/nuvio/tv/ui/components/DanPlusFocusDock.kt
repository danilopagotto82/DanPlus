package com.nuvio.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.nuvio.tv.domain.model.MetaPreview

@Composable
internal fun DanPlusFocusDock(item: MetaPreview, artwork: BrowseArtwork, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val tones = com.nuvio.tv.ui.v2.appearance.cinematicTones()
    val shape = RoundedCornerShape(14.dp)
    val details = artwork.details
    val displayTitle = details?.title ?: item.name
    val logo = artwork.logo ?: item.logo?.takeIf { it.isNotBlank() && displayTitle == item.name }
    val originalLogo = artwork.originalLogo ?: item.logo?.takeIf { it.isNotBlank() && displayTitle == item.name && it != logo }
    val logoRequest = remember(context, logo, originalLogo) {
        logo?.let { url ->
            ImageRequest.Builder(context).data(url).size(320, 108).apply {
                originalLogo?.takeIf { it != url }?.let {
                    memoryCacheKeyExtras(mapOf(com.nuvio.tv.core.image.CustomPosterFallbackInterceptor.FALLBACK_URL_KEY to it))
                }
            }.build()
        }
    }
    var logoLoaded by remember(item.id, item.apiType, logoRequest) { mutableStateOf(false) }
    val displayItem = item.copy(
        description = details?.description?.takeIf(String::isNotBlank) ?: item.description,
        releaseInfo = details?.releaseYear ?: item.releaseInfo,
        runtime = details?.runtimeMinutes?.takeIf { it > 0 }?.toString() ?: item.runtime,
        imdbRating = item.imdbRating?.takeIf { it.isFinite() && it > 0f } ?: details?.rating,
        ageRating = artwork.ageRating ?: item.ageRating,
        genres = details?.genres.orEmpty().ifEmpty { item.genres },
        status = details?.status ?: item.status,
        seasonCount = details?.seasonCount?.takeIf { it > 0 } ?: item.seasonCount
    )
    Box(
        modifier.fillMaxWidth().padding(bottom = 12.dp).heightIn(min = 118.dp)
            .clip(shape).background(tones.surfaceBrush(tones.opacity)).border(1.dp, Color.White.copy(alpha = .16f), shape)
    ) {
        Column(
            modifier = Modifier.align(Alignment.CenterStart).fillMaxWidth(.94f)
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (logoRequest != null) {
                Box(Modifier.widthIn(max = 260.dp).fillMaxWidth().heightIn(min = 38.dp), contentAlignment = Alignment.CenterStart) {
                    if (!logoLoaded) Text(displayTitle, color = Color.White, style = MaterialTheme.typography.titleLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    AsyncImage(logoRequest, displayTitle, Modifier.matchParentSize(), contentScale = ContentScale.Fit,
                        alignment = Alignment.CenterStart, onSuccess = { logoLoaded = true }, onError = { logoLoaded = false })
                }
            } else {
                Text(displayTitle, color = Color.White, style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            MediaMetadataChips(displayItem, episodeCount = details?.episodeCount,
                lastAirYear = details?.lastAirYear, onArtwork = true, includeGenres = true,
                showSeriesStatus = false, formatGenreLabels = details?.genres.isNullOrEmpty())
            displayItem.description?.takeIf(String::isNotBlank)?.let {
                AutoScrollingText(it, color = Color.White, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3, autoScrollEnabled = true)
            }
        }
    }
}
