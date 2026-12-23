@file:OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package com.nuvio.tv.ui.screens.scout

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Public
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.focusable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.core.image.sizedHomeArtworkUrl
import com.nuvio.tv.core.scout.SCOUT_TASTE_MIN_TITLES
import com.nuvio.tv.core.scout.SCOUT_TASTE_TITLES
import com.nuvio.tv.core.scout.ScoutSlices
import com.nuvio.tv.core.scout.ScoutTasteBar
import com.nuvio.tv.core.scout.ScoutTastePerson
import com.nuvio.tv.domain.model.ScoutPick
import com.nuvio.tv.domain.model.ScoutRating
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.components.NuvioScrollDefaults
import com.nuvio.tv.ui.scout.ScoutRateChip
import com.nuvio.tv.ui.scout.ScoutRatingIcon
import com.nuvio.tv.ui.screens.home.MODERN_LANDSCAPE_LOGO_GRADIENT
import com.nuvio.tv.ui.screens.settings.ScoutThumbsPage
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.rememberRawSvgPainter
import com.nuvio.tv.ui.v2.appearance.LocalV2Appearance
import com.nuvio.tv.ui.v2.components.AvatarModel
import com.nuvio.tv.ui.v2.components.NuvioAvatar
import com.nuvio.tv.ui.v2.components.nuvioV2Focus
import java.util.Locale

private val TASTE_CHART_WIDTH = 290.dp
private val TASTE_DECADES_WIDTH = 270.dp
private val CHART_GAP = 40.dp
private val CHARTS_DROP = 28.dp
private val CHART_BODY = 112.dp
private val CHART_LINE = 26.dp
private val LEARN_BUTTON = 150.dp
private const val SOFTER_BAR = .55f
private const val DECADE_SLOTS = 6
private val FACE_NAME_ROOM = 52.dp
private val FACE_SMALLEST = 72.dp
private const val BACKDROP_WIDTH = 500
private const val POSTER_IMAGE_WIDTH = 342

private fun genreRes(key: String): Int? = ScoutSlices.byId("genre_$key")?.titleRes?.takeIf { it != 0 }

@Composable
private fun genreName(key: String): String? = genreRes(key)?.let { stringResource(it) }

@Composable
private fun countryName(code: String): String = remember(code) { Locale("", code).displayCountry }

@Composable
private fun decadeName(key: String): String = stringResource(R.string.scout_slice_decade, key)

private const val TASTE_LINES = 3
private val TasteCyan = Color(0xFF54DDEB)
private val TasteGold = Color(0xFFF4C76C)
private val TasteRose = Color(0xFFFF83AE)
private val TasteGreen = Color(0xFF8EE5A4)
private val TastePurple = Color(0xFFC5A0FF)
private val TasteSurface = Color(0xFF101C2B)

@Composable
private fun Modifier.tastePanel(accent: Color, radius: Dp = 14.dp): Modifier {
    val shape = RoundedCornerShape(radius)
    return background(TasteSurface, shape)
        .background(Brush.horizontalGradient(listOf(accent.copy(alpha = .12f), Color.Transparent)), shape)
        .border(1.dp, accent.copy(alpha = .30f), shape)
}

internal const val SCOUT_ROW_TITLES = "titles"
internal const val SCOUT_ROW_DIRECTORS = "directors"
internal const val SCOUT_ROW_ACTORS = "actors"
private const val SCOUT_ROW_LEARN = "learn"

/** The upper part of the Your taste tab: the headline and three charts, straight on the picture. */
@Composable
internal fun ScoutTasteHero(state: ScoutTasteState, focus: (String) -> Modifier,
    onStat: (ScoutRating?) -> Unit, onGenre: (String) -> Unit,
    onOpenEvidence: (String, String) -> Unit = { _, _ -> }) {
    val summary = state.summary
    var expandedChart by remember(state.profile.profileId, state.selectionRevision) { mutableStateOf<Int?>(null) }
    var evidence by remember(state.profile.profileId, state.selectionRevision) { mutableStateOf<Pair<String, String>?>(null) }
    fun openEvidence(key: String, label: String) { evidence = key to label }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            state.working -> Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
                Text(stringResource(R.string.scout_taste_working, state.done, state.total), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = NuvioTheme.colors.TextPrimary)
                Text(stringResource(R.string.scout_taste_working_sub), style = scoutReadingStyle(), color = NuvioTheme.colors.TextSecondary)
                ScoutTrack(state.done.toFloat() / state.total.coerceAtLeast(1), Modifier.fillMaxWidth(.4f))
            }
            state.titlesUsed < SCOUT_TASTE_MIN_TITLES -> Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
                Text(stringResource(R.string.scout_taste_new), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = NuvioTheme.colors.TextPrimary)
                Text(stringResource(R.string.scout_taste_new_sub), style = scoutReadingStyle(), color = NuvioTheme.colors.TextSecondary)
            }
        }
        if (state.inventoryTotal > 0) {
            Text(stringResource(R.string.scout_history_coverage, state.titlesUsed, state.inventoryTotal),
                style = scoutReadingStyle(), color = NuvioTheme.colors.TextSecondary)
        }
        ScoutTasteHead(state, focus, onStat) { openEvidence("lately", "Ultimamente") }
        if (summary.isEmpty) return@Column
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val genres = summary.genres.mapNotNull { bar -> genreName(bar.key)?.let { bar to it } }.take(TASTE_LINES)
            ScoutChart(stringResource(R.string.scout_taste_genres), Modifier.weight(1f), focus("taste_chart_genres"), TasteCyan, Icons.Default.Movie, { expandedChart = 0 }) {
                ScoutChartLines(genres.size) {
                    genres.forEachIndexed { index, (bar, name) ->
                        ScoutGenreRow(name, bar.share, index == 0, onClick = { openEvidence("genre:${bar.key}", name) }, modifier = focus("taste_genre_${bar.key}"), accent = TasteCyan)
                    }
                }
            }
            ScoutChart(stringResource(R.string.scout_taste_decades), Modifier.weight(1f), focus("taste_chart_decades"), TasteGold, Icons.Default.DateRange, { expandedChart = 1 }) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    summary.decades.sortedByDescending { it.share }.take(TASTE_LINES).forEach { bar ->
                        val label = decadeName(bar.key)
                        ScoutGenreRow(label, bar.share, false, { openEvidence("decade:${bar.key}", label) },
                            focus("taste_decade_${bar.key}"), accent = TasteGold)
                    }
                }
            }
            val countries = summary.countries.take(TASTE_LINES)
            ScoutChart(stringResource(R.string.scout_taste_from), Modifier.weight(1f), focus("taste_chart_from"), TastePurple, Icons.Default.Public, { expandedChart = 2 }) {
                ScoutChartLines(countries.size) {
                    countries.forEachIndexed { index, bar ->
                        val label = countryName(bar.key)
                    ScoutGenreRow(label, bar.share, index == 0, { openEvidence("country:${bar.key}", label) },
                        focus("taste_country_${bar.key}"), accent = TastePurple)
                    }
                }
            }
        }
    }
    expandedChart?.let { chart ->
        val rows = when (chart) { 0 -> summary.allGenres; 1 -> summary.allDecades; else -> summary.allCountries }
        val title = stringResource(when (chart) { 0 -> R.string.scout_taste_genres; 1 -> R.string.scout_taste_decades; else -> R.string.scout_taste_from })
        NuvioDialog(onDismiss = { expandedChart = null }, title = title) {
            androidx.compose.foundation.lazy.LazyColumn(Modifier.height(220.dp)) {
                items(rows, key = { it.key }) { bar ->
                    val name = when (chart) { 0 -> genreName(bar.key) ?: bar.key; 1 -> decadeName(bar.key); else -> countryName(bar.key) }
                    val prefix = when (chart) { 0 -> "genre"; 1 -> "decade"; else -> "country" }
                    ScoutGenreRow(name, bar.share, false, {
                        expandedChart = null
                        openEvidence("$prefix:${bar.key}", name)
                    }, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), accent = when (chart) { 0 -> TasteCyan; 1 -> TasteGold; else -> TastePurple })
                }
            }
            ScoutChip(stringResource(R.string.scout_cancel), onClick = { expandedChart = null })
        }
    }
    evidence?.let { (key, label) ->
        val rows = state.evidence[key].orEmpty()
        val first = remember(key) { FocusRequester() }
        NuvioDialog(onDismiss = { evidence = null }, title = label,
            subtitle = "Títulos pessoais com metadados disponíveis", width = 680.dp) {
            if (key.startsWith("genre:")) ScoutChip(stringResource(R.string.scout_signature_genre_options), onClick = {
                evidence = null
                onGenre(key.removePrefix("genre:"))
            }, modifier = Modifier.fillMaxWidth().focusRequester(first), primary = true)
            if (rows.isEmpty()) Text(stringResource(R.string.scout_signature_no_evidence))
            else androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 240.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(rows, key = { it.type + "|" + it.id }) { title ->
                    Card(onClick = { evidence = null; onOpenEvidence(title.id, title.type) },
                        modifier = Modifier.fillMaxWidth(),
                        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
                        colors = CardDefaults.colors(containerColor = TasteSurface, focusedContainerColor = Color(0xFF25364A)),
                        border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, TasteGold), shape = RoundedCornerShape(10.dp))),
                        shape = CardDefaults.shape(RoundedCornerShape(10.dp))) {
                        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(Modifier.size(38.dp, 56.dp).clip(RoundedCornerShape(5.dp)).background(Color(0xFF263449)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Movie, null, Modifier.size(20.dp), tint = TasteCyan)
                                ScoutVisiblePoster(title, state.profile.profileId, state.selectionRevision, Modifier.fillMaxSize())
                            }
                            Text(title.name, maxLines = 2)
                        }
                    }
                }
            }
            ScoutChip(stringResource(R.string.scout_cancel), onClick = { evidence = null })
        }
        LaunchedEffect(key) { if (key.startsWith("genre:")) first.requestFocusAfterFrames() }
    }
}

/** Same title line and same body height for every chart, however much each one has to show. */
@Composable
private fun ScoutChart(title: String, panelModifier: Modifier, modifier: Modifier, accent: Color, icon: ImageVector, onExpand: () -> Unit, body: @Composable () -> Unit) {
    Column(panelModifier.tastePanel(accent).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ScoutChip(title, onExpand, modifier.fillMaxWidth(), compact = true,
            icon = { Icon(icon, null, Modifier.size(18.dp), tint = accent) })
        Box(Modifier.fillMaxWidth().height(CHART_BODY)) { body() }
    }
}

/** First line at the top of the chart, last line at the bottom, with empty slots kept when there are fewer. */
@Composable
private fun ScoutChartLines(filled: Int, lines: @Composable () -> Unit) {
    val towardsEnd = if (LocalLayoutDirection.current == LayoutDirection.Rtl) FocusDirection.Left else FocusDirection.Right
    Column(
        modifier = Modifier
            .fillMaxSize()
            .focusProperties { onExit = { if (requestedFocusDirection == towardsEnd) cancelFocusChange() } }
            .focusGroup(),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        lines()
        repeat((TASTE_LINES - filled).coerceAtLeast(0)) { Spacer(Modifier.height(CHART_LINE)) }
    }
}

/** The lower part of the Your taste tab: what shapes the picks, as titles, directors or actors. */
@Composable
internal fun ScoutTasteBottom(
    state: ScoutTasteState,
    viewModel: ScoutTasteViewModel,
    height: Dp,
    slot: Dp,
    focus: (String) -> Modifier,
    onOpenTitle: (String, String) -> Unit,
    onOpenPerson: (Int, String, Boolean) -> Unit,
    onThumbs: () -> Unit,
    onStartFresh: () -> Unit
) {
    val settings = state.profile.settings
    Column(Modifier.padding(top = NuvioTheme.spacing.xs), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        TasteSectionTitle(stringResource(R.string.scout_taste_shaping_short), TasteGold, Icons.Default.Star)
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            val wide = maxWidth >= 760.dp
            val tile = if (wide) 76.dp else slot.coerceAtLeast(76.dp)
            val faces = (tile * 1.5f).coerceAtLeast(FACE_SMALLEST)
            val films: @Composable (Modifier) -> Unit = { panel ->
                Column(panel.tastePanel(TasteCyan).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TasteSectionTitle(stringResource(R.string.scout_taste_titles), TasteCyan, Icons.Default.Movie)
                    if (state.shaping.isEmpty()) Text(stringResource(R.string.scout_signature_no_evidence))
                    else LazyRow(contentPadding = PaddingValues(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.shaping, key = { it.type + "|" + it.id }) { title ->
                            ScoutPosterTile(title, tile, state.profile.profileId, state.selectionRevision, onClick = { onOpenTitle(title.id, title.type) },
                                modifier = focus("taste_title_${title.id}"))
                        }
                    }
                }
            }
            val directors: @Composable (Modifier) -> Unit = { panel ->
                Column(panel.tastePanel(TasteGold).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TasteSectionTitle(stringResource(R.string.scout_taste_directors), TasteGold, Icons.Default.Movie)
                    if (state.summary.directors.isEmpty()) Text(stringResource(R.string.scout_signature_no_evidence))
                    else ScoutFaceRow(state.summary.directors, faces, tile, { focus("director_$it") }, onOpenPerson)
                }
            }
            val actors: @Composable (Modifier) -> Unit = { panel ->
                Column(panel.tastePanel(TastePurple).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TasteSectionTitle(stringResource(R.string.scout_taste_actors), TastePurple, Icons.Default.Person)
                    if (state.summary.actors.isEmpty()) Text(stringResource(R.string.scout_signature_no_evidence))
                    else ScoutFaceRow(state.summary.actors, faces, tile, { focus("actor_$it") }, onOpenPerson)
                }
            }
            if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                films(Modifier.weight(1f)); directors(Modifier.weight(1f)); actors(Modifier.weight(1f))
            } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                films(Modifier.fillMaxWidth()); directors(Modifier.fillMaxWidth()); actors(Modifier.fillMaxWidth())
            }
        }
        if (settings.ratingsEnabled) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp).tastePanel(TasteGreen).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TasteSectionTitle(stringResource(R.string.scout_taste_learn), TasteGreen, Icons.Default.ThumbUp)
                val pick = state.nudge
                if (pick != null) ScoutLearn(pick, height.coerceAtLeast(132.dp), onRate = {
                    if (viewModel.canOpenTasteSnapshot(state)) viewModel.rate(pick, it)
                }, onSkip = {
                    if (viewModel.canOpenTasteSnapshot(state)) viewModel.skip(pick)
                }, focus = null)
                else Text(stringResource(R.string.scout_signature_learn_empty),
                    color = NuvioTheme.colors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = ScoutFocusRoom),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (settings.ratingsEnabled && state.thumbs > 0)
                ScoutWord(stringResource(R.string.scout_taste_thumbs, state.thumbs), onThumbs, focus("taste_thumbs"))
            if (state.thumbs > 0)
                ScoutWord(stringResource(R.string.scout_taste_start_fresh), onStartFresh, focus("taste_fresh"))
        }
    }
}

@Composable
private fun TasteSectionTitle(title: String, accent: Color, icon: ImageVector) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = accent)
        Text(title, style = MaterialTheme.typography.titleMedium, color = accent,
            fontWeight = FontWeight.SemiBold, maxLines = 2, modifier = Modifier.weight(1f))
        Box(Modifier.width(16.dp).height(1.dp).background(accent.copy(alpha = .5f)))
    }
}

@Composable
private fun ScoutPosterTile(title: ScoutShapingTitle, width: Dp, expectedOwner: Int, expectedRevision: Long, onClick: () -> Unit, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    val v2 = LocalV2Appearance.current != null
    val shape = RoundedCornerShape(NuvioTheme.radii.md)
    Card(
        onClick = onClick,
        modifier = modifier
            .size(width = width, height = width * 1.5f)
            .onFocusChanged { focused = it.isFocused }
            .nuvioV2Focus(focused, shape, stationary = true),
        shape = CardDefaults.shape(shape),
        scale = CardDefaults.scale(focusedScale = 1f),
        colors = CardDefaults.colors(containerColor = NuvioTheme.colors.BackgroundCard, focusedContainerColor = NuvioTheme.colors.BackgroundCard),
        border = CardDefaults.border(
            focusedBorder = if (v2) Border.None else Border(NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs), shape = shape)
        )
    ) {
        Box(Modifier.fillMaxSize()) {
            Text(title.name, modifier = Modifier.align(Alignment.Center).padding(10.dp),
                maxLines = 4, color = NuvioTheme.colors.TextPrimary)
            ScoutVisiblePoster(title, expectedOwner, expectedRevision, Modifier.fillMaxSize())
            title.rating?.let { thumb ->
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(NuvioTheme.spacing.xs)
                        .background(NuvioTheme.colors.Background.copy(alpha = .72f), RoundedCornerShape(NuvioTheme.radii.full))
                        .padding(horizontal = NuvioTheme.spacing.xs, vertical = NuvioTheme.spacing.xxs)
                ) { ScoutRatingIcon(thumb, 14.dp) }
            }
        }
    }
}

@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
internal interface ScoutVisibleArtworkEntryPoint {
    fun profileManager(): com.nuvio.tv.core.profile.ProfileManager
    fun tmdbService(): com.nuvio.tv.core.tmdb.TmdbService
    fun tmdbMetadataService(): com.nuvio.tv.core.tmdb.TmdbMetadataService
    fun ratingLimitGate(): com.nuvio.tv.core.ratinglimit.RatingLimitGate
    fun layoutPreferenceDataStore(): com.nuvio.tv.data.local.LayoutPreferenceDataStore
}

/** Only visible tiles resolve missing or failed art via the existing ID resolver and caches. */
@Composable
internal fun ScoutVisiblePoster(title: ScoutShapingTitle, expectedOwner: Int, expectedRevision: Long, modifier: Modifier,
    expectedHistoryOwner: com.nuvio.tv.core.scout.ProfileHistoryOwner? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val entry = remember(context) {
        dagger.hilt.android.EntryPointAccessors.fromApplication(context, ScoutVisibleArtworkEntryPoint::class.java)
    }
    val profiles = remember(entry) { entry.profileManager() }
    val owner by profiles.activeProfileId.collectAsStateWithLifecycle()
    val revision by profiles.profileSelectionRevision.collectAsStateWithLifecycle()
    val generation by profiles.profileHistoryGenerationChanges.collectAsStateWithLifecycle()
    val ready by profiles.activeProfileReady.collectAsStateWithLifecycle()
    val configured by com.nuvio.tv.core.tmdb.TmdbApiKey.configured.collectAsStateWithLifecycle()
    // The history consumer is restricted by its captured owner and rating-limit gate.
    // The existing Scout consumer keeps its original behavior.
    val historyGate = if (expectedHistoryOwner != null) remember(entry) { entry.ratingLimitGate() } else null
    val historyIdentity = if (expectedHistoryOwner != null) {
        val identities by profiles.profiles.collectAsStateWithLifecycle()
        val gateLimits = requireNotNull(historyGate).limits.collectAsStateWithLifecycle().value
        com.nuvio.tv.core.scout.profileHistoryOwner(owner, revision, generation, ready,
            identities.map { it.id to it.serverProfileId }) == expectedHistoryOwner &&
            gateLimits[expectedHistoryOwner.id] == null && requireNotNull(historyGate).limitFor(expectedHistoryOwner.id) == null
    } else true
    fun historyAllowedNow(): Boolean {
        val captured = expectedHistoryOwner ?: return true
        val live = com.nuvio.tv.core.scout.profileHistoryOwner(profiles.activeProfileId.value,
            profiles.profileSelectionRevision.value, profiles.profileHistoryGenerationChanges.value,
            profiles.activeProfileReady.value, profiles.profiles.value.map { it.id to it.serverProfileId })
        return live == captured && historyGate != null && historyGate.limitFor(captured.id) == null
    }
    val allowedOwner = expectedOwner > 0 && ready && owner == expectedOwner &&
        revision == expectedRevision && historyIdentity && historyAllowedNow()
    // Reuse the current personal-library preference, never carry a pattern across profile changes.
    val pattern = if (allowedOwner) androidx.compose.runtime.key(expectedOwner, expectedRevision, generation) {
        val flow = remember(entry, expectedOwner) {
            entry.layoutPreferenceDataStore().observeCustomPosterPatternForProfile(
                expectedOwner, com.nuvio.tv.core.poster.CustomPosterScreen.LIBRARY)
        }
        flow.collectAsStateWithLifecycle(initialValue = "").value
    } else ""
    val customUrl = remember(pattern, title.id, title.type) {
        if (pattern.isBlank() || title.type !in setOf("movie", "series", "tv")) null
        else com.nuvio.tv.core.poster.CustomPosterUrlResolver.resolve(
            pattern, com.nuvio.tv.core.poster.CustomPosterUrlResolver.extractIds(title.id),
            if (title.type == "movie") "movie" else "series")
    }
    var customFailed by remember(owner, revision, generation, title.id, title.type, customUrl, expectedHistoryOwner) {
        mutableStateOf(false)
    }
    val provided = title.poster?.takeIf(String::isNotBlank)
    var failed by remember(owner, revision, generation, title.id, title.type, provided, expectedHistoryOwner) { mutableStateOf(false) }
    var recovered by remember(owner, revision, generation, title.id, title.type, provided, configured, expectedHistoryOwner) { mutableStateOf<String?>(null) }
    LaunchedEffect(owner, revision, generation, ready, expectedOwner, expectedRevision, title.id, title.type, provided, failed, configured, expectedHistoryOwner, historyIdentity, customUrl, customFailed) {
        if (!ready || owner != expectedOwner || revision != expectedRevision || !configured ||
            !historyIdentity || !historyAllowedNow() || (provided != null && !failed) ||
            (customUrl != null && !customFailed)) return@LaunchedEffect
        val type = when (title.type) {
            "movie" -> com.nuvio.tv.domain.model.ContentType.MOVIE
            "series", "tv" -> com.nuvio.tv.domain.model.ContentType.SERIES
            else -> return@LaunchedEffect
        }
        val id = entry.tmdbService().ensureTmdbId(title.id, if (title.type == "movie") "movie" else "tv")
            ?.takeIf { it.matches(Regex("[1-9][0-9]{0,8}")) } ?: return@LaunchedEffect
        if (!historyAllowedNow()) return@LaunchedEffect
        val art = entry.tmdbMetadataService().fetchPosterArt(id, type, "pt-BR")
        if (historyAllowedNow() && profiles.activeProfileReady.value && profiles.activeProfileId.value == owner &&
            profiles.profileSelectionRevision.value == revision && profiles.profileHistoryGenerationChanges.value == generation) {
            recovered = (if (expectedHistoryOwner != null) art?.poster else art?.poster ?: art?.backdrop)?.takeIf(String::isNotBlank)
        }
    }
    val originalUrl = if (failed || provided == null) recovered else provided
    val useCustom = customUrl != null && !customFailed
    val url = if (useCustom) customUrl else originalUrl
    if (allowedOwner && historyAllowedNow() && url != null) {
        val fallback = originalUrl?.takeIf { useCustom && it != url }
        val model = remember(context, url, fallback) {
            val builder = coil3.request.ImageRequest.Builder(context)
                .data(sizedHomeArtworkUrl(url, POSTER_IMAGE_WIDTH))
            if (fallback != null) builder.memoryCacheKeyExtras(mapOf(
                com.nuvio.tv.core.image.CustomPosterFallbackInterceptor.FALLBACK_URL_KEY to
                    sizedHomeArtworkUrl(fallback, POSTER_IMAGE_WIDTH)))
            builder.build()
        }
        AsyncImage(model = model, contentDescription = title.name,
            modifier = modifier, contentScale = ContentScale.Crop,
            onError = {
                if (useCustom) customFailed = true
                if (!failed && provided != null) failed = true
            })
    }
}

@Composable
private fun ScoutFaceRow(people: List<ScoutTastePerson>, size: Dp, slot: Dp, focus: (String) -> Modifier, onOpen: (Int, String, Boolean) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(people, key = { it.id }) { person ->
            ScoutFace(person, size, slot, onClick = { onOpen(person.id, person.name, person.crew) }, modifier = focus("taste_person_${person.id}"))
        }
    }
}

/** What pressing a genre offers, and the question before starting over. */
@Composable
internal fun ScoutTasteDialogs(
    viewModel: ScoutTasteViewModel,
    thumbs: Int,
    chosenGenre: String?,
    onCloseGenre: () -> Unit,
    onOpenSlice: (String) -> Unit,
    confirmFresh: Boolean,
    onCloseFresh: () -> Unit,
    onFresh: () -> Unit
) {
    chosenGenre?.let { key ->
        val name = genreName(key).orEmpty()
        val show = remember { FocusRequester() }
        NuvioDialog(onDismiss = onCloseGenre, title = name) {
            Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                ScoutChip(
                    stringResource(R.string.scout_genre_show, name),
                    onClick = {
                        onCloseGenre()
                        onOpenSlice("genre_$key")
                    },
                    modifier = Modifier.fillMaxWidth().focusRequester(show)
                )
                ScoutChip(
                    stringResource(R.string.scout_genre_leave_out, name),
                    onClick = {
                        onCloseGenre()
                        key.toIntOrNull()?.let(viewModel::leaveOut)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        LaunchedEffect(Unit) { show.requestFocusAfterFrames() }
    }
    if (confirmFresh) {
        val cancel = remember { FocusRequester() }
        NuvioDialog(
            onDismiss = onCloseFresh,
            title = stringResource(R.string.scout_fresh_title),
            subtitle = pluralStringResource(R.plurals.scout_fresh_body, thumbs, thumbs)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                ScoutChip(stringResource(R.string.scout_cancel), onClick = onCloseFresh, modifier = Modifier.weight(1f).focusRequester(cancel))
                ScoutChip(
                    stringResource(R.string.scout_taste_start_fresh),
                    onClick = {
                        onCloseFresh()
                        viewModel.startFresh()
                        onFresh()
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        LaunchedEffect(Unit) { cancel.requestFocusAfterFrames() }
    }
}

@Composable
private fun ScoutTasteHead(state: ScoutTasteState, focus: (String) -> Modifier, onStat: (ScoutRating?) -> Unit,
    onLately: () -> Unit) {
    val summary = state.summary
    val genres = summary.genres.mapNotNull { genreName(it.key) }.take(2)
    val portuguese = LocalConfiguration.current.locales[0].language == "pt"
    val decades = if (portuguese) summary.topDecades else summary.topDecades.map { decadeName(it) }
    val headline = buildString {
        if (genres.size >= 2) append(stringResource(R.string.scout_taste_headline_two, genres[0], genres[1]))
        else if (genres.size == 1) append(stringResource(R.string.scout_taste_headline_one, genres[0]))
        if (genres.isNotEmpty()) {
            if (decades.size >= 2) append(stringResource(R.string.scout_taste_headline_decades, decades[0], decades[1]))
            else if (decades.size == 1) append(stringResource(R.string.scout_taste_headline_decade, decades[0]))
        }
    }
    val latelyGenre = summary.latelyGenre?.let { genreName(it.toString()) }
    val latelyCountry = summary.latelyCountry?.let { countryName(it) }
    val lately = when {
        latelyGenre != null && latelyCountry != null -> stringResource(R.string.scout_taste_lately_both, latelyGenre, latelyCountry)
        latelyGenre != null -> stringResource(R.string.scout_taste_lately_genre, latelyGenre)
        latelyCountry != null -> stringResource(R.string.scout_taste_lately_country, latelyCountry)
        else -> null
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
    ) {
        if (headline.isNotBlank()) {
            val highlights = (genres + decades).filter { it.isNotBlank() }.distinct()
            val emphasis = buildAnnotatedString {
                append(headline)
                highlights.forEach { word ->
                    val start = headline.indexOf(word)
                    if (start >= 0) addStyle(SpanStyle(color = TasteGold, fontWeight = FontWeight.Bold), start, start + word.length)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(3.dp).height(48.dp).background(TasteGold, RoundedCornerShape(2.dp)))
                Text(emphasis, style = MaterialTheme.typography.headlineMedium, color = NuvioTheme.colors.TextPrimary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
        }
        if (lately != null) {
            Card(onClick = onLately, modifier = focus("taste_lately").fillMaxWidth(),
                scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
                colors = CardDefaults.colors(containerColor = NuvioTheme.colors.BackgroundCard,
                    focusedContainerColor = Color(0xFF302A20))) {
                Text(lately, Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium,
                    color = NuvioTheme.colors.TextPrimary, maxLines = 2)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ScoutStat(state.watchedCount, stringResource(R.string.scout_taste_stat_watched), Modifier.weight(1f).then(focus("taste_stat_watched")), TasteCyan, Icons.Default.Movie) { onStat(null) }
            ScoutStat(state.loved, stringResource(R.string.scout_taste_stat_loved), Modifier.weight(1f).then(focus("taste_stat_loved")), TasteRose, Icons.Default.Favorite) { onStat(ScoutRating.LOVE) }
            ScoutStat(state.liked, stringResource(R.string.scout_taste_stat_liked), Modifier.weight(1f).then(focus("taste_stat_liked")), TasteGreen, Icons.Default.ThumbUp) { onStat(ScoutRating.LIKE) }
            ScoutStat(state.notForMe, stringResource(R.string.scout_taste_stat_no), Modifier.weight(1f).then(focus("taste_stat_no")), TastePurple, Icons.Default.Block) { onStat(ScoutRating.NOT_FOR_ME) }
        }
    }
}

@Composable
private fun ScoutStat(value: Int, label: String, modifier: Modifier, accent: Color, icon: ImageVector, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Card(onClick = { if (value > 0) onClick() }, modifier = modifier,
        shape = CardDefaults.shape(shape), scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
        colors = CardDefaults.colors(containerColor = TasteSurface, focusedContainerColor = TasteSurface),
        border = CardDefaults.border(border = Border(BorderStroke(1.dp, accent.copy(alpha = .55f)), shape = shape),
            focusedBorder = Border(BorderStroke(2.dp, accent), shape = shape))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 74.dp)
            .background(Brush.horizontalGradient(listOf(accent.copy(alpha = .20f), accent.copy(alpha = .04f))), shape)
            .padding(horizontal = 10.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(25.dp), tint = accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(value.toString(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White)
                Text(label, style = MaterialTheme.typography.labelMedium, color = accent, maxLines = 2)
            }
        }
    }
}

@Composable
private fun ScoutGenreRow(name: String, share: Float, strongest: Boolean, onClick: () -> Unit, modifier: Modifier, accent: Color = TasteCyan) {
    var focused by remember { mutableStateOf(false) }
    val v2 = LocalV2Appearance.current != null
    val shape = RoundedCornerShape(NuvioTheme.radii.sm)
    Card(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .then(if (v2) Modifier.nuvioV2Focus(focused, shape, stationary = true) else Modifier),
        shape = CardDefaults.shape(shape),
        scale = CardDefaults.scale(focusedScale = 1f),
        colors = CardDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = NuvioTheme.colors.Secondary.copy(alpha = .2f)),
        border = CardDefaults.border(
            focusedBorder = if (v2) Border.None else Border(NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs), shape = shape)
        )
    ) {
        ScoutBarLine(name, share, strongest, Modifier.padding(horizontal = NuvioTheme.spacing.xs, vertical = NuvioTheme.spacing.xxs), accent)
    }
}

@Composable
private fun ScoutBarLine(name: String, share: Float, strongest: Boolean, modifier: Modifier, accent: Color) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
    ) {
        Text(name, style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(.42f))
        ScoutTrack(share, Modifier.weight(.58f), strongest, accent)
    }
}

/** Six places, newest on the right, so the bars keep their width however many decades there are. */
@Composable
private fun ScoutDecades(decades: List<ScoutTasteBar>) {
    val shown = decades.takeLast(DECADE_SLOTS)
    val peak = shown.maxOfOrNull { it.share } ?: 1f
    val gap = Arrangement.spacedBy(NuvioTheme.spacing.xs)
    Column(Modifier.fillMaxSize().padding(horizontal = NuvioTheme.spacing.xs)) {
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = gap, verticalAlignment = Alignment.Bottom) {
            repeat(DECADE_SLOTS - shown.size) { Spacer(Modifier.weight(1f)) }
            shown.forEach { bar ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight((bar.share / peak.coerceAtLeast(.01f)).coerceIn(.04f, 1f))
                        .alpha(if (bar.share == peak) 1f else SOFTER_BAR)
                        .background(NuvioTheme.colors.Secondary, RoundedCornerShape(topStart = NuvioTheme.radii.xs, topEnd = NuvioTheme.radii.xs))
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(NuvioTheme.spacing.hairline).background(NuvioTheme.colors.TextPrimary.copy(alpha = .22f)))
        Row(Modifier.fillMaxWidth().padding(top = NuvioTheme.spacing.xxs), horizontalArrangement = gap) {
            repeat(DECADE_SLOTS - shown.size) { Spacer(Modifier.weight(1f)) }
            shown.forEach { bar ->
                Text(decadeName(bar.key), style = MaterialTheme.typography.labelSmall, color = NuvioTheme.colors.TextSecondary, maxLines = 1, overflow = TextOverflow.Clip, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ScoutFace(person: ScoutTastePerson, size: Dp, slot: Dp, onClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(8.dp)
    Card(onClick = onClick, modifier = modifier.size(slot, slot * 1.5f),
        shape = CardDefaults.shape(shape), scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
        colors = CardDefaults.colors(containerColor = TasteSurface, focusedContainerColor = TasteSurface),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, TasteGold), shape = shape))) {
        Box(Modifier.fillMaxSize()) {
            Icon(Icons.Default.Person, null, Modifier.align(Alignment.Center).size(32.dp), tint = TastePurple)
            if (!person.photo.isNullOrBlank()) AsyncImage(person.photo, person.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xF2070B19))))
                .padding(horizontal = 4.dp, vertical = 8.dp)) {
                Text(person.name, style = MaterialTheme.typography.labelSmall, color = Color.White,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ScoutLearn(
    pick: ScoutPick,
    height: Dp,
    onRate: (ScoutRating) -> Unit,
    onSkip: () -> Unit,
    focus: FocusRequester?
) {
    val shape = RoundedCornerShape(NuvioTheme.radii.md)
    val gap = Arrangement.spacedBy(NuvioTheme.spacing.sm)
    Row(
        modifier = Modifier.fillMaxWidth().height(height).clip(shape).scoutPanel(shape),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = (pick.backdrop ?: pick.poster)?.let { sizedHomeArtworkUrl(it, BACKDROP_WIDTH) },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.width(height * 16f / 9f).fillMaxHeight()
        )
        Column(
            modifier = Modifier.weight(1f).padding(horizontal = NuvioTheme.spacing.xl),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
        ) {
            Text(stringResource(R.string.scout_taste_seen, pick.name), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = NuvioTheme.colors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.scout_taste_learn_sub), style = scoutReadingStyle(), color = NuvioTheme.colors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val button = Modifier.width(LEARN_BUTTON)
        val rate: @Composable (ScoutRating) -> Unit = { rating ->
            ScoutRateChip(
                rating = rating,
                selected = false,
                onClick = { onRate(rating) },
                modifier = button,
                focusRequester = focus.takeIf { rating == ScoutRating.LIKE }
            )
        }
        Column(Modifier.padding(end = NuvioTheme.spacing.lg), verticalArrangement = gap) {
            Row(horizontalArrangement = gap) {
                rate(ScoutRating.NOT_FOR_ME)
                rate(ScoutRating.LIKE)
            }
            Row(horizontalArrangement = gap) {
                rate(ScoutRating.LOVE)
                ScoutChip(stringResource(R.string.scout_taste_not_seen), onClick = onSkip, modifier = button)
            }
        }
    }
}

@Composable
private fun ScoutTrack(share: Float, modifier: Modifier, strongest: Boolean = true, accent: Color = TasteCyan) {
    val shape = RoundedCornerShape(NuvioTheme.radii.full)
    Box(modifier.height(NuvioTheme.spacing.sm).background(NuvioTheme.colors.TextPrimary.copy(alpha = .12f), shape)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(share.coerceIn(0f, 1f)).alpha(if (strongest) 1f else SOFTER_BAR).background(accent, shape))
    }
}
