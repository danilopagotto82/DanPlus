@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.scout.ProfileHistoryIndex
import com.nuvio.tv.core.scout.ProfileHistoryOwner
import com.nuvio.tv.ui.scout.ScoutPageButton
import com.nuvio.tv.ui.screens.scout.ScoutShapingTitle
import com.nuvio.tv.ui.screens.scout.ScoutVisiblePoster
import com.nuvio.tv.ui.theme.NuvioTheme

@Composable
internal fun ProfileSettingsContent(
    onManageProfiles: () -> Unit,
    initialFocusRequester: FocusRequester? = null,
    // Separate lifecycle and selection from the avatar's approved history.
    history: PersonalHistoryViewModel = hiltViewModel(key = "settings-personal-activity")
) {
    val state by history.state.collectAsStateWithLifecycle()
    val family: FamilyMatchViewModel? = if (com.nuvio.tv.core.scout.FAMILY_MATCH_HOMOLOGATED) hiltViewModel() else null
    family?.let { vm ->
        val familyState by vm.state.collectAsStateWithLifecycle()
        DisposableEffect(vm) { onDispose { vm.close() } }
        if (familyState.open) FamilyMatchDialog(familyState, vm)
    }
    DisposableEffect(history) { onDispose { history.close() } }
    LaunchedEffect(history, state.open) {
        if (!state.open) history.open()
    }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.profile_title),
            subtitle = stringResource(R.string.profile_subtitle)
        )
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionRow(
                title = stringResource(R.string.profile_manage_button),
                subtitle = null,
                onClick = onManageProfiles,
                modifier = if (initialFocusRequester != null) {
                    Modifier.focusRequester(initialFocusRequester)
                } else {
                    Modifier
                }
            )
            family?.let { vm -> SettingsActionRow(title = stringResource(R.string.family_match_title),
                subtitle = stringResource(R.string.family_match_sub), onClick = vm::open) }
        }
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionRow(title = stringResource(R.string.personal_activity_title),
                subtitle = stringResource(R.string.fb08_refresh), onClick = history::open)
            if (state.recoveryAction == null) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ScoutPageButton(stringResource(R.string.fb08_watched), {
                        if (state.replayMode || state.unavailable) history.open()
                    })
                    ScoutPageButton(stringResource(R.string.fb08_replays), {
                        if (!state.replayMode || state.unavailable) history.openReplays()
                    })
                }
            }
            when {
                !state.open || state.loading -> Text(stringResource(R.string.personal_history_loading))
                state.unavailable -> Text(stringResource(R.string.personal_history_unavailable))
                state.replayMode -> ActivityReplaySummary(state, history)
                state.artworkOwner != null -> key(state.artworkOwner) {
                    state.artworkOwner?.let { ActivityWatchedSummary(state, it) }
                }
                else -> Text(stringResource(R.string.personal_history_unavailable))
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

private val ActivityBlue = Color(0xFF77B9FF)
private val ActivityGreen = Color(0xFF72DCC0)
private val ActivityGold = Color(0xFFF3D28B)

@Composable
private fun ActivityMetric(value: Int, label: String, color: Color, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Column(modifier.clip(shape).background(color.copy(alpha = 0.12f))
        .border(1.dp, color.copy(alpha = 0.34f), shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(value.toString(), style = MaterialTheme.typography.headlineMedium,
            color = color, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(label, style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextPrimary,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ActivityWatchedSummary(state: PersonalHistoryState, owner: ProfileHistoryOwner) {
    val all = state.periods.firstOrNull { it.year == null }
    if (all == null) {
        Text(stringResource(R.string.personal_history_empty))
        return
    }
    Text(stringResource(R.string.fb08_profile_records), style = MaterialTheme.typography.bodySmall,
        color = NuvioTheme.colors.TextSecondary)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ActivityMetric(all.films.size, stringResource(R.string.danplus_search_movies), ActivityBlue, Modifier.weight(1f))
        ActivityMetric(all.shows.size, stringResource(R.string.danplus_search_series), ActivityGreen, Modifier.weight(1f))
        ActivityMetric(all.episodes, stringResource(R.string.fb08_episodes), ActivityGold, Modifier.weight(1f))
    }
    Text(stringResource(R.string.dp401_latest), style = MaterialTheme.typography.titleMedium,
        color = NuvioTheme.colors.TextPrimary, modifier = Modifier.padding(top = 10.dp))
    if (all.titles.isEmpty()) {
        Text(stringResource(R.string.personal_history_empty))
    } else {
        val recent = remember(all) { all.titles.sortedByDescending { it.lastWatched }.take(12) }
        LazyRow(contentPadding = PaddingValues(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(recent, key = { "${it.movie}|${it.id}" }) { title ->
                ActivityRecentPoster(title, owner)
            }
        }
    }
}

@Composable
private fun ActivityRecentPoster(title: ProfileHistoryIndex.Title, owner: ProfileHistoryOwner) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    Column(Modifier.width(100.dp).onFocusChanged { focused = it.isFocused }.focusable()
        .clip(shape).background(if (focused) ActivityBlue.copy(alpha = 0.19f) else Color.Transparent)
        .border(1.dp, if (focused) ActivityBlue else Color.Transparent, shape).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(shape).background(Color(0xFF263449)),
            contentAlignment = Alignment.Center) {
            Icon(if (title.movie) Icons.Default.Movie else Icons.Default.Tv, null, Modifier.size(25.dp), tint = ActivityBlue)
            ScoutVisiblePoster(
                title = ScoutShapingTitle(title.id, if (title.movie) "movie" else "series", title.name, title.poster, null),
                expectedOwner = owner.id, expectedRevision = owner.revision,
                modifier = Modifier.fillMaxSize(), expectedHistoryOwner = owner)
        }
        Text(title.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(remember(title.lastWatched) {
            java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(java.util.Date(title.lastWatched))
        }, style = MaterialTheme.typography.labelSmall, color = NuvioTheme.colors.TextSecondary)
    }
}

@Composable
private fun ActivityReplaySummary(state: PersonalHistoryState, history: PersonalHistoryViewModel) {
    state.recoveryMessage?.let { Text(stringResource(it), color = ActivityGold) }
    when (state.recoveryAction) {
        ReplayRecoveryAction.SAVE, ReplayRecoveryAction.RESTORE -> {
            Text(if (state.recoveryAction == ReplayRecoveryAction.SAVE)
                stringResource(R.string.personal_recovery_save_prompt)
            else stringResource(R.string.personal_recovery_restore_prompt, state.recoveryCount))
            SettingsActionRow(title = stringResource(R.string.personal_recovery_confirm), subtitle = null, onClick = history::confirmRecovery)
            SettingsActionRow(title = stringResource(android.R.string.cancel), subtitle = null, onClick = history::cancelRecovery)
            return
        }
        null -> Unit
    }
    Text(stringResource(R.string.fb08_replays_note), color = NuvioTheme.colors.TextSecondary,
        style = MaterialTheme.typography.bodySmall)
    state.replaySummary?.let { stats ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ActivityMetric(stats.movieSessions, stringResource(R.string.fb08_movies_finished), ActivityBlue, Modifier.weight(1f))
            ActivityMetric(stats.episodeSessions, stringResource(R.string.fb08_episodes_finished), ActivityGreen, Modifier.weight(1f))
            ActivityMetric(stats.repeatedSessions, stringResource(R.string.fb08_repeats), ActivityGold, Modifier.weight(1f))
        }
    }
    if (state.total == 0) Text(stringResource(R.string.fb08_empty_replays))
    else {
        Text(stringResource(R.string.dp401_latest), style = MaterialTheme.typography.titleMedium)
        state.replays.forEach { item ->
            val date = remember(item.eventId, item.completedAtMs) {
                java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                    java.text.DateFormat.SHORT).format(java.util.Date(item.completedAtMs))
            }
            val name = item.name ?: stringResource(R.string.personal_replay_unknown_title)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .background(ActivityBlue.copy(alpha = 0.07f)).padding(10.dp)) {
                Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                val details = if (item.movie) date else
                    stringResource(R.string.personal_replay_episode, item.season ?: 0, item.episode ?: 0) + " · " + date
                Text(details, style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary)
                Text(stringResource(R.string.fb08_times, item.sessions) +
                    if (item.imported) stringResource(R.string.personal_replay_imported) else "",
                    style = MaterialTheme.typography.bodySmall, color = ActivityGreen)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.offset > 0) ScoutPageButton(stringResource(R.string.personal_history_previous), history::previous)
            if (state.total - state.offset > state.replays.size)
                ScoutPageButton(stringResource(R.string.personal_history_next), history::next)
        }
    }
    Text(stringResource(R.string.fb08_backup), style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 10.dp))
    SettingsActionRow(title = stringResource(R.string.personal_recovery_save), subtitle = null, onClick = history::requestRecoverySave)
    SettingsActionRow(title = stringResource(R.string.personal_recovery_restore), subtitle = null, onClick = history::requestRecoveryRestore)
}
