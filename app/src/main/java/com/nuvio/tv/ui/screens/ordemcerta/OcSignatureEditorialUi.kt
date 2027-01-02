package com.nuvio.tv.ui.screens.ordemcerta

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.core.ordemcerta.OcCardModel
import com.nuvio.tv.core.ordemcerta.OcChapterCharacter
import com.nuvio.tv.core.ordemcerta.OcCharacterStats
import com.nuvio.tv.core.ordemcerta.OcJourneyChapter
import com.nuvio.tv.core.ordemcerta.OcProgress
import com.nuvio.tv.core.ordemcerta.OcRawCastCredit
import com.nuvio.tv.core.ordemcerta.ocEditorialPaletteFor
import com.nuvio.tv.ui.screens.detail.OcCompassRoseIcon
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

private val SigNavy = Color(0xFF070B19)
private val SigSurface = Color(0xFF111827)
private val SigGold = Color(0xFFD4AF37)
private val SigChampagne = Color(0xFFF3E5AB)
private val SigTurquoise = Color(0xFF2DD4BF)
private val SigMuted = Color(0xFF64748B)

internal val LocalOcChapterCast =
    compositionLocalOf<SnapshotStateMap<String, List<OcRawCastCredit>>?> { null }

/**
 * Nuvio One-inspired vertical Editorial Poster Card for Ordem Certa universes.
 * Combines thematic dark gradient, subtle atmospheric artwork tint, crisp vector category emblem,
 * centered editorial title and bottom metadata badge — ultra-lightweight for Shield & Fire TV.
 */
@Composable
internal fun OcEditorialUniversePosterContent(
    card: OcCardModel,
    metaLabel: String?,
    focused: Boolean,
    cardArtwork: (@Composable (OcCardModel, Boolean, Modifier) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val palette = remember(card.id) { ocEditorialPaletteFor(card.id) }
    val topColor = Color(palette.topArgb)
    val midColor = Color(palette.midArgb)
    val accentColor = Color(palette.accentArgb)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(2f / 3f)
            .background(
                Brush.verticalGradient(
                    0f to topColor,
                    0.46f to midColor,
                    1f to SigNavy
                )
            )
    ) {
        // Subtle atmospheric backdrop texture at top (never overpowers editorial typography)
        if (cardArtwork != null) {
            Box(Modifier.fillMaxSize().alpha(if (focused) 0.24f else 0.16f)) {
                cardArtwork(card, false, Modifier.fillMaxSize())
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to topColor.copy(alpha = 0.58f),
                            0.52f to midColor.copy(alpha = 0.86f),
                            1f to SigNavy.copy(alpha = 0.98f)
                        )
                    )
            )
        }

        // Top luminous accent hairline
        Box(
            Modifier
                .fillMaxWidth()
                .height(if (focused) 3.dp else 2.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            Color.Transparent,
                            if (focused) SigGold else accentColor.copy(alpha = 0.85f),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top category label
            Text(
                text = palette.categoryLabel,
                color = SigChampagne.copy(alpha = 0.82f),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.6.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // Center emblem + editorial title
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OcEditorialCategoryEmblem(
                    categoryCode = palette.categoryCode,
                    tint = if (focused) SigChampagne else accentColor.copy(alpha = 0.92f),
                    modifier = Modifier.size(34.dp)
                )
                Text(
                    text = card.title.uppercase(),
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.8.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Bottom subtle divider + journey count/meta pill
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(0.55f)
                        .height(1.dp)
                        .background(accentColor.copy(alpha = 0.45f))
                )
                val footerText = metaLabel?.takeIf { it.isNotBlank() } ?: "Ordem Certa"
                Text(
                    text = footerText,
                    color = Color(0xFFCBD5E1),
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Pure Compose vector emblem per editorial category (zero external icon pack dependency).
 */
@Composable
private fun OcEditorialCategoryEmblem(
    categoryCode: String,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f
        val stroke = Stroke(width = w * 0.08f, cap = StrokeCap.Round)
        when (categoryCode) {
            "HERO", "ACTION", "LEGACY" -> {
                // Shield crest
                val shield = Path().apply {
                    moveTo(cx, h * 0.10f)
                    lineTo(w * 0.84f, h * 0.24f)
                    lineTo(w * 0.76f, h * 0.66f)
                    lineTo(cx, h * 0.90f)
                    lineTo(w * 0.24f, h * 0.66f)
                    lineTo(w * 0.16f, h * 0.24f)
                    close()
                }
                drawPath(shield, tint.copy(alpha = 0.22f))
                drawPath(shield, tint, style = stroke)
            }
            "SPACE", "FANTASY", "ANIME" -> {
                // 4-point compass star
                val star = Path().apply {
                    moveTo(cx, h * 0.08f)
                    lineTo(cx + w * 0.13f, cy - h * 0.13f)
                    lineTo(w * 0.92f, cy)
                    lineTo(cx + w * 0.13f, cy + h * 0.13f)
                    lineTo(cx, h * 0.92f)
                    lineTo(cx - w * 0.13f, cy + h * 0.13f)
                    lineTo(w * 0.08f, cy)
                    lineTo(cx - w * 0.13f, cy - h * 0.13f)
                    close()
                }
                drawPath(star, tint.copy(alpha = 0.26f))
                drawPath(star, tint, style = stroke)
            }
            "HORROR", "CRIME" -> {
                // Crescent / lens mark
                drawCircle(tint.copy(alpha = 0.20f), radius = w * 0.36f, center = Offset(cx, cy))
                drawCircle(tint, radius = w * 0.36f, center = Offset(cx, cy), style = stroke)
                drawLine(tint, Offset(cx, h * 0.14f), Offset(cx, h * 0.86f), strokeWidth = w * 0.06f)
            }
            else -> {
                // Signature stacked diamond mark
                val diamond = Path().apply {
                    moveTo(cx, h * 0.12f)
                    lineTo(w * 0.88f, cy)
                    lineTo(cx, h * 0.88f)
                    lineTo(w * 0.12f, cy)
                    close()
                }
                drawPath(diamond, tint.copy(alpha = 0.22f))
                drawPath(diamond, tint, style = stroke)
                drawCircle(tint, radius = w * 0.10f, center = Offset(cx, cy))
            }
        }
    }
}

/**
 * Segmented progress bar + Bússola Rosa-dos-Ventos status + Character discovery counter.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun OcSignatureSegmentedProgressBar(
    cards: List<OcCardModel>,
    progress: OcProgress,
    remainingLabel: String?,
    characterStats: OcCharacterStats?,
    onContinueJourney: () -> Unit,
    modifier: Modifier = Modifier
) {
    val complete = progress.total > 0 && progress.completed == progress.total
    val started = progress.completed > 0
    val pct = if (progress.total > 0) (progress.completed * 100 / progress.total) else 0
    val compassTint = if (started) SigTurquoise else SigMuted

    Column(
        modifier = modifier
            .background(Color(0xD9111827), RoundedCornerShape(12.dp))
            .border(1.dp, if (complete) Color(0xFF83DFA2) else SigGold.copy(alpha = 0.85f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Percentage + watched fraction
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "$pct%",
                    color = if (complete) Color(0xFF83DFA2) else SigChampagne,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = "${progress.completed} de ${progress.total} assistidos",
                    color = Color(0xFFCBD5E1),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(bottom = 2.dp)
                )
            }

            if (remainingLabel != null) {
                Text(
                    text = "· $remainingLabel restantes",
                    color = Color(0xFF94A3B8),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1
                )
            }

            Spacer(Modifier.weight(1f))

            // Character discovery counter (inspired by Nuvio One "X OF Y CHARACTERS MET")
            if (characterStats != null && characterStats.total > 0) {
                Text(
                    text = "${characterStats.met} de ${characterStats.total} personagens",
                    color = SigChampagne.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }

            // Bússola Rosa-dos-Ventos status indicator (Turquoise when active, Muted Gray when 0 watched — 0 AI calls)
            Row(
                modifier = Modifier
                    .background(SigNavy.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
                    .border(1.dp, compassTint.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 9.dp, vertical = 4.dp)
                    .semantics {
                        contentDescription = if (started) "Bússola Ordem Certa ativa" else "Bússola Ordem Certa aguardando início"
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = OcCompassRoseIcon,
                    contentDescription = null,
                    tint = compassTint,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = if (started) "Em curso" else "Início",
                    color = compassTint,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (progress.next != null) {
                Card(
                    onClick = onContinueJourney,
                    scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
                    colors = CardDefaults.colors(
                        containerColor = Color(0xFF1E293B),
                        focusedContainerColor = SigGold
                    ),
                    border = CardDefaults.border(
                        border = Border(BorderStroke(1.dp, SigGold.copy(alpha = 0.7f)), shape = RoundedCornerShape(8.dp)),
                        focusedBorder = Border(BorderStroke(2.dp, SigChampagne), shape = RoundedCornerShape(8.dp))
                    ),
                    shape = CardDefaults.shape(RoundedCornerShape(8.dp))
                ) {
                    Text(
                        text = "▶ Continuar",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        color = SigChampagne,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Segmented timeline bar
        val segments = if (cards.size <= 36) cards else cards.take(36)
        if (segments.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().height(5.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val nextId = progress.next?.id
                segments.forEach { card ->
                    val segColor = when {
                        card.id in progress.watchedEntries -> if (complete) Color(0xFF83DFA2) else SigGold
                        card.id == nextId -> SigTurquoise
                        else -> Color(0xFF25324A)
                    }
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clip(RoundedCornerShape(3.dp))
                            .background(segColor)
                    )
                }
            }
        }
    }
}

/**
 * Chapter selector pills + Editorial Chapter Header + "APRESENTANDO" character portraits strip.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun OcChapterOverviewStrip(
    chapters: List<OcJourneyChapter>,
    selectedChapterIndex: Int?,
    onSelectChapter: (Int?) -> Unit,
    characters: List<OcChapterCharacter>,
    modifier: Modifier = Modifier
) {
    if (chapters.isEmpty()) return
    val activeChapter = selectedChapterIndex?.let { chapters.getOrNull(it) } ?: chapters.first()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Chapter selector pills (only when > 1 chapter)
        if (chapters.size > 1) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 36.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "all_chapters") {
                    OcChapterPill(
                        label = "Todos (${chapters.sumOf { it.totalCount }})",
                        selected = selectedChapterIndex == null,
                        onClick = { onSelectChapter(null) }
                    )
                }
                items(chapters.indices.toList(), key = { "chap_$it" }) { idx ->
                    val chap = chapters[idx]
                    OcChapterPill(
                        label = "CAP. ${chap.index.toString().padStart(2, '0')} · ${chap.title}",
                        selected = selectedChapterIndex == idx,
                        onClick = { onSelectChapter(idx) }
                    )
                }
            }
        }

        // Chapter Editorial Banner + APRESENTANDO characters strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 36.dp)
                .background(Color(0xB80E1629), RoundedCornerShape(10.dp))
                .border(1.dp, SigGold.copy(alpha = 0.28f), RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = activeChapter.chapterCode,
                    color = SigTurquoise,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.4.sp
                )
                Text(
                    text = activeChapter.title.uppercase(),
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                val summary = listOfNotNull(
                    activeChapter.yearRange,
                    "${activeChapter.totalCount} ${if (activeChapter.totalCount == 1) "TÍTULO" else "TÍTULOS"}",
                    "${activeChapter.watchedCount} ${if (activeChapter.watchedCount == 1) "ASSISTIDO" else "ASSISTIDOS"}"
                ).joinToString("  •  ")
                Text(
                    text = summary,
                    color = Color(0xFF94A3B8),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1
                )
            }

            if (characters.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "APRESENTANDO",
                        color = SigChampagne.copy(alpha = 0.78f),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(characters, key = { it.identityKey }) { person ->
                            OcIntroducingCharacterCircle(person)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun OcChapterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    Card(
        onClick = onClick,
        shape = CardDefaults.shape(shape),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
        colors = CardDefaults.colors(
            containerColor = if (selected) Color(0xFF2B2314) else SigSurface.copy(alpha = 0.86f),
            focusedContainerColor = Color(0xFF26334B)
        ),
        border = CardDefaults.border(
            border = Border(
                BorderStroke(1.dp, if (selected) SigGold else Color(0xFF334155)),
                shape = shape
            ),
            focusedBorder = Border(BorderStroke(2.dp, SigChampagne), shape = shape)
        )
    ) {
        Text(
            text = label,
            color = if (selected) SigChampagne else Color(0xFFCBD5E1),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun OcIntroducingCharacterCircle(person: OcChapterCharacter) {
    val grayscale = remember {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    }
    val ringColor = if (person.met) SigGold else Color(0xFF475569)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier
            .background(SigNavy.copy(alpha = 0.65f), RoundedCornerShape(24.dp))
            .border(1.dp, ringColor.copy(alpha = if (person.met) 0.85f else 0.35f), RoundedCornerShape(24.dp))
            .padding(start = 4.dp, end = 10.dp, top = 3.dp, bottom = 3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(Color(0xFF1E293B))
                .border(1.5.dp, ringColor, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (!person.photoUrl.isNullOrBlank()) {
                AsyncImage(
                    model = person.photoUrl,
                    contentDescription = person.displayName,
                    contentScale = ContentScale.Crop,
                    colorFilter = if (person.met) null else grayscale,
                    modifier = Modifier.fillMaxSize().alpha(if (person.met) 1f else 0.68f)
                )
            } else {
                Text(
                    text = person.displayName.take(1).uppercase(),
                    color = if (person.met) SigChampagne else Color(0xFF94A3B8),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Column(modifier = Modifier.width(96.dp)) {
            Text(
                text = person.displayName,
                color = if (person.met) Color.White else Color(0xFFCBD5E1),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = person.debutTitle,
                color = if (person.met) SigTurquoise.copy(alpha = 0.9f) else Color(0xFF94A3B8),
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Glowing "A SEGUIR" badge rendered on top of the next navigable card in the timeline.
 */
@Composable
internal fun OcUpNextBadge(modifier: Modifier = Modifier) {
    Text(
        text = "A SEGUIR",
        color = SigNavy,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = 0.8.sp,
        modifier = modifier
            .background(SigTurquoise, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    )
}

/**
 * On-demand, debounced loader for the active chapter's TMDB cast credits.
 * Reuses TmdbMetadataService.fetchEnrichment cache (typed movie/tv), capped at 6 entries per chapter.
 */
@Composable
internal fun OcLoadChapterCast(chapterEntries: List<OcCardModel>) {
    val session = LocalOcProtectedSession.current
    val cache = LocalOcChapterCast.current
    if (session == null || cache == null) return
    val context = LocalContext.current.applicationContext
    val entryPoint = remember(context) {
        EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java)
    }
    val configured by com.nuvio.tv.core.tmdb.TmdbApiKey.configured.collectAsState()
    val entryKey = remember(chapterEntries) { chapterEntries.take(6).joinToString(",") { it.id } }

    LaunchedEffect(entryKey, session, configured) {
        if (!configured || !session.authorizedNow()) return@LaunchedEffect
        delay(320)
        val targets = chapterEntries
            .filter { it.navigation != null && it.releaseStatus != "upcoming" && it.id !in cache }
            .take(6)
        for (card in targets) {
            if (!session.authorizedNow()) break
            val credits = try {
                withTimeoutOrNull(3500) {
                    val ref = ocResolveArtworkIdentity(
                        card,
                        entryPoint.tmdbService(),
                        session.resolveArtworkRepresentative != null
                    ) ?: return@withTimeoutOrNull null
                    val type = if (ref.type == "movie") com.nuvio.tv.domain.model.ContentType.MOVIE
                    else com.nuvio.tv.domain.model.ContentType.SERIES
                    val enrichment = entryPoint.tmdbMetadataService()
                        .fetchEnrichment(ref.id.toString(), type, "pt-BR")
                        ?: return@withTimeoutOrNull null
                    enrichment.castMembers.take(8).map { member ->
                        OcRawCastCredit(
                            actorName = member.name,
                            characterName = member.character,
                            photoUrl = member.photo,
                            tmdbPersonId = member.tmdbId
                        )
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                null
            }
            if (credits != null && session.authorizedNow()) {
                if (cache.size >= 160 && card.id !in cache) {
                    cache.keys.firstOrNull()?.let { cache.remove(it) }
                }
                cache[card.id] = credits
            }
        }
    }
}
