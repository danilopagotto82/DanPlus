package com.nuvio.tv.ui.screens.ordemcerta

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontWeight
import com.nuvio.tv.ui.components.WatchedMarker
import com.nuvio.tv.ui.theme.NuvioTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import com.nuvio.tv.ui.screens.scout.ScoutProfileSectionBadge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Border
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.CachePolicy
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOn
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.core.ordemcerta.*
import com.nuvio.tv.core.profile.ProfileManager
import androidx.compose.ui.platform.LocalContext
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface OcProfileRouteEntryPoint {
    fun profileManager(): ProfileManager
    fun searchLimits(): com.nuvio.tv.core.ratinglimit.RatingLimitGate
    fun familyAccessRuntime(): OcFamilyAccessRuntime
    fun addonSettings(): OcAddonSettings
    fun catalogRepository(): com.nuvio.tv.domain.repository.CatalogRepository
    fun watchedItemsPreferences(): com.nuvio.tv.data.local.WatchedItemsPreferences
    fun tmdbMetadataService(): com.nuvio.tv.core.tmdb.TmdbMetadataService
    fun tmdbService(): com.nuvio.tv.core.tmdb.TmdbService
    fun layoutPreferenceDataStore(): com.nuvio.tv.data.local.LayoutPreferenceDataStore
}

// The active host supplies a profile-scoped editorial session.
internal val LocalOcProtectedSession = compositionLocalOf<OcProtectedSession?> { null }

@Composable
internal fun OcProtectedNavigator(onExit: () -> Unit, onDetail: (OcNavigation) -> Unit,
    origin: String = "menu", id: String = "", type: String = "") {
    val context = LocalContext.current
    val entry = remember(context.applicationContext) {
        EntryPointAccessors.fromApplication(context.applicationContext, OcProfileRouteEntryPoint::class.java)
    }
    val addon = remember(entry) { entry.addonSettings() }
    val addonStatus by addon.status.collectAsState()
    val posterWidth by entry.layoutPreferenceDataStore().posterCardWidthDp.collectAsState(initial = 126)
    val manager = remember(context.applicationContext) {
        EntryPointAccessors.fromApplication(context.applicationContext, OcProfileRouteEntryPoint::class.java).profileManager()
    }
    val profile by manager.activeProfileId.collectAsState()
    val ready by manager.activeProfileReady.collectAsState()
    val revision by manager.profileSelectionRevision.collectAsState()
    val historyGeneration by manager.profileHistoryGenerationChanges.collectAsState()
    val entryOrigin = if (origin == "detail-alternatives") "detail" else origin
    val session = if (entryOrigin == "detail") ocCompactDetailSession(id, type) else LocalOcProtectedSession.current
    val currentSession by rememberUpdatedState(session)
    val limits = remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, OcProfileRouteEntryPoint::class.java).searchLimits()
    }
    val restrictions by limits.limits.collectAsState()
    val searchable = restrictions[profile] == null && limits.limitFor(profile) == null &&
        (origin != "search" || com.nuvio.tv.ui.screens.search.UNIVERSAL_SEARCH_HOMOLOGATED)
    val admitted = ocEntryState(ORDEM_CERTA_NATIVE_HOMOLOGATED && ready && searchable,
        profile.toString(), revision, historyGeneration, session,entryOrigin,id,type)
    if (admitted == null || session == null) {
        BackHandler { onExit() }
        Column(Modifier.fillMaxSize().background(Color(0xFF070B19)).padding(24.dp)) {
            Text("Ordem Certa indisponivel. Confira Ajustes > Ordem Certa.", color = Color.White)
            Button(onClick = onExit) { Text("Voltar") }
        }
        return
    }
    var localHistory by remember(profile,revision,historyGeneration,session) { mutableStateOf<OcProfileHistory?>(null) }
    LaunchedEffect(profile,revision,historyGeneration,session) {
        if (session.history == null) {
            val prefs = EntryPointAccessors.fromApplication(context.applicationContext, OcProfileRouteEntryPoint::class.java).watchedItemsPreferences()
            try {
                prefs.observeAllItems(profile).flowOn(kotlinx.coroutines.Dispatchers.IO).collect { items ->
                    localHistory = if (manager.activeProfileReady.value &&
                        manager.activeProfileId.value == profile && manager.profileSelectionRevision.value == revision &&
                        manager.profileHistoryGenerationChanges.value == historyGeneration &&
                        currentSession === session && session.authorizedNow())
                        OcProfileHistory(profile.toString(),items) else null
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { localHistory = null }
        }
    }
    val personalizationOwner = addon.owner()?.takeIf { it.id == session.profileId }
    val personalization = key(personalizationOwner, session) {
        remember(personalizationOwner, session) {
            if (personalizationOwner != null) addon.observePersonalization(personalizationOwner)
            else kotlinx.coroutines.flow.flowOf(OcPersonalization())
        }.collectAsState(initial = OcPersonalization()).value
    }
    val saveCoverAction: (suspend (String, OcCoverChoice?) -> Boolean)? =
        if (personalizationOwner == null) null else { universeId, choice ->
            currentSession === session && session.authorizedNow() && addon.saveCover(personalizationOwner, universeId, choice)
        }
    val saveMainAction: (suspend (String, String?) -> Boolean)? =
        if (personalizationOwner == null) null else { universeId, choice ->
            currentSession === session && session.authorizedNow() && addon.saveMainJourney(personalizationOwner, universeId, choice)
        }
    key(session.profileId, session.profileRevision, session.historyGeneration, session.catalog) {
        val heroFacts = remember(session) { mutableStateMapOf<String, OcHeroFacts>() }
        val chapterCast = remember(session) { mutableStateMapOf<String, List<OcRawCastCredit>>() }
            CompositionLocalProvider(
                LocalOcHomePosterWidth provides posterWidth,
                LocalOcHeroFacts provides heroFacts,
                LocalOcChapterCast provides chapterCast,
                LocalOcProtectedSession provides session
            ) {
        OcIsolatedNavigator(session.catalog, profile.toString(), session.history ?: localHistory, onExit,
            onDetail = { detail ->
                // Recheck actual live manager values at the navigation boundary.
                if (currentSession === session &&
                    limits.limitFor(manager.activeProfileId.value) == null && ocEntryState(
                    ORDEM_CERTA_NATIVE_HOMOLOGATED && manager.activeProfileReady.value,
                    manager.activeProfileId.value.toString(), manager.profileSelectionRevision.value,
                    manager.profileHistoryGenerationChanges.value, currentSession,entryOrigin,id,type) != null) onDetail(detail)
            }, initialState = if (origin == "detail-alternatives" && admitted.page is OcPage.Journey) {
                val page = admitted.page as OcPage.Journey
                OcRouteState(admitted.profileId, OcPage.Universe(page.universeId)).rememberFocus(page.variantId)
            } else admitted, attribution = session.attributionNotice,
             privateStatus = addonStatus.takeIf { it.owner == addon.owner() && it.ready }?.message,
             personalization = personalization,
             saveCover = saveCoverAction,
             saveMainJourney = saveMainAction,
             loadJourney = session.loadJourney,
            artwork = { url, modifier -> OcCacheOnlyArtwork(url,modifier) },
            cardArtwork = { card, portrait, modifier ->
                OcPersonalizedArtwork(card, portrait, modifier, session, personalization)
            },
            heroArtwork = { card, modifier, alignLeft ->
                OcPersonalizedArtwork(card, false, modifier, session, personalization, heroFit = true,
                     heroAlignment = if (alignLeft) Alignment.CenterStart else Alignment.CenterEnd)
            },
            journeyTitleArtwork = { card -> OcJourneyTitleArtwork(card, session) },
            titleArtwork = { card, focused ->
                val title = @Composable {
                    val resolved = ocResolvedMediaLabel(card)
                    com.nuvio.tv.ui.components.FocusMarqueeText(resolved.first,focused,
                        MaterialTheme.typography.titleLarge,color=Color.White)
                }
                if (card.logo == null) title()
                else OcCacheOnlyArtwork(card.logo,Modifier.width(320.dp).height(64.dp),ContentScale.Fit,title)
            })
        }
    }
}


/** Offline composition host. No network access, live route or playback registration. */
@Composable
internal fun OcIsolatedNavigator(
    catalog: OcIsolatedCatalog,
    activeProfileId: String,
    history: OcProfileHistory?,
    onExit: () -> Unit,
    onDetail: (OcNavigation) -> Unit,
    initialState: OcRouteState = OcRouteState(activeProfileId),
    artwork: @Composable (String?, Modifier) -> Unit = { _, m -> Box(m.background(Color(0xFF121B33))) },
    titleArtwork: (@Composable (OcCardModel,Boolean) -> Unit)? = null,
    attribution: String? = null,
    onRemovePrivate: (() -> Unit)? = null,
    onImportPrivate: (() -> Unit)? = null,
    privateStatus: String? = null,
    cardArtwork: (@Composable (OcCardModel, Boolean, Modifier) -> Unit)? = null,
    onConnectFamily: (() -> Unit)? = null,
    onDisconnectFamily: (() -> Unit)? = null,
    loadJourney: (suspend (OcPage.Journey) -> Boolean)? = null,
    heroArtwork: (@Composable (OcCardModel, Modifier, Boolean) -> Unit)? = null,
    journeyTitleArtwork: (@Composable (OcCardModel) -> Unit)? = null,
    personalization: OcPersonalization = OcPersonalization(),
    saveCover: (suspend (String, OcCoverChoice?) -> Boolean)? = null,
    saveMainJourney: (suspend (String, String?) -> Boolean)? = null
) {
    var state by remember(activeProfileId,catalog,initialState) {
        mutableStateOf(initialState.changeProfile(activeProfileId))
    }
    var focusRequestToken by remember(activeProfileId,catalog) { mutableIntStateOf(0) }
    if (catalog.profileId != activeProfileId) {
        Column(Modifier.fillMaxSize().padding(24.dp)) {
            Text("Ordem Certa indisponivel neste perfil")
            Button(onClick=onExit) { Text("Voltar") }
        }
        return
    }
    fun back() {
        if (state.page == OcPage.Menu || state.stack.isEmpty()) onExit() else state = state.back()
    }
    BackHandler { back() }
    val page = state.page
    var loaded by remember(catalog, page) { mutableStateOf(page !is OcPage.Journey || loadJourney == null || catalog.hasJourney(page.variantId)) }
    var loading by remember(catalog, page) { mutableStateOf(false) }
    var retry by remember(catalog, page) { mutableIntStateOf(0) }
    LaunchedEffect(catalog, page, retry) {
        if (page is OcPage.Journey && !loaded && loadJourney != null) {
            loading = true
            try { loaded = loadJourney(page) } finally { loading = false }
        }
    }
    // Focus changes must not reparse the same editorial rows.
    val cards = remember(catalog, page, loaded) {
        when(page) {
            OcPage.Menu -> catalog.universes()
            is OcPage.Universe -> catalog.alternatives(page.id)
            is OcPage.Journey -> if (loaded) catalog.entries(page) else emptyList()
        }
    }
    val universe = (page as? OcPage.Universe)?.let { catalog.universePlan(it.id) }
    val display = LocalOcDisplayPrefs.current
    val chosenJourney = (page as? OcPage.Universe)?.let { current ->
        personalization.mainJourneys[current.id]?.takeIf { id -> catalog.alternatives(current.id).any { it.id == id } }
    }
    val shelves = remember(catalog, page, display, chosenJourney) {
        val editorial = when (page) {
            OcPage.Menu -> catalog.signatureShelves()
            is OcPage.Universe -> ocPersonalJourneyShelves(catalog.signatureJourneyShelves(page.id), chosenJourney)
            is OcPage.Journey -> emptyList()
        }
        val visible = display.visibleShelves(editorial)
        if (page == OcPage.Menu) com.nuvio.tv.core.ordemcerta.ocMergeMenuShelves(visible) else visible
    }
    var coverPicker by remember(page, activeProfileId) { mutableStateOf<String?>(null) }
    var mainPicker by remember(page, activeProfileId) { mutableStateOf<String?>(null) }
    coverPicker?.let { universeId ->
        if (saveCover != null) OcCoverPicker(catalog, universeId, loadJourney,
            personalization.covers[universeId], { coverPicker = null }) { choice -> saveCover(universeId, choice) }
    }
    mainPicker?.let { universeId ->
        if (saveMainJourney != null) OcMainJourneyPicker(catalog, universeId,
            personalization.mainJourneys[universeId], { mainPicker = null }) { choice ->
            val saved = saveMainJourney(universeId, choice)
            if (saved && state.page == OcPage.Universe(universeId)) {
                val target = choice ?: catalog.signatureRecommendedId(universeId)
                    ?: catalog.universePlan(universeId)?.primaryJourneyId
                if (target != null) state = state.rememberFocus(target)
                focusRequestToken++
            }
            saved
        }
    }
    val heroFacts = LocalOcHeroFacts.current
        val durations = heroFacts?.mapNotNull { (id, facts) -> facts.minutes?.let { id to it } }?.toMap().orEmpty()
        val shelfLabels = remember(catalog, page, history, activeProfileId, cards, durations, personalization) {
        when (page) {
            OcPage.Menu -> cards.associate { card ->
                val count = catalog.alternatives(card.id).size
                val chosen = personalization.mainJourneys[card.id]?.let { id -> catalog.alternatives(card.id).firstOrNull { it.id == id } }
                        ?: catalog.signatureRecommendedId(card.id)?.let { id -> catalog.alternatives(card.id).firstOrNull { it.id == id } }
                    val duration = chosen?.let { ocRuntimeTotal(catalog.entries(OcPage.Journey(card.id, it.id)), durations) }
                    val orderLabel = when (chosen?.orderKind) {
                        "editorial" -> "Ordem editorial"
                        "release" -> "Ordem de lançamento"
                        else -> null
                    }
                    card.id to listOfNotNull(orderLabel, if (count == 1) "1 jornada" else "$count jornadas",
                        duration?.let(::ocFormatMinutes)).joinToString("  ·  ")
            }
            is OcPage.Universe -> cards.mapNotNull { card ->
                val entries = catalog.entries(OcPage.Journey(page.id, card.id))
                val actual = ocJourneyProgress(activeProfileId, history, entries)
                val recommended = catalog.signatureRecommendedId(page.id) == card.id
                val label = listOfNotNull(
                    if (recommended) "Recomendada" else null,
                        card.entryCount?.let { if (it == 1) "1 título" else "$it títulos" },
                        ocRuntimeTotal(entries, durations)?.let(::ocFormatMinutes),
                    actual?.takeIf { it.trackable > 0 }?.let { it.completed.toString() + "/" + it.trackable + " assistidos" }
                ).joinToString(" · ").takeIf { it.isNotBlank() }
                label?.let { card.id to it }
            }.toMap()
            is OcPage.Journey -> emptyMap()
        }
    }
    val progress = remember(activeProfileId, history, page, cards) {
        if (page is OcPage.Journey && loaded) ocJourneyProgress(activeProfileId,history,cards) else null
    }
    val menu = page == OcPage.Menu
    val menuHasControls = listOf(onDisconnectFamily, onConnectFamily, onImportPrivate, onRemovePrivate).any { it != null }
    val visibleJourneyNames = remember(catalog, shelves, display, page) {
        if (menu) shelves.flatMap { it.cards }.associate { card ->
            card.id to display.visibleShelves(catalog.signatureJourneyShelves(card.id))
                .flatMap { it.cards }.map { it.title }
        } else emptyMap()
    }
    Column(Modifier.fillMaxSize().background(Color(0xFF070B19)),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        var manageCatalog by remember(page) { mutableStateOf(false) }
        if ((menu && menuHasControls) || (page is OcPage.Journey && loadJourney == null &&
                catalog.alternatives(page.universeId).size > 1)) Row(
            Modifier.padding(horizontal = 24.dp), horizontalArrangement=Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (page == OcPage.Menu && listOf(onDisconnectFamily, onConnectFamily, onImportPrivate, onRemovePrivate).any { it != null }) {
                Button(onClick = { manageCatalog = true }) { Text("Gerenciar catálogo") }
            }
            if (page is OcPage.Journey && loadJourney == null && catalog.alternatives(page.universeId).size > 1) {
                Button(onClick = {
                    val universePage = OcPage.Universe(page.universeId)
                    state = if (state.stack.lastOrNull() == universePage) state.back()
                        else state.copy(page = universePage)
                    state = state.rememberFocus(page.variantId)
                }) { Text("Jornadas alternativas") }
            }
        }
        if (manageCatalog && page == OcPage.Menu) {
            com.nuvio.tv.ui.components.NuvioDialog(onDismiss = { manageCatalog = false },
                title = "Gerenciar catálogo", solidWithoutBlur = true) {
            if (page == OcPage.Menu && onDisconnectFamily != null) {
                Button(onClick = onDisconnectFamily) { Text("Desconectar Ordem Certa") }
            }
            if (page == OcPage.Menu && onConnectFamily != null) {
                Button(onClick = onConnectFamily) { Text("Conectar Ordem Certa") }
            }
            if (page == OcPage.Menu && onImportPrivate != null) {
                Button(onClick = onImportPrivate) { Text("Importar atualização privada") }
            }
            if (page == OcPage.Menu && onRemovePrivate != null) {
                var confirmRemove by remember { mutableStateOf(false) }
                Button(onClick = { confirmRemove = !confirmRemove }) {
                    Text(if (confirmRemove) "Cancelar remoção" else "Remover catálogo privado")
                }
                if (confirmRemove) Button(onClick = onRemovePrivate) { Text("Confirmar remoção") }
            }
                Button(onClick = { manageCatalog = false }) { Text("Fechar") }
            }
        }
        val heading = when(page) {
            OcPage.Menu -> "Ordem Certa"
            is OcPage.Universe -> "Jornadas e alternativas"
            is OcPage.Journey -> catalog.alternatives(page.universeId).singleOrNull { it.id == page.variantId }?.title
                ?: "Sequência da jornada"
        }
        // Connection badge is drawn inside the menu hero, not in its own layout row.
        if (page is OcPage.Journey && !loaded) {
            Text(if (loading) "Carregando jornada..." else "Jornada indisponivel", color = Color.White)
            if (!loading) Button(onClick = { retry++ }) { Text("Tentar novamente") }
        } else if (cards.isEmpty()) Text("Nenhuma jornada disponivel",color=Color.White)
        key(page) {
            if (page !is OcPage.Journey) {
                OcSignatureShelfBrowser(
                    shelves = shelves,
                    heading = if (page == OcPage.Menu) "Ordem Certa" else "Seu universo",
                    subtitle = if (page == OcPage.Menu) "Filmes e séries, na ordem ideal."
                        else "Escolha como deseja acompanhar a história.",
                    requestedFocusId = state.focusByPage[page],
                    onSelect = { card ->
                        state = state.rememberFocus(card.id)
                        state = if (page == OcPage.Menu) catalog.openUniverseOverview(state, card.id)
                            else catalog.openJourney(state, card.id)
                    },
                    onFocused = { id -> state = state.rememberFocus(id) },
                    modifier = Modifier.weight(1f),
                    universeHeader = universe?.universe,
                    primaryJourneyId = universe?.primaryJourneyId,
                    editorialDefaultLabel = universe?.defaultLabel,
                    editorialDefaultJourneyId = universe?.defaultJourneyId,
                    focusRequestToken = focusRequestToken,
                    cardLabels = shelfLabels,
                    artwork = artwork, cardArtwork = cardArtwork, titleArtwork = titleArtwork,
                    menu = menu, visibleJourneyNames = visibleJourneyNames,
                    menuAttribution = attribution.takeIf { menu }, heroArtwork = heroArtwork,
                    completeJourneyId = (page as? OcPage.Universe)?.let { catalog.signatureRecommendedId(it.id) },
                    chosenJourneyId = chosenJourney,
                    connectionStatus = privateStatus.takeIf { menu },
                    onChooseCover = if (saveCover != null && menu) { id: String -> coverPicker = id } else null,
                    onChooseMainJourney = if (saveMainJourney != null && page is OcPage.Universe) { { mainPicker = page.id } } else null
                )
            } else OcIsolatedRow(heading,cards,true,onSelect={ card ->
                state = state.rememberFocus(card.id)
                com.nuvio.tv.core.ordemcerta.OcActiveJourneyBridge.record(cards, card.id)
                ocDetailIntent(card)?.let(onDetail)
            }, artwork=artwork, requestedFocusId=state.focusByPage[page], focusRequestToken=focusRequestToken,
                watchedEntries=progress?.watchedEntries.orEmpty(), cardArtwork=cardArtwork,
                titleArtwork=titleArtwork, universeHeader=universe?.universe,
                primaryJourneyId=universe?.primaryJourneyId, editorialDefaultLabel=universe?.defaultLabel,
                cardLabels=progress?.next?.let { mapOf(it.id to "Próximo") }.orEmpty(),
                modifier = Modifier.weight(1f), journeyStyle = true,
                journeyProgress = progress, journeyTitleArtwork = journeyTitleArtwork,
                journeyHeroArtwork = heroArtwork,
                journeyControls = {
                    if (page is OcPage.Journey && loadJourney != null) {
                        val visibleIds = display.visibleShelves(catalog.signatureJourneyShelves(page.universeId))
                            .flatMap { it.cards }.map { it.id }.toSet()
                        val alternatives = catalog.alternatives(page.universeId)
                            .filter { it.id == page.variantId || it.id in visibleIds }
                        if (alternatives.size > 1) androidx.compose.foundation.lazy.LazyRow(
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(alternatives.size, key = { alternatives[it].id }) { i ->
                                val option = alternatives[i]
                                ScoutProfileSectionBadge(label = option.title, icon = Icons.Default.List,
                                    selected = option.id == page.variantId, onClick = {
                                        if (option.id != page.variantId) state = state.copy(page = OcPage.Journey(page.universeId, option.id))
                                    })
                            }
                        }
                    }
                },
                onContinueJourney = { progress?.next?.let { next ->
                    state = state.rememberFocus(next.id); focusRequestToken++
                } },
                onFocused={id ->
                // Preserve the last actual DPAD focus independently from requested restoration.
                state=state.rememberFocus(id)
            })
        }
    }
}

internal val LocalOcOpenEntry = compositionLocalOf<(String,String,String)->Unit> { { _,_,_ -> } }
internal val LocalOcOpenMedia = compositionLocalOf<(OcNavigation)->Unit> { { _ -> } }

@Composable
internal fun ocAdmittedEntry(origin: String, id: String, type: String): OcProtectedSession? {
    if (!ORDEM_CERTA_NATIVE_HOMOLOGATED) return null
    val context = LocalContext.current.applicationContext
    val manager = remember(context) { EntryPointAccessors.fromApplication(context,OcProfileRouteEntryPoint::class.java).profileManager() }
    val profile by manager.activeProfileId.collectAsState()
    val revision by manager.profileSelectionRevision.collectAsState()
    val generation by manager.profileHistoryGenerationChanges.collectAsState()
    val ready by manager.activeProfileReady.collectAsState()
    val session = if (origin == "detail") ocCompactDetailSession(id, type) else LocalOcProtectedSession.current
    val limits = remember(context) {
        EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java).searchLimits()
    }
    val restrictions by limits.limits.collectAsState()
    if (restrictions[profile] != null || limits.limitFor(profile) != null) return null
    return session?.takeIf { ocEntryState(ready,profile.toString(),revision,generation,it,origin,id,type) != null }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun OcProtectedEntryCard(origin: String, id: String, type: String = "", modifier: Modifier = Modifier) {
    if (origin == "detail") {
        OcDetailSignatureSection(id, type, modifier)
        return
    }
    val session = ocAdmittedEntry(origin,id,type) ?: return
    if (!session.authorizedNow()) return
    val card = if (origin == "home") ocFeaturedCard(session) else session.lookup?.let(::ocDetailRow)
    val open = LocalOcOpenEntry.current
    if (card == null) return
    Column(modifier.fillMaxWidth().padding(12.dp).focusGroup(),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (origin == "home") "Universo em destaque" else "Ordem Certa",
            color=Color(0xFFD4AF37), style=MaterialTheme.typography.titleLarge)
        Button(onClick={ if (session.authorizedNow()) open(origin,id,type) },modifier=Modifier.width(260.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f/9f)) {
                OcApprovedArtwork(card, false, Modifier.fillMaxSize(), session)
                card.position?.let { pos ->
                    Text(pos.toString(),Modifier.align(Alignment.TopStart).background(Color(0xFF070B19)).padding(6.dp),
                        color=Color(0xFFD4AF37))
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun OcDetailSignatureSection(id: String, type: String, modifier: Modifier) {
    val session = ocCompactDetailSession(id, type, narrativePreview = true) ?: return
    val context = LocalContext.current.applicationContext
    val access = remember(context) { EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java) }
    val manager = remember(access) { access.profileManager() }
    val limits = remember(access) { access.searchLimits() }
    val profile by manager.activeProfileId.collectAsState()
    val ready by manager.activeProfileReady.collectAsState()
    val revision by manager.profileSelectionRevision.collectAsState()
    val generation by manager.profileHistoryGenerationChanges.collectAsState()
    val restrictions by limits.limits.collectAsState()
    val latest by rememberUpdatedState(session)
    fun live() = latest === session && session.authorizedNow() &&
        manager.activeProfileReady.value && manager.activeProfileId.value.toString() == session.profileId &&
        manager.profileSelectionRevision.value == session.profileRevision &&
        manager.profileHistoryGenerationChanges.value == session.historyGeneration &&
        limits.limitFor(manager.activeProfileId.value) == null
    if (!ORDEM_CERTA_NATIVE_HOMOLOGATED || !ready || profile.toString() != session.profileId ||
        revision != session.profileRevision || generation != session.historyGeneration ||
        restrictions[profile] != null || !live()) return
    val lookup = session.lookup
    val preview = lookup?.items?.let(::ocDefaultForDetails)?.takeIf {
        ocEntryState(true, session.profileId, revision, generation, session, "detail", id, type) != null
    }
    val choices = session.lookupChoices
    val parents = choices.mapNotNull { it.get("parentUniverseId")?.takeIf { v -> v.isJsonPrimitive }?.asString }.distinct()
    val anchor = preview ?: choices.firstOrNull().takeIf { parents.size == 1 } ?: return
    val anchorVariant = anchor.get("variantId")?.asString ?: return
    val anchorOccurrence = anchor.getAsJsonObject("current")?.get("entryId")?.asString ?: return
    val anchorType = type.substringBefore('|') + "|" + anchorVariant + "|" + anchorOccurrence
    val neighbors = remember(session, lookup, preview) {
        if (preview == null || lookup == null) emptyList() else session.catalog.detailNeighbors(lookup)
    }
    val currentId = preview?.getAsJsonObject("current")?.get("entryId")?.asString
    val index = neighbors.indexOfFirst { it.id == currentId }
    val open = LocalOcOpenEntry.current
    val openMedia = LocalOcOpenMedia.current
    var localHistory by remember(profile, revision, generation, session) { mutableStateOf<OcProfileHistory?>(null) }
    LaunchedEffect(profile, revision, generation, session) {
        if (session.history == null) {
            try {
                access.watchedItemsPreferences().observeAllItems(profile).flowOn(kotlinx.coroutines.Dispatchers.IO).collect { items ->
                    localHistory = if (live()) OcProfileHistory(profile.toString(), items) else null
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { localHistory = null }
        }
    }
    val watched = remember(profile, session, localHistory, neighbors) {
        ocJourneyProgress(profile.toString(), session.history ?: localHistory, neighbors)?.watchedEntries.orEmpty()
    }
    val gold = Color(0xFFD4AF37)
    val champagne = Color(0xFFF3E5AB)
    Column(modifier.fillMaxWidth().padding(end = 24.dp, top = 8.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.tv.material3.Icon(Icons.Default.List, null, Modifier.size(22.dp), tint = gold)
            Text("Ordem Certa", color = champagne, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Box(Modifier.weight(1f).height(1.dp).background(gold.copy(alpha = .45f)))
        }
        if (preview != null && index >= 0) {
            preview.get("title")?.takeIf { it.isJsonPrimitive }?.asString?.let {
                Text(it, color = champagne, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold, maxLines = 2)
            }
            preview.getAsJsonObject("current")?.get("reason")?.takeIf { it.isJsonPrimitive }?.asString?.let {
                Text(it, color = Color(0xFFDDE3EB), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (preview != null && index >= 0) neighbors.forEachIndexed { i, entry ->
                key(entry.id) {
                    val current = i == index
                    val label = when { i < index -> "Anterior"; current -> "Atual"; else -> "Próximo" }
                    val shape = RoundedCornerShape(10.dp)
                    val content: @Composable () -> Unit = {
                        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
                            OcApprovedArtwork(entry, true, Modifier.fillMaxSize(), session)
                            Column(Modifier.align(Alignment.TopStart).padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(label, color = if (current) Color(0xFF070B19) else champagne,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.background(if (current) gold else Color(0xE6111827), RoundedCornerShape(8.dp))
                                        .padding(horizontal = 6.dp, vertical = 3.dp))
                                entry.position?.let { pos ->
                                    Text(pos.toString(), color = champagne, style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.background(Color(0xE6070B19), RoundedCornerShape(6.dp)).padding(5.dp))
                                }
                            }
                            if (entry.id in watched) WatchedMarker(Modifier.align(Alignment.TopEnd)
                                .padding(end = NuvioTheme.spacing.sm, top = NuvioTheme.spacing.sm).zIndex(2f))
                        }
                    }
                    val navigation = entry.navigation
                    if (current || (navigation != null && session.loadJourney != null)) {
                        Card(onClick = {
                            if (live()) {
                                if (current) open("detail", id, anchorType)
                                else navigation?.let(openMedia)
                            }
                        }, modifier = Modifier.width(120.dp).semantics { contentDescription = "$label: "+entry.title },
                            shape = CardDefaults.shape(shape),
                            colors = CardDefaults.colors(containerColor = Color(0xFF121B33), focusedContainerColor = Color(0xFF26334B)),
                            border = CardDefaults.border(
                                border = Border(BorderStroke(if (current) 2.dp else 1.dp,
                                    if (current) gold else Color(0xFF455164)), shape = shape),
                                focusedBorder = Border(BorderStroke(2.dp, champagne), shape = shape)),
                            scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)) { content() }
                    } else Box(Modifier.width(120.dp).background(Color(0xFF121B33), shape)) { content() }
                }
            }
            Column(Modifier.weight(1f).widthIn(max = 276.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (preview != null && index >= 0) OcDetailSignatureAction("Conheça mais da história", "Ver a jornada completa", true) {
                    if (live()) open("detail", id, anchorType)
                }
                if (preview == null || index < 0 || choices.map { it.get("variantId")?.asString }.distinct().size > 1)
                    OcDetailSignatureAction("Veja outras versões da ordem", "Escolher uma jornada", false) {
                        if (live()) open("detail-alternatives", id, anchorType)
                    }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun OcDetailSignatureAction(title: String, subtitle: String, primary: Boolean, action: () -> Unit) {
    val gold = Color(0xFFD4AF37)
    val champagne = Color(0xFFF3E5AB)
    val shape = RoundedCornerShape(10.dp)
    Card(onClick = action, modifier = Modifier.fillMaxWidth(),
        shape = CardDefaults.shape(shape),
        colors = CardDefaults.colors(containerColor = if (primary) Color(0xFF302A20) else Color(0xFF172337),
            focusedContainerColor = Color(0xFF26334B)),
        border = CardDefaults.border(border = Border(BorderStroke(1.dp, if (primary) gold else Color(0xFF455164)), shape = shape),
            focusedBorder = Border(BorderStroke(2.dp, champagne), shape = shape)),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = champagne, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2)
            Text(subtitle, color = Color(0xFFCBD5E1), style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
}


/** Reuse the existing localized Focus Dock logo resolver for the focused journey entry. */
@Composable
private fun OcJourneyTitleArtwork(card: OcCardModel, session: OcProtectedSession) {
    val context = LocalContext.current.applicationContext
    val entry = remember(context) {
        EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java)
    }
    val configured by com.nuvio.tv.core.tmdb.TmdbApiKey.configured.collectAsState()
    var logo by remember(card.id, card.logo, card.artworkReference, card.navigation, session, configured) {
        mutableStateOf(ocArt(card.logo))
    }
    LaunchedEffect(card.id, card.logo, card.artworkReference, card.navigation, session, configured) {
        if (logo != null || !configured || !session.authorizedNow() || card.navigation == null) return@LaunchedEffect
        val conventional = session.resolveArtworkRepresentative != null
        val reference = ocResolveArtworkIdentity(card, entry.tmdbService(), conventional) ?: return@LaunchedEffect
        if (!session.authorizedNow()) return@LaunchedEffect
        val type = if (reference.type == "movie") com.nuvio.tv.domain.model.ContentType.MOVIE
            else com.nuvio.tv.domain.model.ContentType.SERIES
        val service = entry.tmdbMetadataService()
        if (!session.authorizedNow()) return@LaunchedEffect
        val found = service.fetchFocusDockLogo(reference.id.toString(), type, null, "pt-BR")
        if (session.authorizedNow()) logo = ocArt(found)
    }
    if (!session.authorizedNow()) return
    val resolved = ocResolvedMediaLabel(card)
    val fallback: @Composable () -> Unit = {
        Text(LocalOcHeroFacts.current?.get(card.id)?.title ?: resolved.first, color = Color(0xFFF3E5AB), style = MaterialTheme.typography.headlineLarge,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, maxLines = 2)
    }
    val url = logo
    if (url == null) fallback()
    else {
        var loaded by remember(url, session) { mutableStateOf(false) }
        Box(Modifier.width(440.dp).height(68.dp), contentAlignment = Alignment.CenterStart) {
            AsyncImage(model = url, contentDescription = resolved.first,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart, onSuccess = { loaded = true }, onError = { loaded = false })
            if (!loaded) fallback()
        }
    }
}

@Composable
private fun OcCoverPicker(
    catalog: OcIsolatedCatalog, universeId: String, loadJourney: (suspend (OcPage.Journey) -> Boolean)?,
    selected: OcCoverChoice?, onDismiss: () -> Unit, onSave: suspend (OcCoverChoice?) -> Boolean
) {
    val alternatives = catalog.alternatives(universeId)
    var variant by remember(universeId) { mutableStateOf(selected?.variantId?.takeIf { id -> alternatives.any { it.id == id } }) }
    var entries by remember(variant) { mutableStateOf<List<OcCardModel>>(emptyList()) }
    var loading by remember(variant) { mutableStateOf(false) }
    var error by remember(variant) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(variant, catalog) {
        val id = variant ?: return@LaunchedEffect
        val page = OcPage.Journey(universeId, id)
        loading = true
        try {
            if (!catalog.hasJourney(id) && loadJourney?.invoke(page) != true) error = true
            else entries = catalog.entries(page).filter {
                it.navigation?.type == "movie" && it.releaseStatus != "upcoming"
            }.distinctBy { it.navigation?.imdbId }
        } finally { loading = false }
    }
    fun save(choice: OcCoverChoice?) {
        if (saving) return
        saving = true
        scope.launch {
            try { if (onSave(choice)) onDismiss() else error = true }
            catch (c: kotlinx.coroutines.CancellationException) { throw c }
            catch (_: Exception) { error = true }
            finally { saving = false }
        }
    }
    com.nuvio.tv.ui.components.NuvioDialog(onDismiss = onDismiss, title = "Filme de capa", solidWithoutBlur = true) {
        Text("Escolha um filme desta coleção. O título da coleção será preservado.")
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (variant == null) items(alternatives.size, key = { alternatives[it].id }) { index ->
                val item = alternatives[index]
                Button(onClick = { variant = item.id }, enabled = !saving) { Text(item.title) }
            } else {
                item { Button(onClick = { variant = null }, enabled = !saving) { Text("Escolher outra jornada") } }
                if (loading) item { Text("Carregando filmes...") }
                else if (entries.isEmpty()) item { Text("Nenhum filme disponível nesta jornada.") }
                items(entries.size, key = { entries[it].id }) { index ->
                    val film = entries[index]
                    Button(onClick = { variant?.let { save(OcCoverChoice(it, film.id)) } }, enabled = !saving) {
                        Text(if (selected?.entryId == film.id && selected?.variantId == variant) "✓ " + film.title else film.title)
                    }
                }
            }
        }
        if (error) Text("Não foi possível carregar ou salvar. Tente outra jornada.")
        Button(onClick = { save(null) }, enabled = !saving) { Text("Restaurar capa padrão") }
        Button(onClick = onDismiss) { Text("Fechar") }
    }
}

@Composable
private fun OcMainJourneyPicker(
    catalog: OcIsolatedCatalog, universeId: String, selected: String?,
    onDismiss: () -> Unit, onSave: suspend (String?) -> Boolean
) {
    val options = catalog.alternatives(universeId)
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun save(id: String?) {
        if (saving) return
        saving = true
        scope.launch {
            try { if (onSave(id)) onDismiss() else error = true }
            catch (c: kotlinx.coroutines.CancellationException) { throw c }
            catch (_: Exception) { error = true }
            finally { saving = false }
        }
    }
    com.nuvio.tv.ui.components.NuvioDialog(onDismiss = onDismiss, title = "Minha jornada principal", solidWithoutBlur = true) {
        Text("Escolha o destaque do Seu Universo, sem alterar a ordem editorial.")
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(options.size, key = { options[it].id }) { index ->
                val item = options[index]
                Button(onClick = { save(item.id) }, enabled = !saving) {
                    Text(if (item.id == selected) "✓ " + item.title else item.title)
                }
            }
        }
        if (error) Text("Não foi possível salvar neste perfil.")
        Button(onClick = { save(null) }, enabled = !saving) { Text("Restaurar jornada padrão") }
        Button(onClick = onDismiss) { Text("Fechar") }
    }
}

@Composable
private fun OcPersonalizedArtwork(
    card: OcCardModel, portrait: Boolean, modifier: Modifier, session: OcProtectedSession,
    prefs: OcPersonalization, heroFit: Boolean = false, heroAlignment: Alignment = Alignment.CenterEnd
) {
    val choice = prefs.covers[card.id].takeIf { !portrait && session.catalog.universePlan(card.id) != null }
    val context = LocalContext.current.applicationContext
    val entry = remember(context) { EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java) }
    val configured by com.nuvio.tv.core.tmdb.TmdbApiKey.configured.collectAsState()
    val member by produceState<OcCardModel?>(null, card.id, choice, session, configured) {
        value = null
        if (choice == null || !session.authorizedNow() ||
            session.catalog.alternatives(card.id).none { it.id == choice.variantId }) return@produceState
        val page = OcPage.Journey(card.id, choice.variantId)
        if (!session.catalog.hasJourney(choice.variantId) && session.loadJourney?.invoke(page) != true) return@produceState
        if (!session.authorizedNow()) return@produceState
        val candidate = session.catalog.entries(page).firstOrNull {
            it.id == choice.entryId && it.navigation?.type == "movie" && it.releaseStatus != "upcoming"
        } ?: return@produceState
        val backdrop = ocArt(candidate.backdrop) ?: if (configured) {
            try {
                val ref = ocResolveArtworkIdentity(candidate, entry.tmdbService(), session.resolveArtworkRepresentative != null)
                if (ref != null && session.authorizedNow()) ocArt(entry.tmdbMetadataService().fetchPosterArt(
                    ref.id.toString(), com.nuvio.tv.domain.model.ContentType.MOVIE, "pt-BR")?.backdrop) else null
            } catch (c: kotlinx.coroutines.CancellationException) { throw c }
            catch (_: Exception) { null }
        } else null
        if (backdrop != null && session.authorizedNow()) value = candidate.copy(backdrop = backdrop)
    }
    val chosen = member?.takeIf { choice != null && it.id == choice.entryId && session.authorizedNow() }
        ?.copy(id = card.id, title = card.title)
    OcApprovedArtwork(chosen ?: card, portrait, modifier, session, heroFit, heroAlignment)
}

internal data class OcHeroFacts(val title: String?, val synopsis: String?, val genres: List<String>,
        val year: String?, val minutes: Int?, val rating: Double?, val ageRating: String?)
    internal val LocalOcHeroFacts = compositionLocalOf<androidx.compose.runtime.snapshots.SnapshotStateMap<String, OcHeroFacts>?> { null }

    internal fun ocFormatMinutes(minutes: Long): String =
        if (minutes >= 60) "${minutes / 60}h ${minutes % 60}min" else "${minutes}min"

    @Composable
    internal fun OcLoadJourneyFacts(cards: List<OcCardModel>, focused: OcCardModel?) {
        val session = LocalOcProtectedSession.current
        val cache = LocalOcHeroFacts.current
        if (session == null || cache == null) return
        val context = LocalContext.current.applicationContext
        val entry = remember(context) { EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java) }
        val configured by com.nuvio.tv.core.tmdb.TmdbApiKey.configured.collectAsState()
        LaunchedEffect(cards, focused?.id, session, configured, cache != null) {
            if (session == null || cache == null || !configured || focused == null || !session.authorizedNow()) return@LaunchedEffect
            // Fast DPAD movement never queues requests. Only a settled focused item and short,
            // currently open journeys are warmed; long journeys warm two adjacent items at most.
            delay(240)
            val index = cards.indexOfFirst { it.id == focused.id }
            val queue = (listOf(focused) + if (cards.size <= 12) cards else
                cards.drop((index + 1).coerceAtLeast(0)).take(2)).distinctBy { it.id }
            for ((i, card) in queue.withIndex()) {
                if (!session.authorizedNow()) break
                if (card.releaseStatus == "upcoming" || card.navigation == null) continue
                val known = cache[card.id]
                if (known != null && (i != 0 || known.ageRating != null)) continue
                if (i != 0) delay(500)
                val resolved = try { kotlinx.coroutines.withTimeoutOrNull(3500) {
                    val ref = ocResolveArtworkIdentity(card, entry.tmdbService(), session.resolveArtworkRepresentative != null)
                        ?: return@withTimeoutOrNull null
                    val type = if (ref.type == "movie") com.nuvio.tv.domain.model.ContentType.MOVIE
                        else com.nuvio.tv.domain.model.ContentType.SERIES
                    val service = entry.tmdbMetadataService()
                    val home = service.fetchHomeHero(ref.id.toString(), type, "pt-BR") ?: return@withTimeoutOrNull null
                    if (!session.authorizedNow()) return@withTimeoutOrNull null
                    val nav = card.navigation
                    val season = nav?.season
                    val episode = nav?.episode
                    val exact = if (season != null && episode != null)
                        service.fetchEpisodeEnrichment(ref.id.toString(), listOf(season), "pt-BR")[season to episode] else null
                    val movie = nav?.type == "movie"
                    val age = if (i == 0) home.ageRating ?: service.fetchHomeAgeRating(ref.id.toString(), type, "pt-BR") else home.ageRating
                    OcHeroFacts(if (movie) home.localizedTitle else exact?.title,
                        if (movie) home.description else exact?.overview?.takeIf { it.isNotBlank() } ?: home.description, home.genres, home.releaseInfo,
                        (if (movie) home.runtimeMinutes else exact?.runtimeMinutes)?.takeIf { it > 0 }, home.rating, age)
                } } catch (c: kotlinx.coroutines.CancellationException) { throw c }
                catch (_: Exception) { null }
                if (resolved != null && session.authorizedNow()) {
                    if (cache.size >= 256 && card.id !in cache) cache.keys.firstOrNull()?.let { cache.remove(it) }
                    cache[card.id] = resolved
                }
            }
        }
    }

    // Only typed references from the approved private projection resolve through the existing TMDB cache.
internal suspend fun ocResolveArtworkIdentity(card: OcCardModel, resolver: com.nuvio.tv.core.tmdb.TmdbService,
    conventional: Boolean): OcArtworkReference? {
    card.artworkReference?.let { return it }
    if (!conventional) return null
    val nav = card.navigation ?: return null
    val id = nav.imdbId.takeIf { it.matches(Regex("tt[0-9]+")) } ?: return null
    val tmdb = resolver.ensureTmdbId(id, nav.type)?.toIntOrNull()?.takeIf { it in 1..999_999_999 } ?: return null
    return OcArtworkReference(tmdb, nav.type)
}

@Composable
private fun OcApprovedArtwork(card: OcCardModel, portrait: Boolean, modifier: Modifier, session: OcProtectedSession,
    heroFit: Boolean = false, heroAlignment: Alignment = Alignment.CenterEnd) {
    val context = LocalContext.current.applicationContext
    val entry = remember(context) {
        EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java)
    }
    val metadata = remember(entry) { entry.tmdbMetadataService() }
    val explicit = if (portrait) card.poster else card.backdrop
    val tmdbConfigured by com.nuvio.tv.core.tmdb.TmdbApiKey.configured.collectAsState()
    val conventional = session.resolveArtworkRepresentative != null
    var explicitFailed by remember(card.id, card.artworkReference, card.navigation, portrait, session, explicit) { mutableStateOf(false) }
    val preferMember = heroFit && conventional && card.inheritedArtwork
        val original = if (conventional && (explicitFailed || preferMember)) null else explicit
    var resolved by remember(card.id, card.artworkReference, card.navigation, portrait, session, tmdbConfigured, explicit) { mutableStateOf<String?>(null) }
    LaunchedEffect(card.id, card.artworkReference, card.navigation, portrait, session, tmdbConfigured, original) {
        if (original != null || !tmdbConfigured || !session.authorizedNow()) return@LaunchedEffect
        val candidate = if (!preferMember && (card.artworkReference != null || card.navigation != null)) card
            else session.resolveArtworkRepresentative?.invoke(card.id) ?: return@LaunchedEffect
        if (!session.authorizedNow()) return@LaunchedEffect
        if (candidate !== card && !portrait && ocArt(candidate.backdrop) != null) {
            if (session.authorizedNow()) resolved = ocArt(candidate.backdrop)
            return@LaunchedEffect
        }
        val reference = ocResolveArtworkIdentity(candidate, entry.tmdbService(), conventional) ?: return@LaunchedEffect
        if (!session.authorizedNow()) return@LaunchedEffect
        val type = if (reference.type == "movie") com.nuvio.tv.domain.model.ContentType.MOVIE
            else com.nuvio.tv.domain.model.ContentType.SERIES
        val season = candidate.navigation?.season
        val episode = candidate.navigation?.episode
        val exactEpisode = !portrait && candidate === card && season != null && episode != null
        val exactStill = if (exactEpisode && season != null && episode != null)
            metadata.fetchEpisodeEnrichment(reference.id.toString(), listOf(season), "pt-BR")[season to episode]?.thumbnail else null
        val image = if (exactStill == null) metadata.fetchPosterArt(reference.id.toString(), type, "pt-BR") else null
        if (session.authorizedNow()) {
            resolved = ocArt(exactStill ?: if (portrait) image?.poster ?: image?.backdrop else image?.backdrop)
            if (resolved == null && !portrait && card.navigation == null && conventional) {
                val fallback = session.resolveArtworkRepresentative?.invoke(card.id)
                if (session.authorizedNow() && fallback != null) {
                    resolved = ocArt(fallback.backdrop)
                    if (resolved == null) {
                        val fallbackRef = ocResolveArtworkIdentity(fallback, entry.tmdbService(), true)
                        if (fallbackRef != null && fallbackRef != reference && session.authorizedNow()) {
                            val fallbackType = if (fallbackRef.type == "movie") com.nuvio.tv.domain.model.ContentType.MOVIE
                                else com.nuvio.tv.domain.model.ContentType.SERIES
                            val art = metadata.fetchPosterArt(fallbackRef.id.toString(), fallbackType, "pt-BR")
                            if (session.authorizedNow()) resolved = ocArt(art?.backdrop)
                        }
                    }
                }
            }
        }
    }
    if (!conventional && card.artworkReference == null) {
        val alternate = ocArt(if (portrait) card.backdrop else card.poster)
            ?.takeIf { it != ocArt(explicit) }
        val placeholder: @Composable () -> Unit = {
            if (!heroFit && session.authorizedNow()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            androidx.compose.ui.graphics.Brush.linearGradient(
                                listOf(Color(0xFF151F36), Color(0xFF0A1020), Color(0xFF070B19))
                            )
                        )
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .align(Alignment.TopCenter)
                            .background(
                                androidx.compose.ui.graphics.Brush.horizontalGradient(
                                    listOf(Color.Transparent, Color(0xFFD4AF37).copy(alpha = 0.72f), Color.Transparent)
                                )
                            )
                    )
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OcEditorialMark(Modifier.size(22.dp))
                        Text(
                            text = card.title,
                            color = Color(0xFFF3E5AB),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                }
            }
        }
        OcCacheOnlyArtwork(explicit.takeIf { session.authorizedNow() }, modifier,
            scale = ContentScale.Crop,
            alignment = if (heroFit) heroAlignment else Alignment.Center, fallback = {
            if (alternate != null && session.authorizedNow()) OcCacheOnlyArtwork(
                alternate, Modifier.fillMaxSize(), fallback = placeholder)
            else placeholder()
        })
        return
    }
    val safe = if (session.authorizedNow()) ocArt(original ?: resolved ?: explicit.takeIf { preferMember && !explicitFailed }) else null
    // Only conventional work portraits use the existing collection poster preference.
    // Private editorial sessions, episode stills and all landscape artwork are unchanged.
    val profileId = session.profileId.toIntOrNull()
    val pattern = if (conventional && portrait && profileId != null && profileId > 0 &&
        session.authorizedNow() && (card.navigation != null || card.artworkReference != null)) {
        key(session.profileId, session.profileRevision, session.historyGeneration) {
            val flow = remember(entry, profileId) {
                entry.layoutPreferenceDataStore().observeCustomPosterPatternForProfile(
                    profileId, com.nuvio.tv.core.poster.CustomPosterScreen.COLLECTIONS)
            }
            flow.collectAsState(initial = "").value
        }
    } else ""
    val custom = remember(pattern, card.navigation, card.artworkReference) {
        val nav = card.navigation
        val ref = card.artworkReference
        val imdb = nav?.imdbId?.takeIf { it.matches(Regex("tt[0-9]+")) }
        val tmdb = ref?.id?.takeIf { it in 1..999_999_999 }
        val type = nav?.type ?: ref?.type
        val mediaId = imdb ?: tmdb?.let { "tmdb:$it" }
        if (pattern.isBlank() || mediaId == null || type !in setOf("movie", "series", "tv")) null
        else com.nuvio.tv.core.poster.CustomPosterUrlResolver.resolve(
            pattern, com.nuvio.tv.core.poster.CustomPosterUrlResolver.extractIds(mediaId).copy(
                tmdbId = tmdb?.toString()), if (type == "movie") "movie" else "series")
    }
    Box(modifier.background(if (heroFit) Color(0xFF070B19) else Color(0xFF121B33)), contentAlignment = Alignment.Center) {
        if (!heroFit && session.authorizedNow()) Text(card.title, color = Color(0xFFF3E5AB),
            style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(12.dp), maxLines = 3)
        val imageUrl = if (session.authorizedNow()) custom ?: safe else null
        if (imageUrl != null) {
            val request = remember(context, imageUrl, safe) {
                val builder = ImageRequest.Builder(context).data(imageUrl)
                if (safe != null && safe != imageUrl) builder.memoryCacheKeyExtras(mapOf(
                    com.nuvio.tv.core.image.CustomPosterFallbackInterceptor.FALLBACK_URL_KEY to safe))
                builder.build()
            }
            AsyncImage(model=request, contentDescription=null, modifier=Modifier.fillMaxSize(),
                contentScale=ContentScale.Crop,
                alignment=if (heroFit) heroAlignment else Alignment.Center,
                onError = {
                    // Existing TMDB recovery gets one opportunity after the supplied art fails.
                    if (conventional && session.authorizedNow() && explicit != null && safe == explicit)
                        explicitFailed = true
                })
        }
    }
}

@Composable
internal fun ocResolvedMediaLabel(card: OcCardModel): Pair<String, String?> {
    val session = LocalOcProtectedSession.current ?: return card.title to card.year
    val reference = card.artworkReference
    val nav = card.navigation
    val conventional = session.resolveArtworkRepresentative != null
    if (session.loadJourney == null || (reference == null && !conventional) || nav == null || !session.authorizedNow())
        return card.title to card.year
    val context = LocalContext.current.applicationContext
    val entry = remember(context) {
        EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java)
    }
    val metadata = remember(entry) { entry.tmdbMetadataService() }
    val configured by com.nuvio.tv.core.tmdb.TmdbApiKey.configured.collectAsState()
    var label by remember(card.id, reference, nav, session, configured) { mutableStateOf(card.title to card.year) }
    LaunchedEffect(card.id, reference, nav, session, configured) {
        if (!configured || !session.authorizedNow()) return@LaunchedEffect
        val resolvedReference = ocResolveArtworkIdentity(card, entry.tmdbService(), conventional) ?: return@LaunchedEffect
        if (!session.authorizedNow()) return@LaunchedEffect
        val type = if (resolvedReference.type == "movie") com.nuvio.tv.domain.model.ContentType.MOVIE
            else com.nuvio.tv.domain.model.ContentType.SERIES
        val art = metadata.fetchPosterArt(resolvedReference.id.toString(), type, "pt-BR")
        val season = nav.season
        val episode = nav.episode
        val exact = if (season != null && episode != null)
            metadata.fetchEpisodeEnrichment(resolvedReference.id.toString(), listOf(season), "pt-BR")[season to episode] else null
        val title = if (episode != null) exact?.title ?: card.title else art?.title ?: card.title
        val year = if (episode != null) exact?.airDate?.take(4)?.takeIf { it.matches(Regex("[0-9]{4}")) }
            else art?.releaseYear
        if (session.authorizedNow()) label = title to (year ?: card.year)
    }
    return if (session.authorizedNow()) label else card.title to card.year
}

// The legacy public artwork cache is read-only. No network fetch, credentials, or private catalog writes.
@Composable
private fun OcCacheOnlyArtwork(url: String?, modifier: Modifier, scale: ContentScale = ContentScale.Crop,
    fallback: @Composable () -> Unit = {}, alignment: Alignment = Alignment.Center) {
    val safe = ocArt(url)
    val context = LocalContext.current
    var loaded by remember(safe) { mutableStateOf(false) }
    val request = remember(safe,context) {
        safe?.let {
            ImageRequest.Builder(context).data(it).diskCacheKey(it)
                .diskCachePolicy(CachePolicy.READ_ONLY).memoryCachePolicy(CachePolicy.READ_ONLY)
                .networkCachePolicy(CachePolicy.DISABLED).build()
        }
    }
    Box(modifier.background(Color(0xFF121B33)),contentAlignment=Alignment.CenterStart) {
        if (request != null) AsyncImage(model=request,contentDescription=null,modifier=Modifier.fillMaxSize(),
            contentScale=scale,alignment=alignment,onSuccess={loaded=true},onError={loaded=false})
        if (!loaded) fallback()
    }
}
