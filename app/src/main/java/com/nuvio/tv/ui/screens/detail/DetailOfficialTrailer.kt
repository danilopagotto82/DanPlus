package com.nuvio.tv.ui.screens.detail

import android.os.SystemClock
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.player.LocalTrailerPlayerPool
import com.nuvio.tv.data.trailer.OFFICIAL_TRAILER_DETAILS_ENABLED
import com.nuvio.tv.data.trailer.OfficialTrailerAccess
import com.nuvio.tv.data.trailer.OfficialTrailerDiscovery
import com.nuvio.tv.data.trailer.OfficialTrailerPresentationGate
import com.nuvio.tv.data.trailer.OfficialTrailerQuota
import com.nuvio.tv.data.trailer.OfficialTrailerUiOwner
import com.nuvio.tv.data.trailer.OfficialTrailerUiSelection
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaTrailer
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.components.OfficialTrailerDetailDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

internal val LocalOfficialTrailerAccess = compositionLocalOf<StateFlow<OfficialTrailerAccess?>?> { null }

private class DetailTrailerRequest(
    val owner: OfficialTrailerUiOwner,
    val access: OfficialTrailerAccess,
    val selected: MetaTrailer?,
    val extra: OfficialTrailerDiscovery.Query?,
    val catalogCandidate: OfficialTrailerDiscovery.Candidate? = null
)

internal class DetailOfficialTrailerActions(
    val play: (MetaTrailer?) -> Unit,
    val extras: (OfficialTrailerDiscovery.Query) -> Unit,
    val catalogKey: Any?,
    val loadCatalog: (suspend (OfficialTrailerDiscovery.Query) -> List<MetaTrailer>?)?,
    val playCatalog: (MetaTrailer) -> Boolean
)

@Composable
internal fun detailOfficialTrailerLauncher(
    viewModel: MetaDetailsViewModel,
    meta: Meta?,
    blockedByDetailOverlay: Boolean,
    restoreFocus: (MetaTrailer?, OfficialTrailerDiscovery.Query?) -> Unit
): DetailOfficialTrailerActions? {
    if (!OFFICIAL_TRAILER_DETAILS_ENABLED) return null
    val pool = LocalTrailerPlayerPool.current ?: return null
    val accessSource = LocalOfficialTrailerAccess.current
    val access = accessSource?.collectAsStateWithLifecycle()?.value
    val profile by viewModel.officialTrailerAdmissionChanges.collectAsStateWithLifecycle(
        initialValue = viewModel.officialTrailerScope()
    )
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val resumed by lifecycle.currentStateAsState()
    val context = LocalContext.current.applicationContext
    val covered by rememberUpdatedState(blockedByDetailOverlay)
    val restore by rememberUpdatedState(restoreFocus)
    var revision by remember(viewModel) { mutableLongStateOf(0) }
    var request by remember(viewModel, pool) { mutableStateOf<DetailTrailerRequest?>(null) }
    // No cache survives a credential lease, profile or work change.
    val catalogKey = remember(viewModel, access, profile, meta?.id, meta?.apiType, meta?.name, meta?.releaseInfo) { Any() }
    val catalogCandidates = remember(catalogKey) {
        mutableMapOf<MetaTrailer, Pair<OfficialTrailerDiscovery.Query, OfficialTrailerDiscovery.Candidate>>()
    }
    // Selecting a clearly labeled YouTube extras category authorizes just that search.
    var consent by remember(request) { mutableStateOf<Boolean?>(when {
        request?.catalogCandidate != null -> true
        request?.extra != null -> true
        request?.access?.generalConsent == true -> request?.selected == null
        else -> null
    }) }
    var selection by remember(request) { mutableStateOf<OfficialTrailerUiSelection?>(null) }
    var results by remember(request) { mutableStateOf<List<OfficialTrailerDiscovery.Candidate>>(emptyList()) }
    var resolved by remember(request) { mutableStateOf(false) }
    var failedSearch by remember(request) { mutableStateOf(false) }

    fun current(operation: DetailTrailerRequest): Boolean =
        request === operation && accessSource?.value === operation.access &&
            operation.access.admits(operation.owner, SystemClock.elapsedRealtime()) &&
            viewModel.ownsOfficialTrailer(operation.owner) &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !covered &&
            pool.ownsOfficialSurface(operation, operation.owner.profileRevision)

    fun close(operation: DetailTrailerRequest, failed: Boolean) {
        if (request !== operation) return
        request = null
        viewModel.endOfficialTrailer(operation.owner)
        if (profile == (operation.owner.profileId to operation.owner.profileRevision)) restore(operation.selected, operation.extra)
        if (failed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            if (operation.extra == null && operation.selected == null && !covered &&
                profile == (operation.owner.profileId to operation.owner.profileRevision) &&
                viewModel.currentLegacyTrailerAvailable()) {
                pool.releaseOfficialSurface(operation)
                viewModel.onEvent(MetaDetailsEvent.OnTrailerButtonClick)
            } else viewModel.showOfficialTrailerUnavailable()
        }
    }

    request?.let { operation ->
        DisposableEffect(operation) {
            onDispose {
                pool.releaseOfficialSurface(operation)
                viewModel.endOfficialTrailer(operation.owner)
            }
        }
        val admitted = access === operation.access && profile == (operation.owner.profileId to operation.owner.profileRevision) &&
            meta?.id == operation.owner.itemId && meta?.apiType == operation.owner.itemType &&
            resumed.isAtLeast(Lifecycle.State.RESUMED) && !blockedByDetailOverlay && current(operation)
        if (!admitted) {
            LaunchedEffect(operation) {
                val sameWork = profile == (operation.owner.profileId to operation.owner.profileRevision) &&
                    meta?.id == operation.owner.itemId && meta?.apiType == operation.owner.itemType &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !covered
                val unavailable = sameWork && consent != null && access == null
                close(operation, false)
                if (unavailable) viewModel.showOfficialTrailerUnavailable()
            }
        } else {
            LaunchedEffect(operation) {
                delay((operation.access.expiresAtElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                close(operation, false)
            }
            val decision = consent
            if (decision != null) {
                LaunchedEffect(operation, decision) {
                    val general = decision && operation.selected == null
                    val candidates = withTimeoutOrNull(40_000L) {
                        if (operation.catalogCandidate != null) {
                            listOf(operation.catalogCandidate)
                        } else if (general) {
                            val work = viewModel.officialTrailerWork(operation.owner) ?: return@withTimeoutOrNull null
                            val query = operation.extra ?: OfficialTrailerDiscovery.Query.TRAILER
                            if (query == OfficialTrailerDiscovery.Query.TRAILER) {
                                viewModel.officialTrailerBrazilianFirst(operation.owner, operation.access.channels,
                                    authorized = { current(operation) },
                                    reserve = { OfficialTrailerQuota.reserve(context, it) },
                                    execute = { message -> operation.access.execute(message) { current(operation) } },
                                    fallbackSearch = { operation.access.searchGeneral(work, query,
                                        authorized = { current(operation) },
                                        reserve = { OfficialTrailerQuota.reserve(context, it) }) })
                            } else operation.access.searchGeneral(work, query,
                                authorized = { current(operation) },
                                reserve = { OfficialTrailerQuota.reserve(context, it) })
                        } else {
                            viewModel.resolveOfficialTrailer(
                                operation.owner, operation.selected, operation.access.channels, false,
                                authorized = { current(operation) },
                                reserve = { OfficialTrailerQuota.reserve(context, it) },
                                execute = { message -> operation.access.execute(message) { current(operation) } }
                            )?.let { listOf(it) }
                        }
                    }
                    if (!current(operation)) close(operation, false)
                    else {
                        resolved = true
                        failedSearch = candidates == null
                        results = candidates.orEmpty()
                        val automatic = if (general) {
                            results.firstOrNull { operation.extra == null && it.canAutoPlay }
                        } else results.firstOrNull()
                        if (automatic != null) selection = OfficialTrailerUiSelection(operation.owner, automatic)
                    }
                }
            }
            val candidate = selection
            if (candidate != null && decision != null) {
                OfficialTrailerDetailDialog(
                    candidate,
                    admitted = { windowVisible, surfaceVisible ->
                        OfficialTrailerPresentationGate.allows(
                            operation.owner, candidate, current(operation), consent != null,
                            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
                            pool.ownsOfficialSurface(operation, operation.owner.profileRevision),
                            windowVisible, surfaceVisible
                        )
                    },
                    current = { current(operation) },
                    onFinished = { failed ->
                        if (failed && current(operation)) {
                            results = results.filterNot { it.id == candidate.candidate.id }
                            selection = null
                            resolved = true
                            failedSearch = results.isEmpty()
                        } else close(operation, false)
                    }
                )
            } else {
                val initialFocus = remember(operation) { FocusRequester() }
                NuvioDialog(
                    onDismiss = { close(operation, false) },
                    title = stringResource(if (operation.extra == null) R.string.official_trailer_title else R.string.official_youtube_extras_title),
                    subtitle = if (resolved && failedSearch) officialYoutubeFailureLabel() else stringResource(when {
                        decision == null -> R.string.official_trailer_consent
                        !resolved -> R.string.official_trailer_loading
                        results.isEmpty() -> R.string.official_youtube_empty
                        else -> R.string.official_youtube_choose
                    })
                ) {
                    val dialogView = LocalView.current
                    DisposableEffect(dialogView, operation) {
                        var wasFocused = dialogView.hasWindowFocus()
                        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                            if (focused) wasFocused = true
                            else if (wasFocused && selection == null) close(operation, false)
                        }
                        val observer = dialogView.viewTreeObserver
                        observer.addOnWindowFocusChangeListener(listener)
                        onDispose {
                            val activeObserver = if (observer.isAlive) observer else dialogView.viewTreeObserver
                            if (activeObserver.isAlive) activeObserver.removeOnWindowFocusChangeListener(listener)
                        }
                    }
                    val canSearch = operation.selected == null && operation.access.textSearchAllowed
                    if (decision == null) {
                        if (canSearch) {
                            Button(onClick = { if (current(operation)) consent = true },
                                modifier = Modifier.focusRequester(initialFocus)) {
                                Text(stringResource(R.string.official_trailer_allow_search))
                            }
                        }
                        Button(onClick = { if (current(operation)) consent = false },
                            modifier = if (canSearch) Modifier else Modifier.focusRequester(initialFocus)) {
                            Text(stringResource(R.string.official_trailer_known))
                        }
                    } else if (resolved && results.isNotEmpty()) {
                        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 228.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(results.size) { index ->
                                val item = results[index]
                                Button(onClick = {
                                    if (current(operation)) selection = OfficialTrailerUiSelection(operation.owner, item)
                                }, modifier = Modifier.fillMaxWidth().then(
                                    if (index == 0) Modifier.focusRequester(initialFocus) else Modifier)) {
                                    Text(item.title, maxLines = 2)
                                }
                            }
                        }
                    }
                    if (operation.extra == null && operation.selected == null && viewModel.currentLegacyTrailerAvailable()) {
                        Button(onClick = { if (current(operation)) close(operation, true) }) {
                            Text(stringResource(R.string.official_trailer_use_available))
                        }
                    }
                    Button(onClick = { close(operation, false) }, modifier =
                        if (decision != null && (!resolved || results.isEmpty())) Modifier.focusRequester(initialFocus) else Modifier) {
                        Text(stringResource(R.string.official_trailer_close))
                    }
                    LaunchedEffect(decision, resolved, results) { runCatching { initialFocus.requestFocus() } }
                }
            }
        }
    }

    val activeProfile = profile ?: return null
    val activeAccess = access ?: return null
    val item = meta ?: return null
    if (blockedByDetailOverlay || !resumed.isAtLeast(Lifecycle.State.RESUMED)) return null
    val scope = OfficialTrailerUiOwner(activeProfile.first, activeProfile.second, item.id, revision + 1, item.apiType)
    if (!activeAccess.admits(scope, SystemClock.elapsedRealtime())) return null
    fun launch(selected: MetaTrailer?, extra: OfficialTrailerDiscovery.Query?,
        catalogCandidate: OfficialTrailerDiscovery.Candidate? = null) {
        if (request == null && accessSource?.value === activeAccess && !covered &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            activeAccess.admits(scope, SystemClock.elapsedRealtime()) &&
                (extra == null || activeAccess.textSearchAllowed) &&
                (catalogCandidate == null || (activeAccess.generalConsent && activeAccess.textSearchAllowed))) {
            val operation = DetailTrailerRequest(scope.copy(requestRevision = ++revision), activeAccess, selected, extra, catalogCandidate)
            if (pool.reserveOfficialSurface(operation, operation.owner.profileRevision)) {
                if (viewModel.beginOfficialTrailer(operation.owner)) request = operation
                else pool.releaseOfficialSurface(operation)
            }
        }
    }
    val autoCatalog = activeAccess.generalConsent && activeAccess.textSearchAllowed
    fun catalogAuthorized(): Boolean = autoCatalog && request == null &&
        accessSource?.value === activeAccess && !covered &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
        activeAccess.admits(scope, SystemClock.elapsedRealtime()) &&
        viewModel.officialTrailerCatalogWork(scope) != null
    val loadCatalog: (suspend (OfficialTrailerDiscovery.Query) -> List<MetaTrailer>?)? =
        if (!autoCatalog || request != null) null else { query ->
            val work = viewModel.officialTrailerCatalogWork(scope)
            if (work == null || !catalogAuthorized()) null else {
                fun stillCurrent() = catalogAuthorized() && viewModel.officialTrailerCatalogWork(scope) == work
                val tmdb = if (query == OfficialTrailerDiscovery.Query.TRAILER) withTimeoutOrNull(25_000L) {
                    viewModel.officialTmdbTrailerCatalog(scope, activeAccess.channels, ::stillCurrent,
                        reserve = { OfficialTrailerQuota.reserve(context, it) },
                        execute = { message -> activeAccess.execute(message, ::stillCurrent) })
                } else emptyList()
                val youtube = if (stillCurrent()) withTimeoutOrNull(40_000L) {
                    activeAccess.searchGeneral(work, query, ::stillCurrent,
                        reserve = { OfficialTrailerQuota.reserve(context, it) },
                        collectAllTrailerVariants = query == OfficialTrailerDiscovery.Query.TRAILER)
                } else null
                if (!stillCurrent() || ((tmdb == null || youtube == null) && tmdb.isNullOrEmpty() && youtube.isNullOrEmpty()) ||
                    (query != OfficialTrailerDiscovery.Query.TRAILER && youtube == null)) null
                else {
                    val references = tmdb.orEmpty().map { (reference, candidate) ->
                        com.nuvio.tv.data.trailer.officialCatalogTrailer(candidate, query).copy(
                            source = "TMDB",
                            lang = if (reference.brazilianLocale ||
                                candidate.language == OfficialTrailerDiscovery.Language.BR_AUDIO_METADATA) "pt-BR" else null
                        ).also { catalogCandidates[it] = query to candidate }
                    }
                    val found = youtube.orEmpty().map { candidate ->
                        com.nuvio.tv.data.trailer.officialCatalogTrailer(candidate, query).also {
                            catalogCandidates[it] = query to candidate
                        }
                    }
                    if (query == OfficialTrailerDiscovery.Query.TRAILER)
                        com.nuvio.tv.data.trailer.mergeOfficialTrailerCatalog(references, found)
                    else found
                }
            }
        }
    return DetailOfficialTrailerActions({ launch(it, null) }, { launch(null, it) },
        if (autoCatalog) catalogKey else null, loadCatalog,
        { trailer ->
            val entry = catalogCandidates[trailer]
            if (entry == null) false
            else {
                // Consume this click even if a live gate changed; never fall through to legacy playback.
                if (catalogAuthorized()) {
                    val (query, candidate) = entry
                    launch(trailer, query.takeUnless { it == OfficialTrailerDiscovery.Query.TRAILER }, candidate)
                }
                true
            }
        })
}
