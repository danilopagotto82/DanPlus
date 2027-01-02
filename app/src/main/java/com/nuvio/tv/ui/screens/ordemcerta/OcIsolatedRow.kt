package com.nuvio.tv.ui.screens.ordemcerta

import androidx.compose.foundation.background
import com.nuvio.tv.ui.v2.components.sidebarPageContent
import com.nuvio.tv.core.ordemcerta.ocRuntimeTotal
import androidx.compose.ui.zIndex
import androidx.compose.material3.LinearProgressIndicator
import com.nuvio.tv.ui.components.WatchedMarker
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.core.ordemcerta.OcProgress
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.nuvio.tv.ui.v2.navigation.behindTopNavigation
import com.nuvio.tv.ui.screens.scout.ask.QuestionField
import com.nuvio.tv.ui.screens.scout.ask.MicButton
import com.nuvio.tv.ui.screens.scout.ask.rememberAskVoice
import com.nuvio.tv.core.ordemcerta.ocFilterMenuShelves
import androidx.compose.foundation.BorderStroke
import androidx.tv.material3.Border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import com.nuvio.tv.ui.v2.scale.posterSizeDp
import com.nuvio.tv.ui.screens.home.ModernHeroGradientLayer
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.core.ordemcerta.OcCardModel
import com.nuvio.tv.core.ordemcerta.OcCharacterStats
import com.nuvio.tv.core.ordemcerta.ocBuildIntroducingCharacters
import com.nuvio.tv.core.ordemcerta.ocGroupJourneyChapters
import com.nuvio.tv.core.ordemcerta.ocNeighbors
import com.nuvio.tv.core.ordemcerta.ocFocusAfterUpdate
import com.nuvio.tv.core.ordemcerta.ocShouldRestoreFocus
import com.nuvio.tv.ui.components.AutoScrollingText
import com.nuvio.tv.ui.components.FocusMarqueeText

// Keep editor identity and exact title intact; remove only an explicit trailing display count.
    private fun ocJourneyDisplayTitle(title: String): String =
        title.replace(Regex("""\s*[-–]\s*\d+\s+(filmes?|séries?|títulos?)$""", RegexOption.IGNORE_CASE), "")
            .ifBlank { title }

    private val Gold = Color(0xFFD4AF37)
private val Navy = Color(0xFF070B19)
private val Surface = Color(0xFF121B33)
internal val LocalOcHomePosterWidth = compositionLocalOf { 126 }

@Composable
internal fun OcConnectionBadge(message: String, connected: Boolean, loading: Boolean) {
    val accent = when {
        connected -> Color(0xFF83DFA2)
        loading -> Color(0xFFF3E5AB)
        else -> Color(0xFFF3A7A7)
    }
    Box(contentAlignment = Alignment.Center) {
        Row(Modifier.background(Color(0xFF111827), RoundedCornerShape(20.dp))
            .border(1.dp, accent.copy(alpha = .65f), RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(if (connected) "✓" else if (loading) "•" else "!", color = accent,
                style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            Text(message, color = accent, style = MaterialTheme.typography.labelMedium)
        }
    }
}

// Isolated native UI, no route registration and no network image loader.
// Caller supplies a local/mock artwork renderer; absent art remains neutral.
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun OcIsolatedRow(
    heading: String,
    cards: List<OcCardModel>,
    portrait: Boolean,
    onSelect: (OcCardModel) -> Unit,
    modifier: Modifier = Modifier,
    artwork: @Composable (String?, Modifier) -> Unit = { _, m -> Box(m.background(Surface)) },
    requestedFocusId: String? = null,
    onFocused: (String) -> Unit = {},
    focusRequestToken: Int = 0,
    titleArtwork: (@Composable (OcCardModel, Boolean) -> Unit)? = null,
    universeHeader: OcCardModel? = null,
    primaryJourneyId: String? = null,
    editorialDefaultLabel: String? = null,
    watchedEntries: Set<String> = emptySet(),
    cardArtwork: (@Composable (OcCardModel, Boolean, Modifier) -> Unit)? = null,
    showHero: Boolean = true,
    restoreFocus: Boolean = true,
    cardLabels: Map<String, String> = emptyMap(),
    imageOnly: Boolean = false,
    universeStyle: Boolean = false,
    featuredJourneyId: String? = null,
    completeJourneyId: String? = null,
    journeyStyle: Boolean = false,
    journeyProgress: OcProgress? = null,
    journeyTitleArtwork: (@Composable (OcCardModel) -> Unit)? = null,
    journeyHeroArtwork: (@Composable (OcCardModel, Modifier, Boolean) -> Unit)? = null,
    onContinueJourney: () -> Unit = {},
    chosenJourneyId: String? = null,
    journeyControls: (@Composable () -> Unit)? = null,
    onLongSelect: ((OcCardModel) -> Unit)? = null,
    showHeading: Boolean = true,
    headingSubtitle: String? = null,
    editorialPosterMenu: Boolean = false
) {
    val chapters = remember(cards, watchedEntries, journeyStyle) {
        if (journeyStyle) ocGroupJourneyChapters(cards, watchedEntries) else emptyList()
    }
    var selectedChapterIndex by remember(cards) { mutableStateOf<Int?>(null) }
    val visibleCards = remember(cards, chapters, selectedChapterIndex, journeyStyle) {
        if (journeyStyle && selectedChapterIndex != null) {
            chapters.getOrNull(selectedChapterIndex!!)?.entries ?: cards
        } else cards
    }
    var focusId by remember { mutableStateOf<String?>(null) }
    val selected = visibleCards.firstOrNull { it.id == ocFocusAfterUpdate(visibleCards, focusId ?: requestedFocusId) }
    var rowHasFocus by remember { mutableStateOf(false) }
    var reasonOverflow by remember(selected?.id, selected?.reason) { mutableStateOf(false) }
    val rowState = rememberLazyListState()
    val landscapeWidth = com.nuvio.tv.ui.v2.appearance.LocalUiScaleDecision.current
        .posterSizeDp(LocalOcHomePosterWidth.current).dp * 1.24f * 1.34f
    val focusRequester = remember { FocusRequester() }
    val target = ocFocusAfterUpdate(visibleCards, requestedFocusId)
    var handledRequest by remember { mutableIntStateOf(focusRequestToken) }
    LaunchedEffect(target, visibleCards.map { it.id }, focusRequestToken, restoreFocus) {
        if (restoreFocus && ocShouldRestoreFocus(target, focusId, focusRequestToken, handledRequest)) {
            val index = visibleCards.indexOfFirst { it.id == target }
            if (index >= 0) {
                rowState.scrollToItem(index)
                withFrameNanos { }
                if (runCatching { focusRequester.requestFocus() }.getOrDefault(false)) handledRequest = focusRequestToken
            }
        }
    }
    if (journeyStyle) OcLoadJourneyFacts(cards, selected)
        val activeChapter = remember(chapters, selectedChapterIndex, selected) {
            selectedChapterIndex?.let { chapters.getOrNull(it) }
                ?: chapters.firstOrNull { ch -> selected != null && ch.entries.any { it.id == selected.id } }
                ?: chapters.firstOrNull()
        }
        if (journeyStyle && activeChapter != null) OcLoadChapterCast(activeChapter.entries)
        val chapterCastMap = if (journeyStyle) LocalOcChapterCast.current else null
        val chapterCastSnapshot = chapterCastMap?.toMap().orEmpty()
        val (introducingCharacters, characterStats) = remember(chapters, activeChapter, chapterCastSnapshot, watchedEntries, journeyStyle) {
            if (!journeyStyle || activeChapter == null || chapterCastSnapshot.isEmpty()) {
                emptyList<com.nuvio.tv.core.ordemcerta.OcChapterCharacter>() to null
            } else {
                val priorKeys = mutableSetOf<String>()
                var totalMet = 0
                var totalChars = 0
                var activeList = emptyList<com.nuvio.tv.core.ordemcerta.OcChapterCharacter>()
                for (chap in chapters) {
                    val (list, stats) = ocBuildIntroducingCharacters(
                        chapterEntries = chap.entries,
                        creditsByEntryId = chapterCastSnapshot,
                        watchedEntries = watchedEntries,
                        alreadyIntroducedKeys = priorKeys
                    )
                    list.forEach { priorKeys.add(it.identityKey) }
                    totalMet += stats.met
                    totalChars += stats.total
                    if (chap.id == activeChapter.id) activeList = list
                }
                activeList to OcCharacterStats(met = totalMet, total = totalChars).takeIf { it.total > 0 }
            }
        }
        val facts = if (journeyStyle) LocalOcHeroFacts.current else null
        val focusedFacts = selected?.let { facts?.get(it.id) }
        val durations by remember(facts) { derivedStateOf { facts?.mapNotNull { (id, value) -> value.minutes?.let { id to it } }?.toMap().orEmpty() } }
        BoxWithConstraints(modifier.fillMaxWidth()) {
            val journeyMaxHeight = maxHeight
            val journeyPosterWidth = (journeyMaxHeight * .23f).coerceIn(90.dp, 174.dp)
            if (journeyStyle) {
            val backdrop = selected ?: universeHeader
            val ocHeroHeight = (journeyMaxHeight - journeyPosterWidth * 1.15f + 24.dp)
                .coerceIn(0.dp, journeyMaxHeight)
            Box(Modifier.fillMaxWidth().height(ocHeroHeight).behindTopNavigation()) {
                if (backdrop != null && journeyHeroArtwork != null) journeyHeroArtwork(backdrop, Modifier.fillMaxSize(), false)
                else if (backdrop != null && cardArtwork != null) cardArtwork(backdrop, false, Modifier.fillMaxSize())
                else artwork(backdrop?.backdrop, Modifier.fillMaxSize())
                // OC-P01: Extra directional scrim so bright/white backdrops (e.g. 007) keep crisp contrast behind text.
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                    listOf(Navy.copy(alpha = .94f), Navy.copy(alpha = .72f), Navy.copy(alpha = .24f)))))
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    listOf(Navy.copy(alpha = .55f), Color.Transparent, Navy.copy(alpha = .92f)))))
                ModernHeroGradientLayer(Navy, { true }, modifier = Modifier.fillMaxSize())
            }
        }
        Column(Modifier.fillMaxWidth().then(if (journeyStyle) Modifier.fillMaxHeight().sidebarPageContent() else Modifier).background(if (universeStyle || journeyStyle) Color.Transparent else Navy)
            .padding(if (journeyStyle) 0.dp else if (showHero) 20.dp else if (imageOnly || universeStyle) 0.dp else 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!showHero && showHeading) {
            if (imageOnly) Text(heading, color = Gold, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            else if (universeStyle) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OcEditorialMark(Modifier.size(20.dp))
                Text(heading, color = Gold, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            } else Text(heading, color = Color.White, style = MaterialTheme.typography.titleLarge)
            headingSubtitle?.let {
                Text(it, color = Color(0xFFC8D3E0), style = MaterialTheme.typography.bodySmall, maxLines = 2)
            }
        }
        if (journeyStyle) {
            journeyControls?.invoke()
            Column(Modifier.fillMaxWidth(.80f).weight(1f).padding(start = 36.dp, end = 24.dp, top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (journeyMaxHeight < 520.dp) 9.dp else 13.dp, Alignment.CenterVertically)) {
                selected?.let { card ->
                    if (journeyTitleArtwork != null) journeyTitleArtwork(card)
                    else if (titleArtwork != null) titleArtwork(card, false)
                    else Text(card.title, color = Color(0xFFF3E5AB), style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold, maxLines = 2)
                    val metadata = listOfNotNull(focusedFacts?.year ?: card.year,
                            focusedFacts?.minutes?.toLong()?.let(::ocFormatMinutes),
                            focusedFacts?.ageRating, focusedFacts?.rating?.let { "TMDB " + String.format(java.util.Locale("pt", "BR"), "%.1f", it) },
                            focusedFacts?.genres?.take(2)?.joinToString(" / ")?.takeIf { it.isNotBlank() },
                            card.absoluteLabel ?: card.editorialCoordinates).distinct()
                        if (metadata.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            metadata.forEach { OcJourneyBadge(it, false) }
                        }
                        focusedFacts?.synopsis?.let { synopsis ->
                            Text(synopsis, color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = if (journeyMaxHeight < 520.dp) 2 else 3,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                        card.reason?.let { reason ->
                            Row(Modifier.fillMaxWidth().background(Color(0xB3111827), RoundedCornerShape(8.dp)).padding(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.width(2.dp).height(30.dp).background(Gold))
                                Text(reason, modifier = Modifier.weight(1f), color = Color(0xFFF3E5AB),
                                    style = MaterialTheme.typography.bodySmall, maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        }
                    }
                selected?.let { card ->
                    val coordinates = card.absoluteLabel ?: card.editorialCoordinates
                    val upcoming = if (card.releaseStatus == "upcoming") "Futuro" else null
                    val labels = listOfNotNull(card.editorialSegment, upcoming, cardLabels[card.id])
                        .filterNot { coordinates != null && it.trim().equals(coordinates.trim(), ignoreCase = true) }.distinct()
                    if (labels.isNotEmpty()) Text(labels.joinToString(" · "), color = Color(0xFFF3E5AB),
                        style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
                    journeyProgress?.let { progress ->
                    val remaining = remember(cards, durations, progress.watchedEntries) { ocRuntimeTotal(cards, durations, progress.watchedEntries) }
                    OcSignatureSegmentedProgressBar(
                        cards = cards,
                        progress = progress,
                        remainingLabel = remaining?.let(::ocFormatMinutes),
                        characterStats = characterStats,
                        onContinueJourney = {
                            selectedChapterIndex = null
                            onContinueJourney()
                        },
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .fillMaxWidth(.84f)
                            .padding(horizontal = 24.dp)
                    )
                }
                if (chapters.isNotEmpty()) {
                    OcChapterOverviewStrip(
                        chapters = chapters,
                        selectedChapterIndex = selectedChapterIndex,
                        onSelectChapter = { selectedChapterIndex = it },
                        characters = introducingCharacters
                    )
                }
        } else if (showHero) Box(Modifier.fillMaxWidth().height(if (portrait) 174.dp else 210.dp)) {
            val backdropCard = selected ?: universeHeader
            if (backdropCard != null && cardArtwork != null) cardArtwork(backdropCard, false, Modifier.fillMaxSize())
            else artwork(backdropCard?.backdrop, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                listOf(Navy.copy(alpha = .96f), Navy.copy(alpha = .55f), Navy.copy(alpha = .06f)))))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                listOf(Color.Transparent, Navy.copy(alpha = .78f)))))
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(.68f).padding(12.dp)) {
                Text(heading, style = MaterialTheme.typography.headlineSmall, color = Gold)
                backdropCard?.let {
                    if (titleArtwork != null) titleArtwork(it,false)
                    else if (it.logo != null) artwork(it.logo,Modifier.width(220.dp).height(42.dp))
                    else FocusMarqueeText(it.title, false, MaterialTheme.typography.titleLarge, color = Color.White)
                    it.reason?.let { reason ->
                        AutoScrollingText(reason,MaterialTheme.typography.bodyMedium,Color.White,3,
                            rowHasFocus && focusId == it.id && reasonOverflow,
                            onOverflowChanged = { overflow -> reasonOverflow = overflow })
                    }
                }
                if (portrait && selected != null) {
                    val neighbors = ocNeighbors(cards, selected.id)
                    FocusMarqueeText(neighbors.joinToString("   ›   ") {
                        if (it.id == selected.id) "[${it.title}]" else it.title
                    }, false, MaterialTheme.typography.labelMedium, color = Gold)
                }
                editorialDefaultLabel?.let {
                    FocusMarqueeText(it, false, MaterialTheme.typography.labelMedium, color = Gold)
                }
            }
        }

            LazyRow(state = rowState, modifier = Modifier.onFocusChanged { rowHasFocus = it.hasFocus },
            contentPadding = if (journeyStyle) PaddingValues(start = 36.dp, end = 36.dp, top = 4.dp, bottom = 12.dp) else PaddingValues(0.dp),
            horizontalArrangement = Arrangement.spacedBy(if (journeyStyle) 10.dp else if (imageOnly) NuvioTheme.spacing.md else 12.dp)) {
            items(visibleCards, key = { it.id }) { item ->
                var focused by remember(item.id) { mutableStateOf(false) }
                val featured = universeStyle && item.id == featuredJourneyId
                val useEditorialPoster = imageOnly && editorialPosterMenu
                val isUpNext = journeyStyle && item.id == journeyProgress?.next?.id
                Card(
                    onClick = { onSelect(item) },
                    onLongClick = onLongSelect?.let { handler -> { handler(item) } },
                    modifier = Modifier.width(if (journeyStyle) journeyPosterWidth else if (useEditorialPoster) 146.dp else if (portrait) 150.dp else if (imageOnly) landscapeWidth else if (featured) 350.dp else if (universeStyle) 264.dp else 220.dp)
                        .then(if (imageOnly || journeyStyle) Modifier.semantics { contentDescription = item.title } else Modifier)
                        .then(if (item.id == target) Modifier.focusRequester(focusRequester) else Modifier)
                        .onFocusChanged { focused = it.isFocused; if (focused) { focusId = item.id; onFocused(item.id) } },
                    shape = CardDefaults.shape(RoundedCornerShape(12.dp)),
                    colors = CardDefaults.colors(containerColor = Surface, focusedContainerColor = Surface),
                    border = CardDefaults.border(
                        border = Border(BorderStroke(if (featured || isUpNext) 2.dp else 1.dp, if (isUpNext) Color(0xFF2DD4BF) else if (featured) Gold else Color(0xFF29374A)), shape = RoundedCornerShape(12.dp)),
                        focusedBorder = Border(BorderStroke(2.dp, Gold), shape = RoundedCornerShape(12.dp))),
                    scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
                ) {
                    if (useEditorialPoster) {
                        OcEditorialUniversePosterContent(
                            card = item,
                            metaLabel = cardLabels[item.id],
                            focused = focused,
                            cardArtwork = cardArtwork
                        )
                    } else {
                    Box(Modifier.fillMaxWidth().aspectRatio(if (portrait) 2f/3f else if (imageOnly) 1.77f else 16f/9f)) {
                        if (cardArtwork != null) cardArtwork(item, portrait, Modifier.fillMaxSize())
                        else artwork(if (portrait) item.poster else item.backdrop,Modifier.fillMaxSize())
                        if (item.id in watchedEntries) {
                            if (journeyStyle) WatchedMarker(
                                modifier = Modifier.align(Alignment.TopEnd)
                                    .padding(end = NuvioTheme.spacing.sm, top = NuvioTheme.spacing.sm).zIndex(2f),
                                size = 27.dp, iconSize = 21.dp)
                            else Text("Assistido", Modifier.align(Alignment.BottomStart).background(Navy).padding(6.dp),
                                color = Color(0xFF83DFA2), style = MaterialTheme.typography.labelSmall)
                        }
                        item.position?.let { p ->
                            Text(p.toString(),Modifier.align(Alignment.TopStart).background(Navy).padding(6.dp),
                                color = Gold,style = MaterialTheme.typography.titleMedium)
                        }
                        if (isUpNext) {
                            OcUpNextBadge(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 6.dp)
                                    .zIndex(2f)
                            )
                        }
                    }
                    }
                    if (imageOnly && portrait) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            FocusMarqueeText(item.title, focused, MaterialTheme.typography.titleSmall, color = Color.White)
                            cardLabels[item.id]?.let { label ->
                                FocusMarqueeText(label, focused, MaterialTheme.typography.labelSmall, color = Color(0xFFC8D3E0))
                            }
                        }
                    }
                    if (universeStyle && portrait) {
                            Column(Modifier.fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                if (item.id == chosenJourneyId && item.id != completeJourneyId) OcJourneyBadge("Minha jornada principal", true)
                                else if (item.id == completeJourneyId) OcJourneyBadge("Ordem completa", true)
                                else if (item.id == primaryJourneyId) OcJourneyBadge("Jornada principal", true)
                                Text(ocJourneyDisplayTitle(item.title), color = Color(0xFFF3E5AB),
                                    style = if (featured) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold, maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                cardLabels[item.id]?.let { OcJourneyBadge(it, false) }
                            }
                        }
                    if (portrait && !imageOnly && !universeStyle && !journeyStyle) {
                    if (item.id == primaryJourneyId) Text("Jornada principal", color = Gold,
                        style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp))
                    cardLabels[item.id]?.let { label ->
                        Text(label, color = Color(0xFFB9DBE8), style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp), maxLines = 1)
                    }
                    val coordinates = item.absoluteLabel ?: item.editorialCoordinates
                    val release = if (item.releaseStatus == "upcoming") "Futuro" else null
                    val order = when (item.orderKind) { "release" -> "Lançamento"; "editorial" -> "Editorial"; else -> null }
                    val resolvedLabel = ocResolvedMediaLabel(item)
                    FocusMarqueeText(listOfNotNull(resolvedLabel.first,resolvedLabel.second,coordinates,item.editorialSegment,release,order).distinct().joinToString(" · "),focused && (universeHeader != null || selected?.reason == null || !reasonOverflow),
                        MaterialTheme.typography.labelLarge,Modifier.padding(8.dp),Color.White)
                    }
                }
            }
        }
        // The focused title already owns the hero; do not append a duplicate still below the row.
        }
    }
}


@Composable
private fun OcMetric(value: String, label: String, modifier: Modifier = Modifier) {
        Column(modifier.background(Color(0xFF19243A), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, color = Color(0xFFF3E5AB), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }

    @Composable
    private fun OcTrophy(complete: Boolean) {
        val tint = if (complete) Color(0xFFF3E5AB) else Color(0xFF997022)
        Canvas(Modifier.size(34.dp).semantics { contentDescription = if (complete) "Jornada concluída" else "Jornada em andamento" }) {
            val w = size.width; val h = size.height
            drawPath(Path().apply {
                moveTo(w*.28f,h*.12f); lineTo(w*.72f,h*.12f); lineTo(w*.68f,h*.43f)
                quadraticBezierTo(w*.65f,h*.58f,w*.54f,h*.61f); lineTo(w*.54f,h*.78f)
                lineTo(w*.75f,h*.78f); lineTo(w*.75f,h*.88f); lineTo(w*.25f,h*.88f)
                lineTo(w*.25f,h*.78f); lineTo(w*.46f,h*.78f); lineTo(w*.46f,h*.61f)
                quadraticBezierTo(w*.35f,h*.58f,w*.32f,h*.43f); close()
            }, tint)
            drawPath(Path().apply {
                moveTo(w*.28f,h*.2f); lineTo(w*.12f,h*.2f); quadraticBezierTo(w*.10f,h*.5f,w*.34f,h*.5f)
                moveTo(w*.72f,h*.2f); lineTo(w*.88f,h*.2f); quadraticBezierTo(w*.90f,h*.5f,w*.66f,h*.5f)
            }, tint, style = androidx.compose.ui.graphics.drawscope.Stroke(width = w*.065f))
        }
    }

    @Composable
    internal fun OcEditorialMark(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val colors = listOf(Color(0xFF997022), Gold, Color(0xFFF3E5AB))
        colors.forEachIndexed { i, tint ->
            val y = size.height * (.64f - i * .22f)
            val diamond = Path().apply {
                moveTo(size.width * .5f, y - size.height * .17f)
                lineTo(size.width * .97f, y)
                lineTo(size.width * .5f, y + size.height * .17f)
                lineTo(size.width * .03f, y)
                close()
            }
            drawPath(diamond, tint)
        }
    }
}

@Composable
private fun OcJourneyBadge(label: String, highlighted: Boolean) {
    val shape = RoundedCornerShape(18.dp)
    Text(label, color = if (highlighted) Color(0xFFF3E5AB) else Color(0xFFB9EBC8),
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.background(if (highlighted) Color(0xFF332919) else Color(0xFF17352E), shape)
            .border(1.dp, if (highlighted) Gold else Color(0xFF457C68), shape)
            .padding(horizontal = 8.dp, vertical = 3.dp), maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}

@Composable
private fun OcEditorialWordmark() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        OcEditorialMark(Modifier.size(40.dp))
        Column {
            Text("ORDEM CERTA", color = Color(0xFFF3E5AB), fontWeight = FontWeight.ExtraBold,
                style = MaterialTheme.typography.headlineSmall, letterSpacing = 1.sp, maxLines = 1)
            Text("CINEMATECA E UNIVERSOS", color = Gold, fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.labelSmall, letterSpacing = 1.5.sp, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun OcSignatureShelfBrowser(
    shelves: List<com.nuvio.tv.core.ordemcerta.OcShelf>,
    heading: String,
    subtitle: String,
    requestedFocusId: String?,
    onSelect: (OcCardModel) -> Unit,
    onFocused: (String) -> Unit,
    modifier: Modifier = Modifier,
    universeHeader: OcCardModel? = null,
    primaryJourneyId: String? = null,
    editorialDefaultLabel: String? = null,
    editorialDefaultJourneyId: String? = null,
    focusRequestToken: Int = 0,
    cardLabels: Map<String, String> = emptyMap(),
    artwork: @Composable (String?, Modifier) -> Unit,
    cardArtwork: (@Composable (OcCardModel, Boolean, Modifier) -> Unit)?,
    titleArtwork: (@Composable (OcCardModel, Boolean) -> Unit)?,
    menu: Boolean = false,
    visibleJourneyNames: Map<String, List<String>> = emptyMap(),
    menuAttribution: String? = null,
    heroArtwork: (@Composable (OcCardModel, Modifier, Boolean) -> Unit)? = null,
    completeJourneyId: String? = null,
    chosenJourneyId: String? = null,
    connectionStatus: String? = null,
    onChooseCover: ((String) -> Unit)? = null,
    onChooseMainJourney: (() -> Unit)? = null
) {
    var query by remember { mutableStateOf("") }
    var editorialPosterMode by remember { mutableStateOf(true) }
    val universeStyle = !menu && universeHeader != null
    val shownShelves = remember(shelves, query, visibleJourneyNames, menu, universeStyle, chosenJourneyId, completeJourneyId, primaryJourneyId) {
        val base = if (menu) ocFilterMenuShelves(shelves, query, visibleJourneyNames) else shelves
        if (universeStyle && base.size > 1) {
            val allCards = base.flatMap { it.cards }.distinctBy { it.id }
            val leadId = chosenJourneyId?.takeIf { id -> allCards.any { it.id == id } }
                ?: completeJourneyId?.takeIf { id -> allCards.any { it.id == id } }
                ?: primaryJourneyId?.takeIf { id -> allCards.any { it.id == id } }
                ?: base.firstOrNull { it.id == "main" }?.cards?.firstOrNull()?.id
            val ordered = if (leadId != null) {
                allCards.filter { it.id == leadId } + allCards.filter { it.id != leadId }
            } else allCards
            listOf(
                base.first().copy(
                    id = "main",
                    title = "Escolha sua jornada",
                    subtitle = base.firstOrNull { !it.subtitle.isNullOrBlank() }?.subtitle,
                    cards = ordered
                )
            )
        } else {
            base
        }
    }
    val cards = remember(shownShelves) { shownShelves.flatMap { it.cards } }
    val featuredJourneyId = chosenJourneyId?.takeIf { id -> cards.any { it.id == id } }
        ?: completeJourneyId?.takeIf { id -> cards.any { it.id == id } }
        ?: primaryJourneyId?.takeIf { id -> cards.any { it.id == id } }
        ?: shownShelves.firstOrNull { it.id == "main" }?.cards?.firstOrNull()?.id
    val cardIds = remember(cards) { cards.map { it.id } }
    val initial = remember(shelves, focusRequestToken) {
        if (universeStyle) ocJourneyPreviewId(cardIds, requestedFocusId, featuredJourneyId)
        else ocFocusAfterUpdate(shelves.flatMap { it.cards }, requestedFocusId)
    }
    var focusedId by remember(shelves, focusRequestToken) { mutableStateOf(initial) }
    var restorePending by remember(shelves, focusRequestToken) { mutableStateOf(true) }
    val focusedCard = cards.firstOrNull { it.id == focusedId } ?: cards.firstOrNull()
    val previewJourney = if (universeStyle) {
        val previewId = ocJourneyPreviewId(cardIds, focusedId, featuredJourneyId)
        cards.firstOrNull { it.id == previewId }
    } else null
    val selected = if (universeStyle) previewJourney ?: universeHeader else focusedCard
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(shownShelves, initial, focusRequestToken) {
        val index = shownShelves.indexOfFirst { shelf -> shelf.cards.any { it.id == initial } }
        if (index >= 0) listState.scrollToItem(index)
    }
    LaunchedEffect(query) {
        if (menu && query.isNotBlank()) {
            restorePending = false
            listState.scrollToItem(0)
        }
    }
    val menuDensity = LocalDensity.current
    var measuredSearchHeight by remember { mutableStateOf(64.dp) }
    val menuCardWidth = com.nuvio.tv.ui.v2.appearance.LocalUiScaleDecision.current
        .posterSizeDp(LocalOcHomePosterWidth.current).dp * 1.24f * 1.34f
    BoxWithConstraints(modifier.fillMaxWidth()) {
            val compactHero = maxHeight < 480.dp
            val heroHeight = if (menu) ocMenuHeroHeight(
                maxHeight.value, measuredSearchHeight.value, menuCardWidth.value,
                menuDensity.fontScale
            ).dp else if (universeStyle) ocUniverseHeroHeight(maxHeight.value, menuDensity.fontScale).dp
                else (maxHeight * .58f).coerceAtMost((maxHeight - 156.dp).coerceAtLeast(0.dp))
            // Keep the approved backdrop height independent from the now higher search field.
            val menuBackdropHeight = ((maxHeight * .59f)
                .coerceAtMost((maxHeight - 190.dp).coerceAtLeast(0.dp)) + 64.dp)
                .coerceAtMost(maxHeight)
            if (menu || (universeStyle && universeHeader != null)) {
                val backgroundBounds = if (menu) Modifier.fillMaxWidth()
                    .height(menuBackdropHeight) else Modifier.matchParentSize()
                Box(backgroundBounds.behindTopNavigation()) {
                    val backdrop = selected ?: universeHeader
                    if (menu) {
                        // Right-aligned artwork; the left edge is opaque before the shared Home hero fade.
                        Box(Modifier.align(Alignment.TopEnd).fillMaxWidth(.72f).fillMaxHeight()) {
                            if (backdrop != null && heroArtwork != null) heroArtwork(backdrop, Modifier.fillMaxSize(), false)
                            else if (backdrop != null && cardArtwork != null) cardArtwork(backdrop, false, Modifier.fillMaxSize())
                            else artwork(backdrop?.backdrop, Modifier.fillMaxSize())
                            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                                0f to Navy, .18f to Navy.copy(alpha = .82f),
                                .42f to Navy.copy(alpha = .24f), .68f to Color.Transparent)))
                        }
                    } else {
                        if (backdrop != null && heroArtwork != null) heroArtwork(backdrop, Modifier.fillMaxSize(), false)
                        else if (backdrop != null && cardArtwork != null) cardArtwork(backdrop, false, Modifier.fillMaxSize())
                        else artwork(backdrop?.backdrop, Modifier.fillMaxSize())
                    }
                    ModernHeroGradientLayer(Navy, { true }, modifier = Modifier.fillMaxSize())
                }
            }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (menu) {
            Box(Modifier.fillMaxWidth().height(heroHeight)) {
                Column(Modifier.align(Alignment.CenterStart).sidebarPageContent().fillMaxWidth(.52f)
                    .heightIn(max = heroHeight).padding(start = 36.dp, end = 16.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                    OcEditorialWordmark()
                    selected?.let { card ->
                        if (card.logo != null && titleArtwork != null) titleArtwork(card, false)
                        else Text(card.title, color = Gold, style = MaterialTheme.typography.headlineLarge,
                            fontSize = (MaterialTheme.typography.headlineLarge.fontSize.value + 3f).sp, fontWeight = FontWeight.Bold, maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        cardLabels[card.id]?.let { count ->
                            Text(count, color = Color(0xFFF3E5AB), style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.background(Color(0xFF26334B), RoundedCornerShape(18.dp))
                                    .border(1.dp, Gold, RoundedCornerShape(18.dp)).padding(horizontal = 12.dp, vertical = 5.dp))
                        }
                    }
                    Text(selected?.reason ?: subtitle, modifier = Modifier.weight(1f, fill = false), color = Color.White,
                        style = MaterialTheme.typography.bodyMedium, maxLines = if (compactHero) 2 else 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.tv.material3.Button(
                            onClick = { editorialPosterMode = !editorialPosterMode }
                        ) {
                            Text(if (editorialPosterMode) "Capa Editorial ✓" else "Clássico ✓")
                        }
                        if (selected != null && onChooseCover != null) androidx.tv.material3.Button(
                            onClick = { onChooseCover(selected.id) }
                        ) { Text("Escolher filme de capa") }
                    }
                }
                if (connectionStatus != null) Box(Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 36.dp)) {
                    OcConnectionBadge(connectionStatus, true, false)
                }
            }
            val manager = LocalFocusManager.current
            val voice = rememberAskVoice(onHeard = { query = it })
            Row(Modifier.sidebarPageContent().padding(horizontal = 36.dp).fillMaxWidth()
                .onSizeChanged { size ->
                    measuredSearchHeight = with(menuDensity) { size.height.toDp() }
                }, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuestionField(value = query, onValueChange = { query = it },
                    onSubmit = { manager.moveFocus(FocusDirection.Down) },
                    placeholder = "Buscar cronologias, universos e jornadas", modifier = Modifier.weight(1f))
                if (voice.available) MicButton(voice.listening, voice.start, Modifier.size(48.dp))
                if (query.isNotBlank()) Card(onClick = { query = "" },
                    shape = CardDefaults.shape(RoundedCornerShape(10.dp)),
                    scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
                    colors = CardDefaults.colors(containerColor = Surface, focusedContainerColor = Color(0xFF26334B)),
                    border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Gold)))) {
                    Text("Limpar", modifier = Modifier.padding(12.dp), color = Color(0xFFF3E5AB))
                }
            }
            voice.problem?.let { Text(it, Modifier.padding(horizontal = 24.dp), color = Color(0xFFC8D3E0),
                style = MaterialTheme.typography.labelMedium) }
        } else if (universeStyle && universeHeader != null) {
            Box(Modifier.fillMaxWidth().height(heroHeight)) {
                Column(Modifier.align(Alignment.CenterStart).sidebarPageContent().fillMaxWidth(.76f)
                    .heightIn(max = heroHeight).padding(start = 36.dp, end = 24.dp, top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compactHero) 6.dp else 12.dp, Alignment.CenterVertically)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        OcEditorialMark(Modifier.size(21.dp))
                        Text("SEU UNIVERSO", color = Color(0xFFF3E5AB), style = MaterialTheme.typography.labelMedium,
                            letterSpacing = 1.5.sp)
                    }
                    if (universeHeader.logo != null && titleArtwork != null) titleArtwork(universeHeader, false)
                    else Text(universeHeader.title, color = Gold, style = MaterialTheme.typography.headlineLarge,
                        fontSize = MaterialTheme.typography.headlineLarge.fontSize, fontWeight = FontWeight.Bold, maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    val editorial = previewJourney?.reason ?: universeHeader.reason ?: subtitle
                    Text(editorial, modifier = Modifier.weight(1f, fill = false), color = Color(0xFFE0E4EB),
                        style = MaterialTheme.typography.bodyMedium, maxLines = if (compactHero) 2 else 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    previewJourney?.let { card ->
                            Text(ocJourneyDisplayTitle(card.title), color = Color(0xFFF3E5AB), style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                if (card.id == chosenJourneyId) OcJourneyBadge("Minha jornada principal", true)
                                cardLabels[card.id]?.split(" · ", "  ·  ")?.filter { it.isNotBlank() }?.forEach { OcJourneyBadge(it.trim(), false) }
                            }
                        }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        previewJourney?.let { card ->
                            androidx.tv.material3.Button(onClick = { onSelect(card) }) {
                                Text("▶ Começar")
                            }
                        }
                        if (onChooseMainJourney != null) androidx.tv.material3.Button(onClick = onChooseMainJourney) {
                            Text("Escolher jornada principal")
                        }
                    }
                    editorialDefaultLabel?.takeIf { previewJourney != null && previewJourney.id == editorialDefaultJourneyId && it != previewJourney.title }?.let {
                        Text(it, color = Color(0xFFF3E5AB), style = MaterialTheme.typography.labelMedium, maxLines = 2)
                    }
                }
            }
        } else Box(Modifier.fillMaxWidth().height(222.dp)) {
            if (selected != null && cardArtwork != null) cardArtwork(selected, false, Modifier.fillMaxSize())
            else artwork(selected?.backdrop, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                listOf(Navy, Navy.copy(alpha = .62f), Navy.copy(alpha = .06f)))))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                listOf(Color.Transparent, Navy.copy(alpha = .82f)))))
            Column(Modifier.align(Alignment.CenterStart).fillMaxWidth(.70f).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(heading, color = Gold, style = MaterialTheme.typography.headlineMedium, maxLines = 1)
                if (selected != null) {
                    if (titleArtwork != null) titleArtwork(selected, false)
                    else Text(selected.title, color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                }
                val remoteEditorial = LocalOcProtectedSession.current?.loadJourney != null
                val context = (if (universeHeader != null) focusedCard?.reason else selected?.reason)?.takeIf { remoteEditorial }
                Text(context ?: subtitle, color = Color(0xFFC8D3E0),
                    style = MaterialTheme.typography.bodyMedium, maxLines = if (context != null) 3 else 2)
                if (universeHeader != null && focusedCard != null) {
                    Text(focusedCard.title, color = Color(0xFFF3E5AB),
                        style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    cardLabels[focusedCard.id]?.let { Text(it, color = Color(0xFF83DFA2),
                        style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                }
                editorialDefaultLabel?.let {
                    Text(it, color = Color(0xFFF3E5AB), style = MaterialTheme.typography.labelMedium, maxLines = 2)
                }
            }
        }
        val mainShelf = shownShelves.firstOrNull()?.takeIf { universeStyle && it.id == "main" }
        val mainLabel = mainShelf?.let { shelf ->
            when {
                shelf.title == "Escolha sua jornada" -> "Escolha sua jornada"
                chosenJourneyId != null && chosenJourneyId != completeJourneyId -> "Minha jornada principal"
                shelf.cards.any { it.id == completeJourneyId } ->
                    if (shelf.cards.size == 1) "Ordem completa" else "Ordem completa e principais"
                else -> if (shelf.cards.size == 1) "Jornada principal" else "Jornadas principais"
            }
        }
        if (mainLabel != null && listState.firstVisibleItemIndex == 0) {
            Row(Modifier.sidebarPageContent().fillMaxWidth().padding(horizontal = 36.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OcEditorialMark(Modifier.size(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(mainLabel, color = Gold, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    mainShelf?.subtitle?.let { Text(it, color = Color(0xFFC8D3E0), style = MaterialTheme.typography.bodySmall, maxLines = 2) }
                }
            }
        }
        androidx.compose.foundation.lazy.LazyColumn(Modifier.sidebarPageContent().fillMaxWidth().weight(1f), state = listState,
            contentPadding = if (menu || universeStyle) PaddingValues(start = 36.dp, end = 36.dp, bottom = 16.dp) else PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (menu && shownShelves.isEmpty()) item {
                Text("Nenhuma cronologia encontrada.", color = Color.White)
            }
            items(shownShelves, key = { it.id }) { shelf ->
                    val index = shownShelves.indexOf(shelf)
                    val previous = shownShelves.getOrNull(index - 1)
                    if ((menu && previous?.sectionTitle != shelf.sectionTitle) ||
                        (universeStyle && previous?.id == "main" && shelf.id != "main")) {
                        Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (previous != null) Box(Modifier.fillMaxWidth().height(1.dp).background(Gold))
                            if (menu) shelf.sectionTitle?.let {
                                Text(it, color = Gold, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                shelf.sectionSubtitle?.let { description ->
                                    Text(description, color = Color(0xFFC8D3E0), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                }
                            }
                        }
                    }
                val target = initial?.takeIf { id -> shelf.cards.any { it.id == id } }
                val label = when {
                    menu -> shelf.title
                    universeStyle && shelf.id == "main" && chosenJourneyId != null && chosenJourneyId != completeJourneyId ->
                        "Minha jornada principal"
                    universeStyle && shelf.id == "main" && shelf.cards.any { it.id == completeJourneyId } ->
                        if (shelf.cards.size == 1) "Ordem completa" else "Ordem completa e principais"
                    universeStyle && shelf.id == "main" -> if (shelf.cards.size == 1) "Jornada principal" else "Jornadas principais"
                    else -> shelf.title
                }
                OcIsolatedRow(label, shelf.cards, false, onSelect,
                    artwork = artwork, requestedFocusId = target, focusRequestToken = focusRequestToken,
                    onFocused = { id -> focusedId = id; restorePending = false; onFocused(id) },
                    titleArtwork = titleArtwork, primaryJourneyId = primaryJourneyId,
                    cardArtwork = cardArtwork, showHero = false,
                    restoreFocus = restorePending && query.isBlank() && target != null, cardLabels = cardLabels, imageOnly = menu,
                    universeStyle = universeStyle, featuredJourneyId = featuredJourneyId, completeJourneyId = completeJourneyId,
                    chosenJourneyId = chosenJourneyId,
                    showHeading = shelf.id != mainShelf?.id, headingSubtitle = shelf.subtitle,
                    onLongSelect = onChooseCover?.let { choose -> { card -> choose(card.id) } },
                    editorialPosterMenu = menu && editorialPosterMode)
            }
            if (menu && menuAttribution != null) item {
                var credits by remember { mutableStateOf(false) }
                Card(onClick = { credits = true },
                    scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
                    colors = CardDefaults.colors(containerColor = Surface, focusedContainerColor = Color(0xFF26334B))) {
                    Text("Cr\u00e9ditos e fontes", Modifier.padding(12.dp), color = Color(0xFFF3E5AB))
                }
                if (credits) com.nuvio.tv.ui.components.NuvioDialog(onDismiss = { credits = false },
                    title = "Cr\u00e9ditos e fontes", solidWithoutBlur = true) {
                    Text(menuAttribution, color = Color.White)
                    com.nuvio.tv.ui.components.PanelActionRow("Fechar", { credits = false })
                }
            }
        }
        }
    }
}
