package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.SearchHistoryDataStore
import com.nuvio.tv.ui.screens.search.SearchSourceAvailability
import com.nuvio.tv.ui.screens.search.UNIVERSAL_SEARCH_HOMOLOGATED
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface SearchSourceSettingsEntryPoint {
    fun profileManager(): ProfileManager
    fun searchHistory(): SearchHistoryDataStore
}

@Composable
internal fun SearchSourceSettingsContent() {
    if (!UNIVERSAL_SEARCH_HOMOLOGATED) return
    val context = LocalContext.current.applicationContext
    val entry = remember(context) { EntryPointAccessors.fromApplication(context, SearchSourceSettingsEntryPoint::class.java) }
    val manager = remember(entry) { entry.profileManager() }
    val store = remember(entry) { entry.searchHistory() }
    val id by manager.activeProfileId.collectAsStateWithLifecycle()
    val revision by manager.profileSelectionRevision.collectAsStateWithLifecycle()
    val ready by manager.activeProfileReady.collectAsStateWithLifecycle()
    var value by remember(id, revision, ready) { mutableStateOf<SearchSourceAvailability?>(null) }
    var busy by remember(id, revision) { mutableStateOf(false) }
    var failed by remember(id, revision) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(id, revision, ready) {
        if (ready) try { value = store.sourceAvailability(id) }
        catch (c: CancellationException) { throw c }
        catch (_: Exception) { failed = true }
    }
    fun save(next: SearchSourceAvailability) {
        if (!ready || busy || value == null) return
        busy = true
        scope.launch {
            try {
                if (store.saveSourceAvailability(id, revision, next) && manager.activeProfileId.value == id &&
                    manager.profileSelectionRevision.value == revision) { value = next; failed = false }
                else failed = true
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    val prefs = value ?: SearchSourceAvailability()
    val editable = ready && value != null && !busy
    SettingsGroupCard(title = stringResource(R.string.signature_search_sources),
        subtitle = stringResource(R.string.signature_search_sources_help)) {
        SettingsToggleRow(stringResource(R.string.signature_search_addons), null, prefs.addons,
            enabled = editable && (!prefs.addons || prefs.tmdb),
            onToggle = { save(prefs.copy(addons = !prefs.addons)) })
        SettingsToggleRow("TMDB", null, prefs.tmdb, enabled = editable && (!prefs.tmdb || prefs.addons),
            onToggle = { save(prefs.copy(tmdb = !prefs.tmdb)) })
        if (failed) androidx.tv.material3.Text(stringResource(R.string.signature_search_source_error))
    }
}
