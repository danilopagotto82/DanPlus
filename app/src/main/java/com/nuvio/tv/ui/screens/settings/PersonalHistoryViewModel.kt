@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)
package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Border
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Tv
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.Icon
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.hilt.navigation.compose.hiltViewModel
import com.nuvio.tv.core.scout.HistoryPeriod
import com.nuvio.tv.core.scout.historyPeriods
import com.nuvio.tv.ui.scout.ScoutPageButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.onFocusChanged
import androidx.tv.material3.MaterialTheme
import com.nuvio.tv.ui.components.FocusMarqueeText
import com.nuvio.tv.ui.theme.NuvioTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.ratinglimit.RatingLimitGate
import com.nuvio.tv.core.scout.ProfileHistoryIndex
import com.nuvio.tv.core.scout.ProfileHistoryOwner
import com.nuvio.tv.core.scout.profileHistoryOwner
import com.nuvio.tv.core.scout.ReplayHistoryOwner
import com.nuvio.tv.core.scout.ReplayHistoryPresentation
import com.nuvio.tv.core.scout.replayHistoryDisplayOwner
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.ProfileStoreLifetime
import com.nuvio.tv.data.local.REPLAY_EVENT_STORE
import com.nuvio.tv.data.local.ReplayEventStore
import com.nuvio.tv.data.local.ReplayLocalRecoveryVault
import com.nuvio.tv.data.local.REPLAY_RECOVERY_STORE
import com.nuvio.tv.data.local.ScoutStore
import com.nuvio.tv.domain.model.ScoutRating
import com.nuvio.tv.core.scout.ReplayHistoryIndex
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

private const val HISTORY_PAGE_SIZE = 5

internal enum class ReplayRecoveryAction { SAVE, RESTORE }

internal data class PersonalHistoryState(
    val open: Boolean = false, val loading: Boolean = false, val unavailable: Boolean = false,
    val periods: List<HistoryPeriod> = emptyList(), val offset: Int = 0,
    val total: Int = 0,
    val replayMode: Boolean = false, val replays: List<ReplayHistoryPresentation.Row> = emptyList(),
    val replaySummary: ReplayHistoryIndex.Summary? = null, val replayRatingsAvailable: Boolean = false,
    val recoveryAction: ReplayRecoveryAction? = null, val recoveryCount: Int = 0,
    val recoveryMessage: Int? = null,
    val artworkOwner: ProfileHistoryOwner? = null
)

@HiltViewModel
class PersonalHistoryViewModel @Inject constructor(
    private val profiles: ProfileManager,
    private val watched: WatchedItemsPreferences,
    private val ratingLimits: RatingLimitGate,
    private val auth: AuthManager,
    private val factory: ProfileDataStoreFactory,
    private val scout: ScoutStore
) : ViewModel() {
    private val mutable = MutableStateFlow(PersonalHistoryState())
    internal val state = mutable.asStateFlow()
    private var owner: ProfileHistoryOwner? = null

    private var replayOwner: ReplayHistoryOwner? = null
    private var replayIndex: ReplayHistoryPresentation? = null
    private var job: Job? = null
    private var recoveryPreview: ReplayLocalRecoveryVault.Preview? = null
    private var recoveryApproval: java.util.concurrent.atomic.AtomicBoolean? = null

    private fun readOwner(): ProfileHistoryOwner? = profileHistoryOwner(
        profiles.activeProfileId.value, profiles.profileSelectionRevision.value,
        profiles.profileHistoryGenerationChanges.value, profiles.activeProfileReady.value,
        profiles.profiles.value.map { it.id to it.serverProfileId })

    private fun currentOwner(): ProfileHistoryOwner? {
        val captured = readOwner() ?: return null
        return captured.takeIf { readOwner() == it }
    }

    private fun canShow(captured: ProfileHistoryOwner): Boolean =
        currentOwner() == captured && ratingLimits.limitFor(captured.id) == null && currentOwner() == captured

    internal fun canOpenHistoryTitle(title: ProfileHistoryIndex.Title): Boolean {
        val captured = owner ?: return false
        val snapshot = mutable.value
        return snapshot.open && !snapshot.loading && !snapshot.unavailable && !snapshot.replayMode &&
            canShow(captured) && snapshot.periods.firstOrNull()?.let { it.titles + it.undatedTitles }?.any {
                it.id == title.id && it.movie == title.movie
            } == true && canShow(captured)
    }

    internal fun canOpenHistoryRating(vote: com.nuvio.tv.domain.model.ScoutRatingEntry): Boolean {
        val captured = owner ?: return false
        val snapshot = mutable.value
        return snapshot.open && !snapshot.loading && !snapshot.unavailable && !snapshot.replayMode &&
            canShow(captured) && vote.title.id.isNotBlank() &&
            vote.title.type.trim().lowercase() in setOf("movie", "tv", "series") &&
            snapshot.periods.firstOrNull()?.ratingRows?.contains(vote) == true && canShow(captured)
    }

    private fun displayOwner(captured: ProfileHistoryOwner): ReplayHistoryOwner? =
        replayHistoryDisplayOwner(captured, auth.currentUserId, auth.hasLiveSession())

    private fun canShowReplay(captured: ProfileHistoryOwner, account: ReplayHistoryOwner): Boolean =
        canShow(captured) && displayOwner(captured) == account &&
            canShow(captured) && displayOwner(captured) == account

    init {
        viewModelScope.launch {
            combine(profiles.activeProfileId, profiles.profileSelectionRevision,
                profiles.activeProfileReady, profiles.profileHistoryGenerationChanges, ratingLimits.limits) { _, _, _, _, _ -> Unit }
                .combine(profiles.profiles) { _, _ -> Unit }
                .combine(auth.authState) { _, _ -> Unit }
                .collect {
                    val captured = owner
                    val account = replayOwner
                    if (captured != null && (!canShow(captured) ||
                            (account != null && !canShowReplay(captured, account)))) close()
                }
        }
    }

    fun open() {
        close()
        val captured = currentOwner()
        if (captured == null || !canShow(captured)) {
            mutable.value = PersonalHistoryState(open = true, unavailable = true)
            return
        }
        owner = captured
        mutable.value = PersonalHistoryState(open = true, loading = true)
        job = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val generation = watched.captureGeneration(captured.id)
                    val items = watched.getAllItems(captured.id, generation)
                    check(canShow(captured))
                    val ratings = try {
                        scout.profileOf(captured.id).takeIf { it.profileId == captured.id }?.ratings?.values
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    check(canShow(captured))
                    historyPeriods(items, ratings, System.currentTimeMillis())
                }
                if (owner !== captured) return@launch
                if (!canShow(captured)) { close(); return@launch }
                mutable.value = PersonalHistoryState(open = true, periods = result, artworkOwner = captured)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (owner === captured) {
                    if (!canShow(captured)) { close(); return@launch }
                    mutable.value = PersonalHistoryState(open = true, unavailable = true)
                }
            }
        }
    }

    fun openReplays() {
        close()
        val captured = currentOwner()
        val account = captured?.let(::displayOwner)
        if (captured == null || account == null || !canShowReplay(captured, account)) {
            mutable.value = PersonalHistoryState(open = true, unavailable = true, replayMode = true)
            return
        }
        owner = captured
        replayOwner = account
        mutable.value = PersonalHistoryState(open = true, loading = true, replayMode = true)
        job = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    check(canShowReplay(captured, account))
                    val store = factory.get(captured.id, REPLAY_EVENT_STORE) as? ProfileStoreLifetime
                        ?: error("Replay storage unavailable")
                    val events = ReplayEventStore(store, account) { canShowReplay(captured, account) }.index()
                    val generation = watched.captureGeneration(captured.id)
                    val titles = ProfileHistoryIndex(watched.getAllItems(captured.id, generation))
                    check(canShowReplay(captured, account))
                    val ratings = try {
                        scout.profileOf(captured.id).takeIf { it.profileId == captured.id }?.ratings?.values?.toList()
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    check(canShowReplay(captured, account))
                    ReplayHistoryPresentation(events, titles, ratings)
                }
                if (owner !== captured || replayOwner != account) return@launch
                if (!canShowReplay(captured, account)) { close(); return@launch }
                replayIndex = result
                publish(0)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (owner === captured && replayOwner == account) {
                    if (!canShowReplay(captured, account)) { close(); return@launch }
                    replayIndex = null
                    mutable.value = PersonalHistoryState(open = true, unavailable = true, replayMode = true)
                }
            }
        }
    }

    private fun publish(offset: Int) {
        val captured = owner ?: return
        if (mutable.value.replayMode) {
            val account = replayOwner ?: return
            val snapshot = replayIndex ?: return
            if (!canShowReplay(captured, account)) { close(); return }
            mutable.value = PersonalHistoryState(open = true, replayMode = true,
                replays = snapshot.page(offset, HISTORY_PAGE_SIZE), offset = offset, total = snapshot.total,
                replaySummary = snapshot.summary, replayRatingsAvailable = snapshot.ratingsAvailable,
                recoveryMessage = mutable.value.recoveryMessage)
            return
        }
    }
    private fun recoveryVault(captured: ProfileHistoryOwner, account: ReplayHistoryOwner): ReplayLocalRecoveryVault {
        check(canShowReplay(captured, account))
        val events = factory.get(captured.id, REPLAY_EVENT_STORE) as? ProfileStoreLifetime
            ?: error("Replay storage unavailable")
        val vault = factory.get(captured.id, REPLAY_RECOVERY_STORE) as? ProfileStoreLifetime
            ?: error("Replay recovery unavailable")
        return ReplayLocalRecoveryVault(vault,
            ReplayEventStore(events, account) { canShowReplay(captured, account) }) { canShowReplay(captured, account) }
    }
    internal fun requestRecoverySave() {
        val captured = owner ?: return
        val account = replayOwner ?: return
        if (!mutable.value.replayMode || mutable.value.loading || !canShowReplay(captured, account)) return
        recoveryPreview = null
        mutable.value = mutable.value.copy(recoveryAction = ReplayRecoveryAction.SAVE,
            recoveryMessage = null, recoveryCount = 0)
    }
    internal fun requestRecoveryRestore() {
        val captured = owner ?: return
        val account = replayOwner ?: return
        if (!mutable.value.replayMode || mutable.value.loading || !canShowReplay(captured, account)) return
        recoveryPreview = null
        mutable.value = mutable.value.copy(loading = true, recoveryAction = null, recoveryMessage = null)
        job = viewModelScope.launch {
            try {
                val preview = withContext(Dispatchers.IO) { recoveryVault(captured, account).preview() }
                if (owner !== captured || replayOwner != account) return@launch
                if (!canShowReplay(captured, account)) { close(); return@launch }
                recoveryPreview = preview
                mutable.value = mutable.value.copy(loading = false,
                    recoveryAction = if (preview == null) null else ReplayRecoveryAction.RESTORE,
                    recoveryCount = preview?.count ?: 0,
                    recoveryMessage = if (preview == null) R.string.personal_recovery_missing else null)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (owner === captured && replayOwner == account)
                    mutable.value = mutable.value.copy(loading = false, recoveryMessage = R.string.personal_recovery_failed)
            }
        }
    }
    internal fun cancelRecovery() {
        recoveryPreview = null
        recoveryApproval?.set(false)
        mutable.value = mutable.value.copy(recoveryAction = null, recoveryCount = 0)
    }
    internal fun confirmRecovery() {
        val captured = owner ?: return
        val account = replayOwner ?: return
        val action = mutable.value.recoveryAction ?: return
        if (mutable.value.loading || !canShowReplay(captured, account)) return
        val preview = recoveryPreview
        if (action == ReplayRecoveryAction.RESTORE && preview == null) return
        recoveryPreview = null
        val approval = java.util.concurrent.atomic.AtomicBoolean(true)
        recoveryApproval = approval
        mutable.value = mutable.value.copy(loading = true, recoveryAction = null, recoveryMessage = null)
        job = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val vault = recoveryVault(captured, account)
                    val allowed = { approval.get() && canShowReplay(captured, account) }
                    when (action) {
                        ReplayRecoveryAction.SAVE -> vault.save(allowed)
                        ReplayRecoveryAction.RESTORE -> vault.restore(requireNotNull(preview), allowed)
                    }
                }
                if (owner !== captured || replayOwner != account) return@launch
                if (!canShowReplay(captured, account)) { close(); return@launch }
                approval.set(false)
                job = null
                openReplays()
                mutable.value = mutable.value.copy(recoveryMessage =
                    if (action == ReplayRecoveryAction.SAVE) R.string.personal_recovery_saved
                    else R.string.personal_recovery_restored)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (owner === captured && replayOwner == account)
                    mutable.value = mutable.value.copy(loading = false, recoveryMessage = R.string.personal_recovery_failed)
            } finally { approval.set(false) }
        }
    }

    fun previous() { publish((mutable.value.offset - HISTORY_PAGE_SIZE).coerceAtLeast(0)) }
    fun next() {
        val current = mutable.value
        if (current.total - current.offset > HISTORY_PAGE_SIZE) publish(current.offset + HISTORY_PAGE_SIZE)
    }
    fun close() {
        recoveryApproval?.set(false)
        recoveryApproval = null
        recoveryPreview = null
        owner = null
        job?.cancel()
        job = null
        replayIndex = null
        replayOwner = null
        mutable.value = PersonalHistoryState()
    }
}

@Composable
internal fun PersonalHistoryDialog(state: PersonalHistoryState, previous: () -> Unit, next: () -> Unit,
    close: () -> Unit, recoverySave: () -> Unit, recoveryRestore: () -> Unit,
    recoveryConfirm: () -> Unit, recoveryCancel: () -> Unit,
    openHistory: () -> Unit, openReplays: () -> Unit) {
    val first = remember { FocusRequester() }
    NuvioDialog(onDismiss = close, width = 900.dp, usePlatformDefaultWidth = false,
        solidWithoutBlur = true, contentSpacing = 8.dp,
        title = stringResource(R.string.personal_activity_title)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ScoutPageButton(stringResource(R.string.personal_history_title),
                { if (state.replayMode) openHistory() }, Modifier.focusRequester(first))
            ScoutPageButton(stringResource(R.string.personal_replay_title),
                { if (!state.replayMode) openReplays() })
            ScoutPageButton(stringResource(android.R.string.cancel), close)
        }
        when {
            state.loading -> Text(stringResource(R.string.personal_history_loading))
            state.unavailable -> Text(stringResource(R.string.personal_history_unavailable))
            state.replayMode -> {
                Text(stringResource(R.string.personal_replay_notice))
                state.recoveryMessage?.let { Text(stringResource(it)) }
                when (state.recoveryAction) {
                    ReplayRecoveryAction.SAVE -> {
                        Text(stringResource(R.string.personal_recovery_save_prompt))
                        SettingsActionRow(title = stringResource(R.string.personal_recovery_confirm), subtitle = null, onClick = recoveryConfirm)
                        SettingsActionRow(title = stringResource(android.R.string.cancel), subtitle = null, onClick = recoveryCancel)
                    }
                    ReplayRecoveryAction.RESTORE -> {
                        Text(stringResource(R.string.personal_recovery_restore_prompt,state.recoveryCount))
                        SettingsActionRow(title = stringResource(R.string.personal_recovery_confirm), subtitle = null, onClick = recoveryConfirm)
                        SettingsActionRow(title = stringResource(android.R.string.cancel), subtitle = null, onClick = recoveryCancel)
                    }
                    null -> {
                        SettingsActionRow(title = stringResource(R.string.personal_recovery_save), subtitle = null, onClick = recoverySave)
                        SettingsActionRow(title = stringResource(R.string.personal_recovery_restore), subtitle = null, onClick = recoveryRestore)
                    }
                }
                if (state.recoveryAction != null) return@NuvioDialog
                state.replaySummary?.let { stats ->
                    Text(stringResource(R.string.personal_replay_stats, stats.movieSessions, stats.episodeSessions, stats.repeatedSessions))
                }
                if (!state.replayRatingsAvailable) Text(stringResource(R.string.personal_replay_ratings_unavailable))
                if (state.total == 0) Text(stringResource(R.string.personal_replay_empty))
                else {
                    Text(stringResource(R.string.personal_replay_range, state.offset + 1,
                        state.offset + state.replays.size, state.total))
                    if (state.offset > 0) SettingsActionRow(title = stringResource(R.string.personal_history_previous),
                        subtitle = null, onClick = previous)
                    if (state.total - state.offset > state.replays.size) SettingsActionRow(
                        title = stringResource(R.string.personal_history_next), subtitle = null, onClick = next)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.replays.forEach { item ->
                            val date = remember(item.eventId, item.completedAtMs) {
                                java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                                    java.text.DateFormat.SHORT).format(java.util.Date(item.completedAtMs))
                            }
                            val name = item.name ?: stringResource(R.string.personal_replay_unknown_title)
                            val base = if (item.movie) "$name / $date" else "$name / " +
                                stringResource(R.string.personal_replay_episode, item.season ?: 0, item.episode ?: 0) + " / $date"
                            val count = stringResource(R.string.personal_replay_item_count, item.sessions)
                            val rating = when (item.rating) {
                                ScoutRating.LIKE -> stringResource(R.string.personal_replay_like)
                                ScoutRating.LOVE -> stringResource(R.string.personal_replay_love)
                                ScoutRating.NOT_FOR_ME -> stringResource(R.string.personal_replay_not_for_me)
                                null -> null
                            }
                            val origin = if (item.imported) stringResource(R.string.personal_replay_imported) else ""
                            val line = listOfNotNull(base, count, rating?.let { "$it$origin" }).joinToString(" / ")
                            var focused by remember(item.eventId) { mutableStateOf(false) }
                            FocusMarqueeText(text = line, focused = focused, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.onFocusChanged { focused = it.isFocused }.focusable(),
                                color = if (focused) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.TextSecondary)
                        }
                    }
                }
            }
            else -> VisualHistory(state.periods, artworkOwner = state.artworkOwner)
        }
    }
    LaunchedEffect(Unit) { first.requestFocusAfterFrames() }
}

@Composable
private fun VisualHistory(periods: List<HistoryPeriod>, sectionSummary: Boolean? = null,
    artworkOwner: ProfileHistoryOwner? = null) {
    val all = periods.firstOrNull() ?: return
    var localSummary by remember { mutableStateOf(false) }
    val summary = sectionSummary ?: localSummary
    var year by remember(periods) { mutableStateOf(0) }
    var kind by remember { mutableStateOf(0) }
    val period = periods[year]
    val date = remember { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (sectionSummary == null) {
            val latest = remember { FocusRequester() }
            ScoutPageButton(stringResource(R.string.dp401_latest), { localSummary = false }, Modifier.focusRequester(latest))
            LaunchedEffect(Unit) { latest.requestFocusAfterFrames() }
            ScoutPageButton(stringResource(R.string.dp401_summary), { localSummary = true })
        }
        if (summary) {
            val label = period.year?.toString() ?: stringResource(R.string.dp401_period)
            ScoutPageButton(label, { year = (year + 1) % periods.size })
        } else {
            val labels = listOf(R.string.library_type_all, R.string.danplus_search_movies, R.string.danplus_search_series)
            ScoutPageButton(stringResource(labels[kind]), { kind = (kind + 1) % labels.size })
        }
    }
    Text(stringResource(R.string.dp401_notice), style = MaterialTheme.typography.bodySmall)
    if (summary) {
        Text(stringResource(R.string.dp401_unique, period.titles.size),
            style = MaterialTheme.typography.headlineSmall, color = NuvioTheme.colors.TextPrimary)
        Text(stringResource(R.string.personal_history_summary, period.films.size, period.shows.size) +
            " · " + stringResource(R.string.dp401_records, period.episodes, period.ratings?.toString() ?: "—"))
        if (period.first != null && period.last != null) {
            Text(stringResource(R.string.dp401_range, date.format(java.util.Date(period.first)),
                date.format(java.util.Date(period.last))))
            Text(stringResource(R.string.dp401_months), style = MaterialTheme.typography.bodySmall)
            val max = period.months.maxOrNull()?.coerceAtLeast(1) ?: 1
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
                period.months.forEachIndexed { i, n ->
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                        Text(n.toString(), style = MaterialTheme.typography.bodySmall)
                        androidx.compose.foundation.layout.Box(Modifier.width(18.dp).height(((if (sectionSummary == null) 42f else 76f) * n / max).dp)
                            .background(androidx.compose.ui.graphics.Color(0xFF69B9FF)))
                        Text((i + 1).toString(), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (period.favorites.isNotEmpty()) Text(stringResource(R.string.dp401_favorites) + " · " +
            period.favorites.joinToString(" · "), maxLines = 2)
    } else {
        val rows = when (kind) { 1 -> all.films; 2 -> all.shows; else -> all.titles }
        Text(stringResource(R.string.dp401_unique, rows.size) + " · " +
            stringResource(R.string.personal_history_summary, all.films.size, all.shows.size))
        if (rows.isEmpty()) Text(stringResource(R.string.personal_history_empty))
        androidx.compose.runtime.key(kind) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(rows, key = { "${it.movie}|${it.id}" }) { title ->
                    var focused by remember { mutableStateOf(false) }
                    Column(Modifier.width(132.dp).onFocusChanged { focused = it.isFocused }
                        .background(if (focused) androidx.compose.ui.graphics.Color(0xFF175791)
                            else androidx.compose.ui.graphics.Color.Transparent).focusable()) {
                        HistoryArtwork(title, Modifier.size(132.dp, 198.dp), artworkOwner)
                        Text(title.name, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(if (title.movie) R.string.danplus_search_movies else R.string.danplus_search_series),
                            style = MaterialTheme.typography.bodySmall)
                        Text(if (title.lastWatched > 0L) date.format(java.util.Date(title.lastWatched)) else "Data desconhecida", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
internal fun TasteHistory(summary: Boolean, modifier: Modifier = Modifier, onOpenTitle: (String, String) -> Unit) {
    val history: PersonalHistoryViewModel = hiltViewModel()
    val state by history.state.collectAsStateWithLifecycle()
    androidx.compose.runtime.DisposableEffect(history) {
        history.open()
        onDispose { history.close() }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
            state.loading -> Text(stringResource(R.string.personal_history_loading))
            !state.open || state.unavailable || state.replayMode -> Text(stringResource(R.string.personal_history_unavailable))
            state.periods.isEmpty() -> Text(stringResource(R.string.personal_history_empty))
            else -> SignatureHistory(state.periods, artworkOwner = state.artworkOwner, onOpen = { title ->
                if (history.canOpenHistoryTitle(title)) onOpenTitle(title.id, if (title.movie) "movie" else "series")
            }, onRating = { vote ->
                if (history.canOpenHistoryRating(vote)) onOpenTitle(vote.title.id, vote.title.type)
            })
        }
    }
}

internal fun signatureCalendarCells(month: java.time.YearMonth): List<java.time.LocalDate?> {
    val leading = month.atDay(1).dayOfWeek.value % 7
    val cells = List<java.time.LocalDate?>(leading) { null } +
        (1..month.lengthOfMonth()).map(month::atDay)
    return cells + List<java.time.LocalDate?>((7 - cells.size % 7) % 7) { null }
}

private val HistoryGold = Color(0xFFF4C76C)
private val HistoryCyan = Color(0xFF54DDEB)
private val HistoryPurple = Color(0xFFC5A0FF)
private val HistoryGreen = Color(0xFF8EE5A4)
private val HistoryRose = Color(0xFFFF83AE)
private val HistorySurface = Color(0xFF101C2B)

private fun Modifier.historyPanel(accent: Color): Modifier {
    val shape = RoundedCornerShape(12.dp)
    return background(HistorySurface, shape)
        .background(Brush.horizontalGradient(listOf(accent.copy(alpha = .12f), Color.Transparent)), shape)
        .border(1.dp, accent.copy(alpha = .30f), shape)
}

@Composable
private fun HistoryStationaryRow(label: String, onClick: () -> Unit,
    modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val shape = RoundedCornerShape(10.dp)
    Card(onClick = onClick, modifier = modifier.fillMaxWidth(),
        shape = CardDefaults.shape(shape),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
        colors = CardDefaults.colors(containerColor = Color(0xFF172437), focusedContainerColor = Color(0xFF25364A)),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, HistoryGold), shape = shape))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = HistoryGold)
            Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                overflow = TextOverflow.Ellipsis, color = Color.White)
        }
    }
}

@Composable
private fun SignatureHistoryCard(label: String, value: String, modifier: Modifier,
    accent: Color, icon: ImageVector, action: (() -> Unit)?) {
    val shape = RoundedCornerShape(12.dp)
    val body: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, Modifier.size(24.dp), tint = accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(value, style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Bold)
                Text(label, style = MaterialTheme.typography.labelMedium, color = accent, maxLines = 2)
            }
        }
    }
    if (action == null) Box(modifier.historyPanel(accent)) { body() }
    else Card(onClick = action, modifier = modifier, shape = CardDefaults.shape(shape),
        colors = CardDefaults.colors(containerColor = HistorySurface, focusedContainerColor = Color(0xFF25364A)),
        border = CardDefaults.border(border = Border(BorderStroke(1.dp, accent.copy(alpha = .55f)), shape = shape),
            focusedBorder = Border(BorderStroke(2.dp, accent), shape = shape)),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)) {
        Box(Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(accent.copy(alpha = .20f), Color.Transparent)))) { body() }
    }
}

@Composable
private fun HistoryArtwork(title: ProfileHistoryIndex.Title, modifier: Modifier, artworkOwner: ProfileHistoryOwner?) {
    Box(modifier.clip(RoundedCornerShape(7.dp)).background(Color(0xFF263449)), contentAlignment = Alignment.Center) {
        Icon(if (title.movie) Icons.Default.Movie else Icons.Default.Tv, null, Modifier.size(26.dp), tint = HistoryCyan)
        if (artworkOwner != null) com.nuvio.tv.ui.screens.scout.ScoutVisiblePoster(
            title = com.nuvio.tv.ui.screens.scout.ScoutShapingTitle(title.id,
                if (title.movie) "movie" else "series", title.name, title.poster, null),
            expectedOwner = artworkOwner.id, expectedRevision = artworkOwner.revision,
            modifier = Modifier.fillMaxSize(), expectedHistoryOwner = artworkOwner)
    }
}

@Composable
private fun HistoryHeading(label: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.Movie, null, Modifier.size(22.dp), tint = HistoryGold)
        Text(label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = HistoryGold, maxLines = 1)
    }
}

@Composable
private fun SignatureHistory(periods: List<HistoryPeriod>, artworkOwner: ProfileHistoryOwner?, onOpen: (ProfileHistoryIndex.Title) -> Unit,
    onRating: (com.nuvio.tv.domain.model.ScoutRatingEntry) -> Unit) {
    var selectedYear by remember { mutableStateOf<Int?>(null) }
    val period = periods.firstOrNull { it.year == selectedYear } ?: periods.first()
    val days = remember(period) { period.days.keys.sorted() }
    var selectedDay by remember(period) { mutableStateOf(days.lastOrNull()) }
    var selectedStat by remember(period) { mutableStateOf<String?>(null) }
    var periodMenu by remember { mutableStateOf(false) }
    var restorePeriodFocus by remember { mutableStateOf(false) }
    val periodAnchor = remember { FocusRequester() }
    fun closePeriodMenu() { periodMenu = false; restorePeriodFocus = true }
    LaunchedEffect(periodMenu, restorePeriodFocus) {
        if (!periodMenu && restorePeriodFocus) {
            periodAnchor.requestFocusAfterFrames()
            restorePeriodFocus = false
        }
    }
    var month by remember(period) { mutableStateOf(days.lastOrNull()?.let(java.time.YearMonth::from)) }
    val firstMonth = days.firstOrNull()?.let(java.time.YearMonth::from)
    val lastMonth = days.lastOrNull()?.let(java.time.YearMonth::from)
    val visible = period.titles
    val date = remember { java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy", java.util.Locale.ROOT) }
    val monthFormat = remember { java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", java.util.Locale("pt", "BR")) }
    val summaryAction: (String) -> Unit = { key -> selectedStat = key }
    androidx.activity.compose.BackHandler(enabled = selectedStat != null && !periodMenu) { selectedStat = null }
    LazyColumn(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth().historyPanel(HistoryGold).padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.History, null, Modifier.size(32.dp), tint = HistoryGold)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stringResource(R.string.dp401_history), style = MaterialTheme.typography.headlineMedium,
                        color = Color.White, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.signature_history_motto), style = MaterialTheme.typography.bodyMedium,
                        color = HistoryGold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val shape = RoundedCornerShape(10.dp)
                Card(onClick = { periodMenu = true }, modifier = Modifier.focusRequester(periodAnchor).width(130.dp),
                    shape = CardDefaults.shape(shape), scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
                    colors = CardDefaults.colors(containerColor = HistorySurface, focusedContainerColor = Color(0xFF30291D)),
                    border = CardDefaults.border(border = Border(BorderStroke(1.dp, HistoryGold), shape = shape),
                        focusedBorder = Border(BorderStroke(2.dp, HistoryGold), shape = shape))) {
                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(period.year?.toString() ?: stringResource(R.string.dp401_period), Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium, color = HistoryGold)
                        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(20.dp), tint = HistoryGold)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SignatureHistoryCard(stringResource(R.string.signature_history_watched), period.titles.size.toString(), Modifier.weight(1f), HistoryCyan, Icons.Default.List) { summaryAction("all") }
                SignatureHistoryCard("Filmes", period.films.size.toString(), Modifier.weight(1f), HistoryGold, Icons.Default.Movie) { summaryAction("movies") }
                SignatureHistoryCard("Séries", period.shows.size.toString(), Modifier.weight(1f), HistoryPurple, Icons.Default.Tv) { summaryAction("shows") }
                SignatureHistoryCard(stringResource(R.string.signature_history_episodes), period.episodes.toString(), Modifier.weight(1f), HistoryGreen, Icons.Default.PlayArrow) { summaryAction("episodes") }
                SignatureHistoryCard("Avaliações locais", period.ratings?.toString() ?: "—", Modifier.weight(1f), HistoryRose, Icons.Default.Star,
                    if (period.ratings == null) null else ({ summaryAction("ratings") }))
            }
        }
        if (month != null) item {
            val currentMonth = checkNotNull(month)
            val cells = remember(currentMonth) { signatureCalendarCells(currentMonth) }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val calendar: @Composable (Modifier) -> Unit = { panel ->
            Column(panel.historyPanel(HistoryCyan).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (firstMonth != null && currentMonth > firstMonth)
                        ScoutPageButton("‹", { month = currentMonth.minusMonths(1); selectedDay = days.lastOrNull { java.time.YearMonth.from(it) == currentMonth.minusMonths(1) } })
                    Text(currentMonth.format(monthFormat), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = HistoryGold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (lastMonth != null && currentMonth < lastMonth)
                        ScoutPageButton("›", { month = currentMonth.plusMonths(1); selectedDay = days.lastOrNull { java.time.YearMonth.from(it) == currentMonth.plusMonths(1) } })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Dom", "Seg", "Ter", "Qua", "Qui", "Sex", "Sáb").forEach { label ->
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                    }
                }
                cells.chunked(7).forEach { week ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        week.forEach { day ->
                            val count = day?.let { period.days[it]?.size } ?: 0
                            val cell = Modifier.weight(1f).height(32.dp)
                            if (day == null) Spacer(cell)
                            else if (count == 0) Box(cell, contentAlignment = Alignment.Center) {
                                Text(day.dayOfMonth.toString(), color = NuvioTheme.colors.TextSecondary)
                            } else {
                                val shape = RoundedCornerShape(8.dp)
                                Card(onClick = { selectedStat = null; selectedDay = day },
                                    modifier = cell, shape = CardDefaults.shape(shape),
                                    colors = CardDefaults.colors(containerColor = if (selectedDay == day) Color(0xFF665323) else Color(0xFF121B33),
                                        focusedContainerColor = Color(0xFF665323)),
                                    border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, Color(0xFFD4AF37)), shape = shape)),
                                    scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)) {
                                    Box(Modifier.fillMaxWidth().fillMaxHeight(), contentAlignment = Alignment.Center) {
                                        Text("${day.dayOfMonth} · $count", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
                    }
                }
                val records: @Composable (Modifier) -> Unit = { panel ->
                    Column(panel.historyPanel(HistoryGold).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HistoryHeading(stringResource(R.string.signature_history_day))
                        val day = selectedDay
                        if (day != null) Text(day.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")),
                            style = MaterialTheme.typography.labelMedium, color = NuvioTheme.colors.TextSecondary)
                        val rows = day?.let { period.days[it] }.orEmpty()
                        if (rows.isEmpty()) Box(Modifier.fillMaxWidth().height(172.dp), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.signature_history_choose_day), color = NuvioTheme.colors.TextSecondary)
                        } else LazyColumn(Modifier.fillMaxWidth().height(172.dp), contentPadding = PaddingValues(3.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            items(rows, key = { it.movie.toString() + "|" + it.id }) { title ->
                                val shape = RoundedCornerShape(8.dp)
                                Card(onClick = { onOpen(title) }, modifier = Modifier.fillMaxWidth(),
                                    shape = CardDefaults.shape(shape), scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
                                    colors = CardDefaults.colors(containerColor = Color(0xFF172437), focusedContainerColor = Color(0xFF25364A)),
                                    border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, HistoryGold), shape = shape))) {
                                    Row(Modifier.fillMaxWidth().padding(5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        HistoryArtwork(title, Modifier.size(32.dp, 48.dp), artworkOwner)
                                        Text(title.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = HistoryGreen)
                                    }
                                }
                            }
                        }
                    }
                }
                if (maxWidth >= 700.dp) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    calendar(Modifier.weight(1.1f)); records(Modifier.weight(1f))
                } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    calendar(Modifier.fillMaxWidth()); records(Modifier.fillMaxWidth())
                }
            }
        }
        val sections = listOf("Histórico completo" to visible, "Séries" to visible.filterNot { it.movie },
            "Filmes" to visible.filter { it.movie }, "Data desconhecida" to
                if (period.year == null) period.undatedTitles else emptyList())
        sections.filterNot { (heading, rows) -> heading == "Data desconhecida" && rows.isEmpty() }
            .forEach { (heading, rows) ->
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        HistoryHeading(if (heading == "Histórico completo") stringResource(R.string.signature_history_films_series) else heading,
                            Modifier.weight(1f))
                        if (heading == "Histórico completo") ScoutPageButton(stringResource(R.string.signature_history_all), { summaryAction("all") })
                    }
                    if (rows.isEmpty()) Text(stringResource(R.string.personal_history_empty))
                    else LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(rows, key = { it.movie.toString() + "|" + it.id }) { title ->
                            val shape = RoundedCornerShape(10.dp)
                            Card(onClick = { onOpen(title) }, modifier = Modifier.width(104.dp).semantics { contentDescription = title.name },
                                shape = CardDefaults.shape(shape), scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
                                colors = CardDefaults.colors(containerColor = HistorySurface, focusedContainerColor = Color(0xFF25364A)),
                                border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, HistoryGold), shape = shape))) {
                                Column(Modifier.padding(3.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    HistoryArtwork(title, Modifier.fillMaxWidth().height(147.dp), artworkOwner)
                                    Text(
                                        if (title.lastWatched > 0L) date.format(java.time.Instant.ofEpochMilli(title.lastWatched)
                                            .atZone(java.time.ZoneId.systemDefault()).toLocalDate())
                                        else stringResource(R.string.signature_history_undated_short),
                                        modifier = Modifier.fillMaxWidth().height(22.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
    }
    if (periodMenu) {
        val choices = remember(periods) { periods.map { it.year }.distinct().sortedWith(compareByDescending<Int?> { it == null }.thenByDescending { it }) }
        val selected = choices.indexOf(period.year).coerceAtLeast(0)
        val first = remember { FocusRequester() }
        NuvioDialog(onDismiss = ::closePeriodMenu, title = stringResource(R.string.signature_history_period), width = 320.dp,
            containerBorderColor = HistoryGold, solidWithoutBlur = true, cinematicPageSurface = true) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 250.dp),
                state = rememberLazyListState(initialFirstVisibleItemIndex = selected),
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                items(choices.size) { index ->
                    val option = choices[index]
                    HistoryStationaryRow(
                        option?.toString() ?: stringResource(R.string.dp401_period),
                        onClick = { selectedYear = option; selectedStat = null; closePeriodMenu() },
                        modifier = if (index == selected) Modifier.focusRequester(first) else Modifier,
                        icon = if (index == selected) Icons.Default.Check else null)
                }
            }
            HistoryStationaryRow(stringResource(R.string.action_close), ::closePeriodMenu)
            LaunchedEffect(Unit) { first.requestFocusAfterFrames() }
        }
    }
    if (selectedStat != null) {
        val day: java.time.LocalDate? = null
        val stat = selectedStat
        val heading = if (day != null) "Registros de " + day.toString() else when (stat) {
            "movies" -> "Filmes"
            "shows" -> "Séries"
            "episodes" -> stringResource(R.string.signature_history_episodes)
            "ratings" -> "Avaliações locais"
            else -> stringResource(R.string.signature_history_full_title)
        }
        fun close() { selectedStat = null }
        NuvioDialog(onDismiss = ::close, title = "", width = 660.dp,
            containerBorderColor = HistoryGold, solidWithoutBlur = true, cinematicPageSurface = true,
            contentSpacing = 10.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Icon(Icons.Default.History, null, Modifier.size(24.dp), tint = HistoryGold)
                    Text(heading, style = MaterialTheme.typography.headlineSmall,
                        color = HistoryGold, fontWeight = FontWeight.SemiBold)
                }
                if (stat == "all" || stat == "movies" || stat == "shows") {
                    Text(stringResource(R.string.signature_history_order_subtitle),
                        style = MaterialTheme.typography.bodyMedium, color = NuvioTheme.colors.TextSecondary)
                }
                Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(1.dp)
                    .background(HistoryGold.copy(alpha = .30f)))
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp), contentPadding = PaddingValues(2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (stat) {
                    "episodes" -> {
                        if (period.episodeRows.isEmpty()) item { Text(stringResource(R.string.personal_history_empty)) }
                        items(period.episodeRows, key = { "episode|" + it.series.id + "|" + it.season + "|" + it.episode }) { row ->
                            HistoryStationaryRow(
                                row.series.name + " · T" + row.season + " E" + row.episode,
                                { close(); onOpen(row.series) })
                        }
                    }
                    "ratings" -> {
                        if (period.ratingRows.isEmpty()) item { Text(stringResource(R.string.personal_history_empty)) }
                        items(period.ratingRows, key = { "rating|" + it.title.type + "|" + it.title.id + "|" + it.ratedAt }) { vote ->
                            HistoryStationaryRow(vote.title.name, { close(); onRating(vote) })
                        }
                    }
                    else -> {
                        val rows = if (day != null) period.days[day].orEmpty() else when (stat) {
                            "movies" -> period.films
                            "shows" -> period.shows
                            else -> period.titles
                        }
                        if (rows.isEmpty()) item { Text(stringResource(R.string.personal_history_empty)) }
                        items(rows, key = { it.movie.toString() + "|" + it.id }) { title ->
                            val shape = RoundedCornerShape(10.dp)
                            Card(onClick = { close(); onOpen(title) }, modifier = Modifier.fillMaxWidth(),
                                shape = CardDefaults.shape(shape),
                                scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f),
                                colors = CardDefaults.colors(containerColor = Color(0xFF172437), focusedContainerColor = Color(0xFF25364A)),
                                border = CardDefaults.border(focusedBorder = Border(BorderStroke(2.dp, HistoryGold), shape = shape))) {
                                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    HistoryArtwork(title, Modifier.size(44.dp, 66.dp), artworkOwner)
                                    Text(title.name, maxLines = 2)
                                }
                            }
                        }
                    }
                }
            }
            HistoryStationaryRow(stringResource(R.string.action_close), ::close)
        }
    }
}

internal val LocalAvatarHistory = androidx.compose.runtime.staticCompositionLocalOf<() -> Unit> { {} }

internal val LocalAvatarExit = androidx.compose.runtime.staticCompositionLocalOf<() -> Unit> { {} }

internal enum class AvatarMenuReleaseAction { NONE, OPEN_MENU, SWITCH_PROFILE }

// A release belongs to this avatar only if its initial press was received here.
internal class AvatarMenuKeySequence {
    private var pressedKeyCode: Int? = null

    fun onDown(keyCode: Int, repeatCount: Int): Boolean {
        if (repeatCount == 0) pressedKeyCode = keyCode
        return pressedKeyCode == keyCode
    }

    fun onUp(keyCode: Int): Boolean {
        val matched = pressedKeyCode == keyCode
        reset()
        return matched
    }

    fun reset() { pressedKeyCode = null }
}

// Never transfer focus to a popup while the physical opening key is still held.
internal fun avatarMenuReleaseAction(released: Boolean, canceled: Boolean, held: Boolean): AvatarMenuReleaseAction =
    when {
        !released || canceled -> AvatarMenuReleaseAction.NONE
        held -> AvatarMenuReleaseAction.OPEN_MENU
        else -> AvatarMenuReleaseAction.SWITCH_PROFILE
    }

@Composable
private fun AvatarMenuCompactRow(title: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(7.dp)
    Card(onClick = onClick, modifier = modifier.fillMaxWidth(),
        shape = CardDefaults.shape(shape),
        colors = CardDefaults.colors(containerColor = Color(0xFF111827),
            focusedContainerColor = Color(0xFF26334B)),
        border = CardDefaults.border(focusedBorder = Border(BorderStroke(1.dp, Color(0xFFD4AF37)), shape = shape)),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color(0xFFF3E5AB))
            Text(title, style = MaterialTheme.typography.bodyMedium, fontSize = 14.sp,
                color = Color(0xFFF1F5F9), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AvatarMenuDivider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 9.dp).height(1.dp)
        .background(Color(0xFF455164).copy(alpha = .55f)))
}

@Composable
internal fun avatarMenu(switch: () -> Unit): Modifier {
    val exit = LocalAvatarExit.current
    val openHistory = LocalAvatarHistory.current
    val tracker = com.nuvio.tv.ui.util.rememberLongPressKeyTracker()
    val keySequence = remember { AvatarMenuKeySequence() }
    val anchor = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    val second = remember { FocusRequester() }
    val third = remember { FocusRequester() }
    var avatarBounds by remember { mutableStateOf<IntRect?>(null) }
    var menu by remember { mutableStateOf(false) }
    var restore by remember { mutableStateOf(false) }
    LaunchedEffect(menu, restore) {
        if (!menu && restore) {
            anchor.requestFocusAfterFrames()
            restore = false
        }
    }
    var viewing by remember { mutableStateOf(false) }
    if (viewing) {
        val history: PersonalHistoryViewModel = hiltViewModel()
        val state by history.state.collectAsStateWithLifecycle()
        var opened by remember { mutableStateOf(false) }
        androidx.compose.runtime.DisposableEffect(history) {
            history.open()
            onDispose { history.close() }
        }
        LaunchedEffect(state.open) {
            if (state.open) opened = true else if (opened) {
                viewing = false
                restore = true
            }
        }
        if (state.open && !state.replayMode) PersonalHistoryDialog(state, history::previous, history::next, history::close,
            history::requestRecoverySave, history::requestRecoveryRestore, history::confirmRecovery, history::cancelRecovery, history::open, history::openReplays)
    }
    if (menu) {
        val density = LocalDensity.current
        val gap = with(density) { 6.dp.roundToPx() }
        val position = remember(avatarBounds, gap) {
            object : PopupPositionProvider {
                override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                    layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                    val bounds = avatarBounds ?: anchorBounds
                    val x = (bounds.right - popupContentSize.width).coerceIn(0,
                        (windowSize.width - popupContentSize.width).coerceAtLeast(0))
                    val below = bounds.bottom + gap
                    val y = if (below + popupContentSize.height <= windowSize.height) below
                        else bounds.top - gap - popupContentSize.height
                    return IntOffset(x, y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)))
                }
            }
        }
        Popup(popupPositionProvider = position, onDismissRequest = { menu = false; restore = true },
            properties = PopupProperties(focusable = true, dismissOnBackPress = true, dismissOnClickOutside = true)) {
            val shape = RoundedCornerShape(12.dp)
            Column(Modifier.width(196.dp).background(Color(0xFF111827), shape)
                .border(1.dp, Color(0xFF455164), shape).padding(5.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AvatarMenuCompactRow(stringResource(R.string.signature_avatar_history_menu), icon = Icons.Default.History,
                    modifier = Modifier.focusRequester(first).focusProperties {
                        up = FocusRequester.Cancel; down = second; left = FocusRequester.Cancel; right = FocusRequester.Cancel
                    }, onClick = {
                        menu = false
                        if (com.nuvio.tv.domain.model.ScoutFeature.available) openHistory() else viewing = true
                    })
                AvatarMenuDivider()
                AvatarMenuCompactRow(stringResource(R.string.signature_avatar_switch_menu), icon = Icons.Default.SwapHoriz,
                    modifier = Modifier.focusRequester(second).focusProperties {
                        up = first; down = third; left = FocusRequester.Cancel; right = FocusRequester.Cancel
                    }, onClick = { menu = false; switch() })
                AvatarMenuDivider()
                AvatarMenuCompactRow(stringResource(R.string.still_watching_exit), icon = Icons.Default.ExitToApp,
                    modifier = Modifier.focusRequester(third).focusProperties {
                        up = second; down = FocusRequester.Cancel; left = FocusRequester.Cancel; right = FocusRequester.Cancel
                    }, onClick = { menu = false; restore = true; exit() })
                LaunchedEffect(Unit) { first.requestFocusAfterFrames() }
            }
        }
    }
    return Modifier.onGloballyPositioned {
        val bounds = it.boundsInWindow()
        avatarBounds = IntRect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
    }.focusRequester(anchor).onFocusChanged { if (!it.hasFocus) keySequence.reset() }.onPreviewKeyEvent {
        val event = it.nativeKeyEvent
        val select = event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
            event.keyCode == android.view.KeyEvent.KEYCODE_ENTER || event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
        if (!select) false else {
            val accepted = when (event.action) {
                android.view.KeyEvent.ACTION_DOWN -> keySequence.onDown(event.keyCode, event.repeatCount)
                android.view.KeyEvent.ACTION_UP -> keySequence.onUp(event.keyCode)
                else -> false
            }
            if (accepted) {
                val held = tracker.handle(event, { true }) { /* Open only after ACTION_UP below. */ }
                when (avatarMenuReleaseAction(event.action == android.view.KeyEvent.ACTION_UP, event.isCanceled, held)) {
                    AvatarMenuReleaseAction.OPEN_MENU -> menu = true
                    AvatarMenuReleaseAction.SWITCH_PROFILE -> switch()
                    AvatarMenuReleaseAction.NONE -> Unit
                }
            }
            true
        }
    }
}
