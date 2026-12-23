@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.collection

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.nuvio.tv.R
import com.nuvio.tv.core.image.sizedHomeArtworkUrl
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.CollectionFeatureArtwork
import com.nuvio.tv.ui.components.MediaSynopsis
import com.nuvio.tv.ui.components.MediaGenres
import com.nuvio.tv.ui.components.MediaMetadataChips
import com.nuvio.tv.ui.screens.scout.ScoutChip
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.localizedContentType
import com.nuvio.tv.ui.v2.appearance.cinematicTones

@Composable
internal fun FolderSidePreview(
    item: MetaPreview?,
    credits: FolderPreviewCredits?,
    modifier: Modifier = Modifier
) {
    val colors = NuvioTheme.colors
    val tones = cinematicTones()
    val shape = RoundedCornerShape(NuvioTheme.radii.lg)
    val description = item?.description?.takeIf(String::isNotBlank)
    BoxWithConstraints(
        modifier.clip(shape)
            .background(tones.surfaceBrush(tones.opacity))
            .border(1.dp, colors.TextPrimary.copy(alpha = .17f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        if (item == null) return@BoxWithConstraints
        val compact = maxHeight < 370.dp
        val portraits = remember(item, credits) {
            folderPortraits(credits, item.director.firstOrNull(String::isNotBlank)?.takeIf { item.apiType == "movie" })
        }
        Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 9.dp)) {
            FolderTitleArtwork(item, logoHeight = if (compact) 48.dp else 76.dp,
                centered = true, preferredLogo = credits?.logo)
            FolderPreviewDivider()
            MediaMetadataChips(item, episodeCount = credits?.episodeCount, filmHours = true)
            MediaGenres(item.genres.ifEmpty { listOf(localizedContentType(item.apiType)) })
            FolderPreviewDivider()
            if (description != null) {
                Box(Modifier.weight(1f, fill = true).fillMaxWidth()) {
                    MediaSynopsis(item.name, description, maxLines = if (compact) 4 else 6,
                        style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Box(Modifier.weight(1f))
            }
            if (portraits.isNotEmpty()) {
                FolderPreviewDivider()
                Text(stringResource(R.string.danplus_folder_direction_cast), color = colors.TextPrimary,
                    style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    portraits.forEach { portrait ->
                        val person = portrait.member
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                val portraitSize = maxWidth.coerceAtMost(if (compact) 46.dp else 72.dp)
                                Box(Modifier.size(portraitSize).clip(CircleShape)
                                    .background(colors.TextPrimary.copy(alpha = .10f))
                                    .border(1.dp, colors.TextPrimary.copy(alpha = .30f), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Person, null, Modifier.size(22.dp), tint = colors.TextSecondary)
                                    AsyncImage(
                                        model = person.photo?.takeIf(String::isNotBlank)
                                            ?.replace("https://image.tmdb.org/t/p/w500/", "https://image.tmdb.org/t/p/w185/"),
                                        contentDescription = null, modifier = Modifier.matchParentSize(),
                                        contentScale = ContentScale.Crop, alignment = Alignment.TopCenter
                                    )
                                }
                            }
                            Text(person.name, color = colors.TextPrimary, style = MaterialTheme.typography.labelMedium,
                                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(stringResource(portrait.role),
                                color = if (portrait.role == R.string.danplus_folder_actor) colors.TextSecondary else Color(0xFFE6BC68),
                                style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderPreviewDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(NuvioTheme.colors.TextSecondary.copy(alpha = .22f)))
}

@Composable
internal fun FolderShowcase(
    item: MetaPreview,
    addon: String,
    onWatch: (MetaPreview, String) -> Unit,
    onOpen: (MetaPreview, String) -> Unit,
    actionFocus: FocusRequester,
    returnFocus: FocusRequester?,
    signatureTitle: String? = null,
    signatureBackdrop: String? = null,
    signatureLogo: String? = null,
    signatureDescription: String? = null
) {
    val colors = NuvioTheme.colors
    val tones = cinematicTones()
    val context = LocalContext.current
    val shape = RoundedCornerShape(NuvioTheme.radii.xl)
    val personal = com.nuvio.tv.ui.components.rememberPersonalArtwork(item.id,item.type,item.imdbId)
    val originalBackdrop = item.backdropUrl?.takeIf(String::isNotBlank)
    val image = personal.collectionBackdrop(signatureBackdrop,originalBackdrop)
    val request = remember(context, image, originalBackdrop) {
        image?.let { url ->
            ImageRequest.Builder(context).data(sizedHomeArtworkUrl(url, 780)).size(780, 440).apply {
                originalBackdrop?.takeIf { it != url }?.let {
                    memoryCacheKeyExtras(mapOf(com.nuvio.tv.core.image.CustomPosterFallbackInterceptor.FALLBACK_URL_KEY to sizedHomeArtworkUrl(it, 780)))
                }
            }.build()
        }
    }
    Box(
        Modifier.fillMaxWidth().padding(horizontal = NuvioTheme.spacing.xxxl)
            .height(if (signatureTitle != null) 300.dp else 270.dp).clip(shape).background(tones.base)
            .border(1.dp, colors.Secondary.copy(alpha = .35f), shape)
    ) {
        CollectionFeatureArtwork(request, tones.base,
            Modifier.align(Alignment.CenterEnd).fillMaxWidth(.82f).fillMaxHeight())
        Box(Modifier.matchParentSize()
            .background(Brush.horizontalGradient(
                0f to tones.base, .36f to tones.base.copy(alpha = .82f), .68f to tones.base.copy(alpha = .70f),
                .88f to tones.base.copy(alpha = .10f), 1f to Color.Transparent
            ))
            .background(Brush.verticalGradient(
                0f to tones.top.copy(alpha = .13f), .44f to Color.Transparent, 1f to tones.base.copy(alpha = .76f)
            )))
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
        ) {
            Column(Modifier.fillMaxWidth(.68f), verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                if (signatureTitle != null) {
                    val thematicLogo = signatureLogo?.takeIf(String::isNotBlank)
                    var themeLogoLoaded by remember(thematicLogo) { mutableStateOf(false) }
                    Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.CenterStart) {
                        if (!themeLogoLoaded) Text(signatureTitle, color = colors.Secondary,
                            style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (thematicLogo != null) AsyncImage(model = thematicLogo, contentDescription = signatureTitle,
                            modifier = Modifier.matchParentSize(), contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart, onSuccess = { themeLogoLoaded = true }, onError = { themeLogoLoaded = false })
                    }
                    signatureDescription?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = Color.White, style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Text(item.name, color = Color.White, style = MaterialTheme.typography.titleLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else FolderTitleArtwork(item, logoHeight = 64.dp)
                MediaMetadataChips(item, onArtwork = true)
                MediaGenres(item.genres, onArtwork = true)
                item.description?.takeIf { signatureTitle == null && it.isNotBlank() }?.let {
                    MediaSynopsis(item.name, it, color = Color.White)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                if (item.apiType == "movie" || item.apiType == "series" || item.apiType == "tv") {
                    ScoutChip(stringResource(R.string.dan_folder_watch), onClick = { onWatch(item, addon) }, primary = false,
                        modifier = Modifier.focusRequester(actionFocus).focusProperties { down = returnFocus ?: FocusRequester.Default })
                }
                val playable = item.apiType in listOf("movie", "series", "tv")
                ScoutChip(stringResource(R.string.tmdb_details_title), onClick = { onOpen(item, addon) },
                    modifier = (if (playable) Modifier else Modifier.focusRequester(actionFocus))
                        .focusProperties { down = returnFocus ?: FocusRequester.Default })
            }
        }
    }
}

@Composable
private fun FolderTitleArtwork(
    item: MetaPreview,
    logoHeight: Dp,
    centered: Boolean = false,
    preferredLogo: String? = null
) {
    val context = LocalContext.current
    val originalLogo = preferredLogo ?: item.logo?.takeIf(String::isNotBlank)
    val personal = com.nuvio.tv.ui.components.rememberPersonalArtwork(item.id,item.type,item.imdbId)
    val logo = personal.preview(com.nuvio.tv.core.tmdb.ArtworkKind.LOGO,originalLogo)
    val request = remember(context,logo,originalLogo) {
        logo?.let { url -> ImageRequest.Builder(context).data(sizedHomeArtworkUrl(url,500)).apply {
            originalLogo?.takeIf { it.isNotBlank() && it != url }?.let {
                memoryCacheKeyExtras(mapOf(com.nuvio.tv.core.image.CustomPosterFallbackInterceptor.FALLBACK_URL_KEY to sizedHomeArtworkUrl(it,500)))
            }
        }.build() }
    }
    var loaded by remember(logo, item.id, item.apiType) { mutableStateOf(false) }
    val alignment = if (centered) Alignment.Center else Alignment.CenterStart
    Box(Modifier.fillMaxWidth().heightIn(min = logoHeight), contentAlignment = alignment) {
        if (!loaded) {
            Text(item.name, style = MaterialTheme.typography.headlineMedium, color = NuvioTheme.colors.TextPrimary,
                modifier = Modifier.fillMaxWidth(), textAlign = if (centered) TextAlign.Center else TextAlign.Start,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (logo != null) {
            AsyncImage(
                model = request,
                contentDescription = item.name,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Fit,
                alignment = alignment,
                onSuccess = { loaded = true },
                onError = { loaded = false }
            )
        }
    }
}
