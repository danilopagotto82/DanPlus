package com.nuvio.tv.ui.screens.collection

import com.nuvio.tv.ui.screens.search.DiscoverDropdownPicker
import com.nuvio.tv.ui.screens.search.DiscoverOption
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.domain.model.CollectionWatchedFilter
import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.dpadRepeatThrottle
import com.nuvio.tv.ui.util.dpadVerticalFastScroll
import com.nuvio.tv.ui.util.localizedContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.withFrameNanos
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Card
import androidx.tv.material3.Border
import androidx.tv.material3.Icon
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.domain.model.FolderViewMode
import com.nuvio.tv.domain.model.CollectionLoadedOrder
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.ui.components.CatalogRowSection
import com.nuvio.tv.ui.components.ContentCard
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.R
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.ui.components.PosterCardDefaults
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.components.rememberPosterCardStyle
import com.nuvio.tv.ui.components.LocalCardDepthStyle
import com.nuvio.tv.ui.components.LocalLandscapePosterMode
import com.nuvio.tv.ui.components.nuvioCardDepth
import com.nuvio.tv.domain.model.CardDepthSurface
import com.nuvio.tv.ui.screens.home.ClassicFocusArtwork
import com.nuvio.tv.ui.screens.home.ClassicFocusGradientBackdrop
import com.nuvio.tv.ui.screens.home.ClassicHomeContent
import com.nuvio.tv.ui.screens.home.toClassicFocusArtwork
import com.nuvio.tv.ui.screens.home.ContinueWatchingItem
import com.nuvio.tv.ui.screens.home.GridHomeContent
import com.nuvio.tv.ui.screens.home.HeroBackdropState
import com.nuvio.tv.ui.screens.home.HomeScreenFocusState
import com.nuvio.tv.ui.screens.home.key
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.screens.home.ModernHomeContent
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun FolderDetailScreen(
    viewModel: FolderDetailViewModel = hiltViewModel(),
    onNavigateToDetail: (String, String, String) -> Unit,
    onBack: () -> Unit,
    onWatch: (MetaPreview, String) -> Unit,
    locateRequest: PersonalCollectionLocation? = null,
    onLocateDismiss: () -> Unit = {},
    onNavigateToTheme: (String) -> Unit = {}
) {
    val rawState by viewModel.uiState.collectAsStateWithLifecycle()
    val displayTabs = remember(
        rawState.tabs, rawState.displayWatchFilter, rawState.contentCardFormat, rawState.personalOwner, rawState.watchedFilterEnabled,
        rawState.globalWatchedFilter, rawState.personalCollectionFilter, rawState.personalFolderFilter,
        rawState.movieWatchedStatus, rawState.personalIncompleteKeys, rawState.personalAliases, rawState.folder, rawState.vitrineFacets
    ) {
        rawState.watchedDisplayTabs().map { tab ->
            val row = tab.catalogRow ?: return@map tab
            val displayRow = row.forCollectionFormat(rawState.contentCardFormat)
            if (displayRow === row) tab else tab.copy(catalogRow = displayRow)
        }
    }
    val uiState = if (rawState.watchedFilterEnabled || rawState.personalOwner != null ||
        rawState.contentCardFormat == com.nuvio.tv.domain.model.CollectionCardFormat.PORTRAIT)
        rawState.copy(tabs = displayTabs) else rawState
    val rowsFocusState by viewModel.rowsFocusState.collectAsStateWithLifecycle()
    val followLayoutFocusState by viewModel.followLayoutFocusState.collectAsStateWithLifecycle()
    val tabFocusStates by viewModel.tabFocusStates.collectAsStateWithLifecycle()
    val folder = uiState.folder
    LifecycleResumeEffect(viewModel) {
        onPauseOrDispose { viewModel.cancelTrailerPreview() }
    }

    LaunchedEffect(locateRequest,uiState.isLoading,uiState.personalOwner,folder) {
        if (locateRequest != null && !uiState.isLoading && (folder == null || !viewModel.locationCurrent(locateRequest)))
            onLocateDismiss()
    }
    if (uiState.isLoading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            LoadingIndicator()
        }
        return
    }

    if (folder == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.folder_detail_not_found), color = NuvioTheme.colors.TextSecondary)
        }
        return
    }

    if (folder.sources.any { it is com.nuvio.tv.domain.model.ScoutThemeCollectionSource }) {
        val focus = remember(folder.id) { FocusRequester() }
        val target = viewModel.themeReferenceTarget()
        val referenceScope = rememberCoroutineScope()
        var referenceBusy by remember(folder.id,target) { mutableStateOf(false) }
        var referenceUnavailable by remember(folder.id,target) { mutableStateOf(false) }
        Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.Center) {
            Text(folder.title,style=MaterialTheme.typography.titleLarge)
            if (target != null) {
                com.nuvio.tv.ui.scout.ScoutPageButton(
                    label=stringResource(R.string.danplus_theme_reference_open),
                    onClick={
                        if (!referenceBusy) {
                            referenceBusy = true
                            referenceUnavailable = false
                            referenceScope.launch {
                                try {
                                    val confirmed = viewModel.confirmThemeReferenceTarget(target)
                                    if (confirmed == null) referenceUnavailable = true
                                    else onNavigateToTheme(confirmed)
                                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                catch (_: Exception) { referenceUnavailable = true }
                                finally { referenceBusy = false }
                            }
                        }
                    },
                    modifier=Modifier.focusRequester(focus))
                LaunchedEffect(target) { runCatching { focus.requestFocus() } }
                if (referenceBusy) LoadingIndicator()
                if (referenceUnavailable) Text(stringResource(R.string.danplus_theme_reference_unavailable),
                    color=NuvioTheme.colors.TextSecondary)
            } else Text(stringResource(R.string.danplus_theme_reference_unavailable),color=NuvioTheme.colors.TextSecondary)
        }
        return
    }

    val themeScope = rememberCoroutineScope()
    var themePicker by remember(folder.id) { mutableStateOf<com.nuvio.tv.data.local.CollectionEditorSession?>(null) }
    var themeBusy by remember(folder.id) { mutableStateOf(false) }
    var themeFailed by remember(folder.id) { mutableStateOf(false) }
    var themeSaved by remember(folder.id) { mutableStateOf(false) }
    themePicker?.let { session ->
        ThemeReferencePicker(session,viewModel.scoutSliceId.orEmpty(),themeBusy,themeFailed,
            onDismiss={themePicker=null;themeFailed=false},
            onChoose={id,name ->
                if (!themeBusy && themePicker === session) {
                    themeBusy=true;themeFailed=false
                    themeScope.launch {
                        try {
                            viewModel.addThemeReference(session,id,name) { themePicker === session }
                            themePicker=null;themeSaved=true
                        } catch (cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_:Exception) { themeFailed=true }
                        finally { themeBusy=false }
                    }
                }
            })
    }

    if (locateRequest != null && viewModel.locationCurrent(locateRequest)) {
        CollectionLocateDialog(rawState,uiState,locateRequest,onLocateDismiss) { item, origin, reveal ->
            if (viewModel.locationCurrent(locateRequest) &&
                (!reveal || viewModel.watchedFilterRevealCurrent(locateRequest,item,origin))) {
                onLocateDismiss()
                onNavigateToDetail(item.id,item.apiType,origin)
            }
        }
    }
    var collectionSearchOpen by remember(folder.id, uiState.personalOwner) { mutableStateOf(false) }
    var searchText by remember(folder.id, uiState.personalOwner) { mutableStateOf("") }
    val searchAnchor = remember(folder.id) { FocusRequester() }
    var returnToSearch by remember(folder.id) { mutableStateOf(false) }
    LaunchedEffect(collectionSearchOpen, returnToSearch) {
        if (!collectionSearchOpen && returnToSearch) {
            searchAnchor.requestFocusAfterFrames()
            returnToSearch = false
        }
    }
    if (collectionSearchOpen && uiState.watchedFilterEnabled) {
        CollectionLocalSearchDialog(uiState, rawState.tabs, searchText, { searchText = it },
            onLoadPage = { index, expected ->
                uiState.personalOwner?.let { viewModel.requestCollectionSearchPage(it,expected,index) } == true
            }, onDismiss = { returnToSearch = true; searchText = ""; collectionSearchOpen = false },
            onOpen = { item, origin ->
                onNavigateToDetail(item.id,item.apiType,origin)
            })
    }
    val isItemWatched: (MetaPreview) -> Boolean = remember(uiState.movieWatchedStatus) {
        { item -> uiState.movieWatchedStatus[com.nuvio.tv.ui.screens.home.homeItemStatusKey(item.id, item.apiType)] == true }
    }

    // Kept as State: reading the values here would recompose the whole folder screen on every
    // enrichment update.
    val enrichingItemId = viewModel.enrichingItemId.collectAsStateWithLifecycle()
    val enrichedPreviews = viewModel.enrichedPreviews.collectAsStateWithLifecycle()
    val failedEnrichmentIds = viewModel.failedEnrichmentIds.collectAsStateWithLifecycle()
    val previewCredits = viewModel.previewCredits.collectAsStateWithLifecycle()
    val trailerPreviewUrls by viewModel.trailerPreviewUrls.collectAsStateWithLifecycle()
    val trailerPreviewAudioUrls by viewModel.trailerPreviewAudioUrls.collectAsStateWithLifecycle()
    val scrollToTopTrigger by viewModel.scrollToTopTrigger.collectAsStateWithLifecycle()

    CompositionLocalProvider(
        LocalLandscapePosterMode provides uiState.contentCardFormat.resolveLandscape(LocalLandscapePosterMode.current)
    ) {
        if (uiState.viewMode == FolderViewMode.FOLLOW_LAYOUT) {
            Column(Modifier.fillMaxSize()) {
                FolderHeader(
                    folder, uiState.collectionTitle,
                    Modifier.padding(horizontal = NuvioTheme.spacing.xxxl, vertical = NuvioTheme.spacing.sm)
                )
                if (uiState.watchedFilterEnabled) {
                    PersonalFolderFilterControls(uiState, searchAnchor, viewModel::setDisplayFilter, viewModel::loadMoreItems, rawState, viewModel::setVitrineFacets) { collectionSearchOpen = true }
                }
                Box(Modifier.weight(1f)) {
                    FollowLayoutContent(
                        uiState = uiState,
                        focusState = followLayoutFocusState,
                        enrichingItemId = enrichingItemId,
                        enrichedPreviews = enrichedPreviews,
                        failedEnrichmentIds = failedEnrichmentIds,
                        previewCredits = previewCredits,
                        onNavigateToDetail = onNavigateToDetail,
                        onLoadMoreCatalog = viewModel::loadMoreForCatalog,
                        onSelectTab = viewModel::selectTab,
                        onLoadMoreForSelectedTab = { viewModel.loadMoreItems(viewModel.uiState.value.selectedTabIndex) },
                        onSaveFocusState = { vi, vo, rk, ikm, m, ma, ri, ii ->
                            viewModel.saveFollowLayoutFocusState(vi, vo, rk, ikm, m, ma, ri, ii)
                        },
                        onItemFocus = viewModel::onItemFocused,
                        onPreloadAdjacentItem = viewModel::preloadAdjacentItem,
                        onCatalogItemLongPress = { item, addonBaseUrl ->
                            viewModel.showPosterOptions(item, addonBaseUrl)
                        },
                        trailerPreviewUrls = trailerPreviewUrls,
                        trailerPreviewAudioUrls = trailerPreviewAudioUrls,
                        onRequestTrailerPreview = viewModel::requestTrailerPreview,
                        onFocusedRowKeyChanged = viewModel::onFocusedRowChanged,
                        scrollToTopTrigger = scrollToTopTrigger
                    )
                }
            }
        } else {
            val showcaseMode = uiState.viewMode.usesShowcase
            val showcaseActionFocus = remember(folder.id) { FocusRequester() }
            var showcaseReturnFocus by remember(folder.id) { mutableStateOf<FocusRequester?>(null) }
            var showcaseRowsFocused by remember(folder.id) { mutableStateOf(false) }
            var upHeld by remember(folder.id) { mutableStateOf(false) }
            var upJumped by remember(folder.id) { mutableStateOf(false) }
            val focusManager = LocalFocusManager.current
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = NuvioTheme.spacing.xl)
                    .onPreviewKeyEvent { event ->
                        if (!showcaseMode || event.key != Key.DirectionUp) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyDown && (showcaseRowsFocused || upHeld)) {
                            if (!upHeld) { upHeld = true; upJumped = false }
                            if (!upJumped && event.nativeKeyEvent.eventTime - event.nativeKeyEvent.downTime >= 400L) {
                                upJumped = runCatching { showcaseActionFocus.requestFocus() }.getOrDefault(false)
                            }
                            true
                        } else if (event.type == KeyEventType.KeyUp && upHeld) {
                            upHeld = false
                            if (!upJumped && showcaseRowsFocused) focusManager.moveFocus(FocusDirection.Up)
                            upJumped = false
                            true
                        } else false
                    }
            ) {
                if (uiState.watchedFilterEnabled) PersonalFolderFilterControls(uiState, searchAnchor, viewModel::setDisplayFilter, facetSource = rawState, onFacets = viewModel::setVitrineFacets) { collectionSearchOpen = true }
                when (uiState.viewMode) {
                    FolderViewMode.TABBED_GRID, FolderViewMode.PREVIEW_GRID -> TabbedGridContent(
                        scoutAction = viewModel.scoutSliceSaved?.let { saved ->
                            {
                                val isSaved by saved.collectAsStateWithLifecycle(false)
                                com.nuvio.tv.ui.scout.ScoutPageButton(
                                    label = stringResource(if (isSaved) R.string.scout_saved_row else R.string.scout_save_row),
                                    onClick = viewModel::toggleScoutSlice
                                )
                                remember(viewModel,folder.id) { viewModel.themeMosaicMembership }?.let { membership ->
                                    val membershipState = membership.collectAsStateWithLifecycle<Boolean?>(initialValue = null)
                                    val included = membershipState.value ?: return@let
                                    com.nuvio.tv.ui.scout.ScoutPageButton(
                                        label=stringResource(if(included) R.string.danplus_theme_mosaic_remove else R.string.danplus_theme_mosaic_add),
                                        onClick={
                                            if (!themeBusy) {
                                                themeBusy=true;themeFailed=false;themeSaved=false
                                                themeScope.launch {
                                                    try { viewModel.changeThemeMosaic(included);themeSaved=true }
                                                    catch (cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
                                                    catch (_:Exception) { themeFailed=true }
                                                    finally { themeBusy=false }
                                                }
                                            }
                                        })
                                }
                                if (viewModel.canCreateThemeReference()) {
                                    com.nuvio.tv.ui.scout.ScoutPageButton(
                                        label=stringResource(R.string.danplus_theme_reference_add),
                                        onClick={
                                            if (!themeBusy) {
                                                themeBusy=true;themeFailed=false;themeSaved=false
                                                themeScope.launch {
                                                    try { themePicker=viewModel.openThemeReferencePicker() }
                                                    catch (cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
                                                    catch (_:Exception) { themeFailed=true }
                                                    finally { themeBusy=false }
                                                }
                                            }
                                        })
                                }
                                if (themeFailed && themePicker == null) Text(stringResource(R.string.danplus_personal_failed))
                                if (themeSaved) Text(stringResource(R.string.danplus_theme_reference_saved))
                            }
                        },
                        scoutFilters = if (viewModel.scoutSliceId == null) null else {
                            {
                                val visible by viewModel.scoutThemeVisibility.collectAsStateWithLifecycle()
                                visible?.let { current ->
                                    val selected = uiState.displayWatchFilter ?: current.themeFilter ?: current.inheritedThemeFilter
                                        ?: if (current.showWatched) CollectionWatchedFilter.ALL else CollectionWatchedFilter.UNWATCHED
                                    Row(Modifier.padding(horizontal = NuvioTheme.spacing.xxxl),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        FolderPicker(stringResource(R.string.library_filter_type), uiState.displayKind, listOf(
                                            DiscoverOption(stringResource(R.string.library_type_all), "all"),
                                            DiscoverOption(stringResource(R.string.danplus_search_movies), "movie"),
                                            DiscoverOption(stringResource(R.string.danplus_search_series), "series")
                                        )) { viewModel.setDisplayFilter(selected, it) }
                                        WatchPicker(selected) { viewModel.setDisplayFilter(it, uiState.displayKind) }
                                        if (selected == CollectionWatchedFilter.UNWATCHED) {
                                            Text(stringResource(R.string.dp401_unknown), color = NuvioTheme.colors.TextSecondary)
                                        }
                                    }
                                }
                            }
                        },
                        uiState = uiState,
                        folder = folder,
                        tabFocusState = tabFocusStates[uiState.selectedTabIndex] ?: FolderDetailGridFocusState(),
                        onSelectTab = viewModel::selectTab,
                        onNavigateToDetail = onNavigateToDetail,
                        onPreviewFocus = viewModel::onPreviewFocus,
                        previewCredits = previewCredits,
                        isItemWatched = isItemWatched,
                        onLoadMore = { viewModel.loadMoreItems(uiState.selectedTabIndex) },
                        onSaveFocusState = { verticalIndex, verticalOffset, focusedItemKey ->
                            viewModel.saveTabFocusState(
                                tabIndex = uiState.selectedTabIndex,
                                verticalScrollIndex = verticalIndex,
                                verticalScrollOffset = verticalOffset,
                                focusedItemKey = focusedItemKey
                            )
                        },
                        onItemLongPress = { item, addonBaseUrl ->
                            viewModel.showPosterOptions(item, addonBaseUrl)
                        }
                    )
                    FolderViewMode.ROWS, FolderViewMode.SHOWCASE, FolderViewMode.SIGNATURE -> {
                        FolderHeader(
                            folder, uiState.collectionTitle,
                            Modifier.padding(horizontal = NuvioTheme.spacing.xxxl, vertical = NuvioTheme.spacing.sm)
                        )
                        val showcase = uiState.viewMode.usesShowcase
                        val signature = uiState.viewMode == FolderViewMode.SIGNATURE
                        var focusedShowcaseItem by remember(folder.id) { mutableStateOf<Pair<MetaPreview, String>?>(null) }
                        val firstShowcaseItem = remember(uiState.tabs) {
                            uiState.tabs.asSequence().filterNot { it.isAllTab }.mapNotNull { tab ->
                                val row = tab.catalogRow ?: return@mapNotNull null
                                row.items.firstOrNull()?.let { it to (it.sourceAddonBaseUrl ?: row.addonBaseUrl) }
                            }.firstOrNull()
                        }
                        if (showcase) {
                            val visibleFocus = focusedShowcaseItem?.takeIf { (selected, addon) ->
                                !uiState.watchedFilterEnabled || uiState.tabs.any { tab ->
                                    !tab.isAllTab && tab.catalogRow?.let { row ->
                                        row.items.any { it.id == selected.id && it.apiType == selected.apiType &&
                                            (it.sourceAddonBaseUrl ?: row.addonBaseUrl) == addon }
                                    } == true
                                }
                            }
                            (visibleFocus ?: firstShowcaseItem)?.let { (item, addon) ->
                                FolderShowcase(
                                    item = item,
                                    addon = addon,
                                    actionFocus = showcaseActionFocus,
                                    returnFocus = showcaseReturnFocus,
                                    signatureTitle = uiState.collectionTitle.ifBlank { folder.title }.takeIf { signature },
                                    signatureDescription = uiState.signatureDescription?.takeIf { signature },
                                    signatureBackdrop = if (signature) com.nuvio.tv.domain.model.SignatureArtworkPolicy.fixedBackdrop(
                                        uiState.signatureDynamicHero,
                                        folder.heroBackdropUrl, uiState.collectionBackdrop
                                    ) else null,
                                    signatureLogo = uiState.signatureLogoUrl?.takeIf { signature }
                                        ?: folder.titleLogoUrl?.takeIf { signature && (uiState.collectionTitle.isBlank() || uiState.collectionTitle == folder.title) },
                                    onWatch = onWatch,
                                    onOpen = { selected, source ->
                                        HeroBackdropState.update(selected.backdropUrl)
                                        onNavigateToDetail(selected.id, selected.apiType, source)
                                    }
                                )
                            }
                        }
                        RowsContent(
                            uiState = uiState,
                            focusState = rowsFocusState,
                            onNavigateToDetail = onNavigateToDetail,
                            isItemWatched = isItemWatched,
                            onLoadMoreCatalog = viewModel::loadMoreForCatalog,
                            onSaveFocusState = { vi, vo, rk, ikm, m, ma, ri, ii ->
                                viewModel.saveRowsFocusState(vi, vo, rk, ikm, m, ma, ri, ii)
                            },
                            modifier = if (showcase) Modifier.onFocusChanged { showcaseRowsFocused = it.hasFocus } else Modifier,
                            onShowcaseReturnTarget = if (showcase) { target -> showcaseReturnFocus = target } else null,
                            onItemFocus = if (showcase) { _ -> } else viewModel::onItemFocused,
                            onShowcaseFocus = if (showcase) {
                                { item, source -> focusedShowcaseItem = item to source }
                            } else null,
                            onItemLongPress = { item, addonBaseUrl ->
                                viewModel.showPosterOptions(item, addonBaseUrl)
                            }
                        )
                    }
                    FolderViewMode.FOLLOW_LAYOUT -> {} // handled above
                }
            }
        }

    }
    val posterOptionsState by viewModel.posterOptions.state.collectAsStateWithLifecycle()
    com.nuvio.tv.ui.components.posteroptions.PosterOptionsHost(
        state = posterOptionsState,
        controller = viewModel.posterOptions,
        onNavigateToDetail = { id, type, addonBaseUrl ->
            onNavigateToDetail(id, type, addonBaseUrl)
        }
    )
}

@Composable
private fun FolderHeader(
    folder: com.nuvio.tv.domain.model.CollectionFolder,
    collectionTitle: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
    ) {
        if (!folder.coverImageUrl.isNullOrBlank()) {
            val iconWidth: androidx.compose.ui.unit.Dp
            val iconHeight: androidx.compose.ui.unit.Dp
            when (folder.tileShape) {
                com.nuvio.tv.domain.model.PosterShape.POSTER -> { iconWidth = NuvioTheme.spacing.xxl; iconHeight = NuvioTheme.spacing.xxxl }
                com.nuvio.tv.domain.model.PosterShape.LANDSCAPE -> { iconWidth = 64.dp; iconHeight = 36.dp }
                com.nuvio.tv.domain.model.PosterShape.SQUARE -> { iconWidth = NuvioTheme.spacing.xxxl; iconHeight = NuvioTheme.spacing.xxxl }
            }
            AsyncImage(
                model = folder.coverImageUrl,
                contentDescription = null,
                modifier = Modifier
                    .width(iconWidth)
                    .height(iconHeight)
                    .clip(RoundedCornerShape(NuvioTheme.radii.sm)),
                contentScale = ContentScale.Fit
            )
        } else if (!folder.coverEmoji.isNullOrBlank()) {
            Text(
                text = folder.coverEmoji,
                style = MaterialTheme.typography.headlineLarge
            )
        }
        Column {
            if (collectionTitle.isNotBlank() && !collectionTitle.equals(folder.title, ignoreCase = true)) {
                Text(
                    text = collectionTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = NuvioTheme.colors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = folder.title,
                style = MaterialTheme.typography.headlineMedium.copy(
                    textDirection = folder.title.contentTextDirection()
                ),
                color = NuvioTheme.colors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun TabbedGridContent(
    uiState: FolderDetailUiState,
    folder: com.nuvio.tv.domain.model.CollectionFolder,
    tabFocusState: FolderDetailGridFocusState,
    onSelectTab: (Int) -> Unit,
    onNavigateToDetail: (String, String, String) -> Unit,
    onSaveFocusState: (Int, Int, String?) -> Unit,
    onLoadMore: () -> Unit = {},
    isItemWatched: (MetaPreview) -> Boolean = { false },
    onItemLongPress: (MetaPreview, String) -> Unit = { _, _ -> },
    scoutAction: (@Composable () -> Unit)? = null,
    scoutFilters: (@Composable () -> Unit)? = null,
    previewCredits: State<Map<Pair<String, String>, FolderPreviewCredits>>,
    onPreviewFocus: (MetaPreview?) -> Unit = {}
) {
    val tabFocusRequesters = remember(uiState.tabs.size) { uiState.tabs.indices.map { FocusRequester() } }
    var gridHasFocus by remember { mutableStateOf(false) }
    var gridScrollToTopTrigger by remember { mutableIntStateOf(0) }

    // Grid Back: focus on grid -> move focus to active tab (grid stays scrolled).
    BackHandler(enabled = gridHasFocus && uiState.tabs.size > 1) {
        tabFocusRequesters.getOrNull(uiState.selectedTabIndex)?.let { runCatching { it.requestFocus() } }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl, top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
    ) {
        FolderHeader(folder, uiState.collectionTitle, Modifier.widthIn(max = 300.dp).weight(1f, fill = false))
        scoutAction?.invoke()

        if (uiState.tabs.size > 1) {
            TabRow(
                selectedTabIndex = uiState.selectedTabIndex,
                modifier = Modifier
                    .weight(1f)
                    .focusRestorer {
                        tabFocusRequesters.getOrNull(uiState.selectedTabIndex) ?: FocusRequester.Default
                    }
            ) {
                uiState.tabs.forEachIndexed { index, tab ->
                    Tab(
                        selected = index == uiState.selectedTabIndex,
                        onFocus = { onSelectTab(index) },
                        onClick = {
                            onSelectTab(index)
                            gridScrollToTopTrigger++
                        },
                        modifier = if (index < tabFocusRequesters.size) {
                            Modifier.focusRequester(tabFocusRequesters[index])
                        } else Modifier
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = NuvioTheme.spacing.lg, vertical = NuvioTheme.spacing.sm),
                            horizontalAlignment = Alignment.Start
                        ) {
                            Text(
                                text = if (tab.isAllTab) stringResource(R.string.collections_tab_all) else tab.label,
                                style = MaterialTheme.typography.labelLarge
                            )
                            if (uiState.catalogTypeSuffixEnabled && tab.typeLabel.isNotBlank()) {
                                val localizedType = when {
                                    tab.isAllTab -> stringResource(R.string.collections_tab_combined)
                                    tab.rawType.lowercase() == "movie" -> stringResource(R.string.type_movie)
                                    tab.rawType.lowercase() == "series" -> stringResource(R.string.type_series)
                                    else -> tab.typeLabel
                                }
                                Text(
                                    text = localizedType,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NuvioTheme.colors.TextTertiary
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    scoutFilters?.invoke()
    val currentTab = uiState.tabs.getOrNull(uiState.selectedTabIndex)
    if (currentTab == null) return

    when {
        currentTab.isLoading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
        }
        currentTab.error != null -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = currentTab.error,
                    color = NuvioTheme.colors.TextSecondary
                )
            }
        }
        (scoutAction != null || uiState.watchedFilterEnabled) &&
            currentTab.catalogRow?.let { it.items.isEmpty() && it.hasMore } == true -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (currentTab.catalogRow?.isLoading == true) {
                    LoadingIndicator()
                } else {
                    com.nuvio.tv.ui.scout.ScoutPageButton(
                        label = stringResource(R.string.action_load_more),
                        onClick = onLoadMore
                    )
                }
            }
        }
        currentTab.catalogRow != null -> {
            val items = currentTab.catalogRow.items
            val posterCardStyle = rememberPosterCardStyle(uiState.posterCardWidthDp, uiState.posterCardCornerRadiusDp)
            val itemFocusRequesters = remember(uiState.selectedTabIndex) { mutableMapOf<String, FocusRequester>() }
            val previewGrid = uiState.viewMode == FolderViewMode.PREVIEW_GRID
            var focusedPreviewKey by remember(uiState.selectedTabIndex) { mutableStateOf<Pair<String, String>?>(null) }
            var lastFocusedItemKey by remember(
                uiState.selectedTabIndex,
                tabFocusState.focusedItemKey
            ) {
                mutableStateOf(tabFocusState.focusedItemKey)
            }
            val gridState = rememberLazyGridState(
                initialFirstVisibleItemIndex = tabFocusState.verticalScrollIndex,
                initialFirstVisibleItemScrollOffset = tabFocusState.verticalScrollOffset
            )

            // Scroll grid to top when OK is pressed on a tab or tab changes
            LaunchedEffect(gridScrollToTopTrigger, uiState.selectedTabIndex) {
                if (gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0) {
                    gridState.scrollToItem(0, 0)
                }
            }

            DisposableEffect(Unit) {
                onDispose {
                    onSaveFocusState(
                        gridState.firstVisibleItemIndex,
                        gridState.firstVisibleItemScrollOffset,
                        lastFocusedItemKey
                    )
                }
            }

            LaunchedEffect(tabFocusState.verticalScrollIndex, tabFocusState.verticalScrollOffset) {
                val targetIndex = tabFocusState.verticalScrollIndex
                val targetOffset = tabFocusState.verticalScrollOffset
                if (gridState.firstVisibleItemIndex == targetIndex &&
                    gridState.firstVisibleItemScrollOffset == targetOffset
                ) {
                    return@LaunchedEffect
                }
                if (targetIndex > 0 || targetOffset > 0) {
                    gridState.scrollToItem(targetIndex, targetOffset)
                }
            }

            LaunchedEffect(items, tabFocusState.hasSavedFocus, tabFocusState.focusedItemKey) {
                val targetKey = tabFocusState.focusedItemKey ?: return@LaunchedEffect
                if (!tabFocusState.hasSavedFocus) return@LaunchedEffect
                val requester = itemFocusRequesters[targetKey] ?: return@LaunchedEffect
                repeat(2) { withFrameNanos { } }
                if (runCatching { requester.requestFocus() }.getOrDefault(false)) {
                    lastFocusedItemKey = targetKey
                }
            }

            val catalogRow = currentTab.catalogRow
            LaunchedEffect(gridState, items.size, catalogRow.isLoading, catalogRow.hasMore) {
                snapshotFlow {
                    val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                    val total = gridState.layoutInfo.totalItemsCount
                    lastVisible to total
                }
                    .distinctUntilChanged()
                    .collect { (lastVisible, total) ->
                        if (total > 0 && lastVisible >= total - 10) {
                            if (catalogRow.hasMore && !catalogRow.isLoading) {
                                onLoadMore()
                            }
                        }
                    }
            }

            val globalLandscape = LocalLandscapePosterMode.current
            Row(Modifier.fillMaxSize()) {
                if (previewGrid) {
                    val preview = remember(items, focusedPreviewKey) {
                        focusedPreviewKey?.let { key -> items.firstOrNull { it.apiType == key.first && it.id == key.second } }
                            ?: items.firstOrNull()
                    }
                    val focusedPreview = preview?.takeIf { gridHasFocus && focusedPreviewKey != null }
                    val onFocus by androidx.compose.runtime.rememberUpdatedState(onPreviewFocus)
                    LaunchedEffect(focusedPreview?.id, focusedPreview?.apiType) { onFocus(focusedPreview) }
                    DisposableEffect(Unit) {
                        onDispose { onFocus(null) }
                    }
                    FolderSidePreview(
                        item = preview,
                        credits = preview?.let { previewCredits.value[it.apiType to it.id] },
                        modifier = Modifier.fillMaxHeight().fillMaxWidth(.29f)
                            .padding(start = NuvioTheme.spacing.xxxl, top = NuvioTheme.spacing.lg, bottom = NuvioTheme.spacing.lg)
                    )
                }
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(minSize = if (globalLandscape) posterCardStyle.height else posterCardStyle.width),
                    modifier = Modifier
                        .weight(1f).fillMaxHeight()
                        .onFocusChanged { gridHasFocus = it.hasFocus }
                        .focusRestorer {
                            lastFocusedItemKey?.let { itemFocusRequesters[it] } ?: FocusRequester.Default
                        }
                        .dpadRepeatThrottle(),
                    contentPadding = PaddingValues(
                        start = NuvioTheme.spacing.xxxl,
                        end = NuvioTheme.spacing.xxxl,
                        top = NuvioTheme.spacing.lg,
                        bottom = NuvioTheme.spacing.xxxl
                    ),
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
                ) {
                    itemsIndexed(
                        items = items,
                        key = { index, item -> "${item.id}_$index" }
                    ) { index, item ->
                        val itemKey = "${item.id}_$index"
                        val focusReq = itemFocusRequesters.getOrPut(itemKey) { FocusRequester() }
                        GridContentCard(
                            item = item,
                            posterCardStyle = posterCardStyle,
                            imageCrossfade = !previewGrid,
                            focusRequester = focusReq,
                            isWatched = isItemWatched(item),
                            showReleaseInfo = true,
                            onFocused = {
                                lastFocusedItemKey = itemKey
                                if (previewGrid) {
                                    focusedPreviewKey = item.apiType to item.id
                                }
                            },
                            onClick = {
                                HeroBackdropState.update(item.backdropUrl)
                                onNavigateToDetail(
                                    item.id,
                                    item.apiType,
                                    item.sourceAddonBaseUrl ?: catalogRow.addonBaseUrl
                                )
                            },
                            onLongPress = {
                                lastFocusedItemKey = itemKey
                                onItemLongPress(item, item.sourceAddonBaseUrl ?: catalogRow.addonBaseUrl)
                            }
                        )
                    }
                    if (catalogRow != null && catalogRow.isLoading) {
                        item(
                            key = "loading_more"
                        ) {
                            val cardShape = RoundedCornerShape(posterCardStyle.cornerRadius)
                            val cardDepthStyle = LocalCardDepthStyle.current
                            val globalLandscape = LocalLandscapePosterMode.current
                            val loadingCardHeight = if (globalLandscape) {
                                posterCardStyle.width / com.nuvio.tv.domain.model.PosterShape.LANDSCAPE.aspectRatio()
                            } else {
                                posterCardStyle.width * 1.5f
                            }
                            Column(
                                modifier = Modifier.width(posterCardStyle.width)
                            ) {
                                Card(
                                    onClick = {},
                                    modifier = Modifier
                                        .width(posterCardStyle.width)
                                        .height(loadingCardHeight)
                                        .clearAndSetSemantics {}
                                        .focusProperties { canFocus = false },
                                    shape = CardDefaults.shape(shape = cardShape),
                                    colors = CardDefaults.colors(
                                        containerColor = NuvioTheme.colors.BackgroundCard,
                                        focusedContainerColor = NuvioTheme.colors.BackgroundCard
                                    )
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(cardShape)
                                            .nuvioCardDepth(
                                                shape = cardShape,
                                                surface = CardDepthSurface.POSTERS,
                                                style = cardDepthStyle
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        LoadingIndicator()
                                    }
                                }
                                // Reserve space for title + release date to match ContentCard height
                                Spacer(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = NuvioTheme.spacing.sm)
                                        .height(
                                            MaterialTheme.typography.titleMedium.lineHeight.value.dp +
                                                MaterialTheme.typography.labelMedium.lineHeight.value.dp
                                        )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun RowsContent(
    uiState: FolderDetailUiState,
    focusState: HomeScreenFocusState,
    onNavigateToDetail: (String, String, String) -> Unit,
    onLoadMoreCatalog: (String, String, String) -> Unit = { _, _, _ -> },
    onSaveFocusState: (Int, Int, String?, Map<String, String>, Map<String, Int>, Map<String, String>, Int, Int) -> Unit,
    isItemWatched: (MetaPreview) -> Boolean = { false },
    onItemFocus: (MetaPreview) -> Unit = {},
    onItemLongPress: (MetaPreview, String) -> Unit = { _, _ -> },
    posterCardStyle: PosterCardStyle = PosterCardDefaults.Style,
    focusedPosterBackdropExpandEnabled: Boolean = false,
    focusedPosterBackdropExpandDelaySeconds: Int = 3,
    focusedPosterBackdropTrailerEnabled: Boolean = false,
    focusedPosterBackdropTrailerMuted: Boolean = true,
    trailerPreviewUrls: Map<String, String> = emptyMap(),
    trailerPreviewAudioUrls: Map<String, String> = emptyMap(),
    onShowcaseFocus: ((MetaPreview, String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    onShowcaseReturnTarget: ((FocusRequester) -> Unit)? = null
) {
    val sourceTabs = remember(uiState.tabs, uiState.watchedFilterEnabled) {
        uiState.tabs.filter { it.showInFolderRows(uiState.watchedFilterEnabled) }
    }
    
    // Nested prefetch: pre-compose cards in nested LazyRows to prevent frame spikes
    val nestedPrefetchStrategy = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 2) }
    
    val columnListState = rememberLazyListState(
        initialFirstVisibleItemIndex = focusState.verticalScrollIndex,
        initialFirstVisibleItemScrollOffset = focusState.verticalScrollOffset,
        prefetchStrategy = nestedPrefetchStrategy
    )
    val rowStates = remember { mutableMapOf<String, LazyListState>() }
    val rowFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val rowEntryFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val rowFocusedItemIndex = remember { mutableMapOf<String, Int>() }
    val focusedItemByRow = remember { mutableStateMapOf<String, Int>() }
    val currentFocusedRowKey = remember { mutableStateOf(focusState.focusedRowKey) }
    val folderScope = rememberCoroutineScope()

    // Improved Back: scroll to first item in row before exiting collection
    BackHandler(enabled = run {
        val rowKey = currentFocusedRowKey.value ?: return@run false
        val itemIndex = focusedItemByRow[rowKey] ?: rowFocusedItemIndex[rowKey] ?: 0
        itemIndex > 0
    }) {
        val rowKey = currentFocusedRowKey.value ?: return@BackHandler
        val listState = rowStates[rowKey]
        rowFocusedItemIndex[rowKey] = 0
        focusedItemByRow[rowKey] = 0
        folderScope.launch {
            listState?.scrollToItem(0, 0)
            rowFocusRequesters[rowKey]?.let { runCatching { it.requestFocus() } }
        }
    }

    // Keep a stable ref to the latest sourceTabs so DisposableEffect.onDispose
    // (which captures its closure only once) can read the most recent data.
    val currentSourceTabs by rememberUpdatedState(sourceTabs)

    DisposableEffect(Unit) {
        onDispose {
            val focusedRowKey = currentFocusedRowKey.value
            val itemKeys = mutableMapOf<String, String>()
            currentSourceTabs.forEach { tab ->
                val row = tab.catalogRow
                if (row != null) {
                    val rowKey = row.key()
                    val focusedIdx = rowFocusedItemIndex[rowKey] ?: 0
                    val itemId = row.items.getOrNull(focusedIdx)?.id ?: ""
                    itemKeys[rowKey] = itemId
                }
            }

            onSaveFocusState(
                columnListState.firstVisibleItemIndex,
                columnListState.firstVisibleItemScrollOffset,
                focusedRowKey,
                itemKeys,
                rowStates.mapValues { it.value.firstVisibleItemIndex },
                emptyMap(), // rows here are restored by index
                -1, // rowIndex
                rowFocusedItemIndex[focusedRowKey] ?: 0 // itemIndex — positional fallback
            )
        }
    }

    LaunchedEffect(focusState.hasSavedFocus) {
        if (focusState.hasSavedFocus && focusedItemByRow.isEmpty()) {
            val savedRowKey = focusState.focusedRowKey
            if (savedRowKey != null) {
                val savedItemKey = focusState.focusedItemKeyByRow[savedRowKey]
                sourceTabs.forEach { tab ->
                    val row = tab.catalogRow
                    if (row != null) {
                        val rowKey = row.key()
                        if (rowKey == savedRowKey) {
                            val itemIdx = if (savedItemKey != null) {
                                row.items.indexOfFirst { it.id == savedItemKey }.coerceAtLeast(0)
                            } else 0
                            focusedItemByRow[savedRowKey] = itemIdx
                            rowFocusedItemIndex[savedRowKey] = itemIdx
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(focusState.verticalScrollIndex, focusState.verticalScrollOffset) {
        val targetIndex = focusState.verticalScrollIndex
        val targetOffset = focusState.verticalScrollOffset
        if (columnListState.firstVisibleItemIndex == targetIndex &&
            columnListState.firstVisibleItemScrollOffset == targetOffset
        ) {
            return@LaunchedEffect
        }
        if (targetIndex > 0 || targetOffset > 0) {
            columnListState.scrollToItem(targetIndex, targetOffset)
        }
    }

    val loadMoreLabel = stringResource(R.string.action_load_more)

    LazyColumn(
        state = columnListState,
        modifier = modifier
            .fillMaxSize()
            .focusRestorer()
            .dpadVerticalFastScroll(
                scrollableState = columnListState,
                resolveVerticalLanding = { sign ->
                    // Pick the item at the leading edge and map to its FocusRequester
                    val layoutInfo = columnListState.layoutInfo
                    val visibleItems = layoutInfo.visibleItemsInfo
                    val lastIdx = layoutInfo.totalItemsCount - 1
                    val viewportEnd = layoutInfo.viewportEndOffset
                    val lastItemAtBottom = lastIdx >= 0 &&
                        visibleItems.lastOrNull { it.index == lastIdx }?.let {
                            it.offset + it.size <= viewportEnd
                        } == true
                    val upwardTopItem = if (sign < 0) {
                        visibleItems.firstOrNull()?.takeIf {
                            it.offset > -it.size / 2
                        }
                    } else null
                    val target = when {
                        lastItemAtBottom -> visibleItems.lastOrNull { it.index == lastIdx }
                        upwardTopItem != null -> upwardTopItem
                        else ->
                            visibleItems.firstOrNull { it.offset >= 0 }
                                ?: visibleItems.firstOrNull()
                    }
                    fun requesterForKey(k: String?): FocusRequester? = when {
                        k == null -> null
                        rowEntryFocusRequesters.containsKey(k) -> rowEntryFocusRequesters[k]
                        else -> {
                            val baseKey = k.substringBeforeLast('_')
                            rowEntryFocusRequesters[baseKey]
                        }
                    }
                    val requester = if (target == null) null
                    else requesterForKey(target.key as? String)
                        ?: visibleItems.firstNotNullOfOrNull { requesterForKey(it.key as? String) }

                    requester?.let { req ->
                        folderScope.launch {
                            repeat(6) {
                                val ok = runCatching { req.requestFocus(); true }
                                    .getOrDefault(false)
                                if (ok) return@launch
                                withFrameNanos { }
                            }
                        }
                    }
                    null
                },
            ),
        contentPadding = PaddingValues(top = NuvioTheme.spacing.lg, bottom = NuvioTheme.spacing.xxxl),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxl)
    ) {
        sourceTabs.forEachIndexed { index, tab ->
            // Compute rowKey early so we can use it as item key for focus restoration
            val catalogRow = tab.catalogRow
            val rowKey = if (catalogRow != null) {
                catalogRow.key()
            } else {
                "row_${index}_${tab.label}"
            }
            item(key = "${rowKey}_$index") {
                val folderContext = LocalContext.current
                val localizedTypeLabel = remember(tab.rawType, folderContext) {
                    localizedContentType(folderContext, tab.rawType)
                }
                val rowTitle = remember(tab.label, localizedTypeLabel, uiState.catalogTypeSuffixEnabled) {
                    if (uiState.catalogTypeSuffixEnabled && tab.label != tab.typeLabel && localizedTypeLabel.isNotEmpty()) {
                        "${tab.label} - $localizedTypeLabel"
                    } else {
                        tab.label
                    }
                }
                val globalLandscape = LocalLandscapePosterMode.current
                val containerHeight = if (globalLandscape) {
                    posterCardStyle.width / com.nuvio.tv.domain.model.PosterShape.LANDSCAPE.aspectRatio()
                } else {
                    posterCardStyle.height
                }
                when {
                    tab.isLoading -> {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = rowTitle,
                                style = MaterialTheme.typography.headlineSmall,
                                color = NuvioTheme.colors.TextPrimary,
                                modifier = Modifier.padding(start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl, bottom = NuvioTheme.spacing.md)
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(containerHeight),
                                contentAlignment = Alignment.Center
                            ) {
                                LoadingIndicator()
                            }
                        }
                    }
                    tab.error != null -> {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = rowTitle,
                                style = MaterialTheme.typography.headlineSmall,
                                color = NuvioTheme.colors.TextPrimary,
                                modifier = Modifier.padding(start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl, bottom = NuvioTheme.spacing.md)
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(containerHeight),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(text = tab.error, color = NuvioTheme.colors.TextSecondary)
                            }
                        }
                    }
                    catalogRow != null -> {
                        val listState = rowStates.getOrPut(rowKey) {
                            LazyListState(
                                firstVisibleItemIndex = focusState.catalogRowScrollStates[rowKey] ?: 0
                            )
                        }
                        val rowFocusRequester = rowFocusRequesters.getOrPut(rowKey) { FocusRequester() }
                        CatalogRowSection(
                            catalogRow = catalogRow,
                            onItemClick = onNavigateToDetail,
                            onItemLongPress = onItemLongPress,
                            posterCardStyle = posterCardStyle,
                            focusedPosterBackdropExpandEnabled = focusedPosterBackdropExpandEnabled,
                            focusedPosterBackdropExpandDelaySeconds = focusedPosterBackdropExpandDelaySeconds,
                            focusedPosterBackdropTrailerEnabled = focusedPosterBackdropTrailerEnabled,
                            focusedPosterBackdropTrailerMuted = focusedPosterBackdropTrailerMuted,
                            trailerPreviewUrls = trailerPreviewUrls,
                            trailerPreviewAudioUrls = trailerPreviewAudioUrls,
                            onSeeAll = {
                                onLoadMoreCatalog(
                                    catalogRow.catalogId,
                                    catalogRow.addonId,
                                    catalogRow.apiType
                                )
                            },
                            showSeeAll = catalogRow.hasMore && !catalogRow.isLoading,
                            seeAllLabel = loadMoreLabel,
                            showPosterLabels = true,
                            showAddonName = false,
                            showCatalogTypeSuffix = uiState.catalogTypeSuffixEnabled,
                            isItemWatched = isItemWatched,
                            onItemFocus = onItemFocus,
                            listState = listState,
                            rowFocusRequester = rowFocusRequester,
                            entryFocusRequester = rowEntryFocusRequesters.getOrPut(rowKey) { FocusRequester() },
                            enableRowFocusRestorer = true,
                            focusedItemIndex = when {
                                focusState.hasSavedFocus && focusState.focusedRowKey == rowKey ->
                                    focusState.focusedItemIndex
                                !focusState.hasSavedFocus && index == 0 -> 0
                                else -> -1
                            },
                            restorerFocusedIndex = rowFocusedItemIndex[rowKey]
                                ?: if (focusState.hasSavedFocus && focusState.focusedRowKey == rowKey) focusState.focusedItemIndex else -1,
                            onItemFocused = { itemIndex ->
                                currentFocusedRowKey.value = rowKey
                                rowFocusedItemIndex[rowKey] = itemIndex
                                onShowcaseReturnTarget?.invoke(rowEntryFocusRequesters.getOrPut(rowKey) { FocusRequester() })
                                if (onShowcaseFocus != null) {
                                    catalogRow.items.getOrNull(itemIndex)?.let { item ->
                                        onShowcaseFocus(item, item.sourceAddonBaseUrl ?: catalogRow.addonBaseUrl)
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FollowLayoutContent(
    uiState: FolderDetailUiState,
    focusState: HomeScreenFocusState,
    enrichingItemId: State<String?>,
    enrichedPreviews: State<Map<String, MetaPreview>>,
    failedEnrichmentIds: State<Set<String>>,
    previewCredits: State<Map<Pair<String, String>, FolderPreviewCredits>>,
    onNavigateToDetail: (String, String, String) -> Unit,
    onLoadMoreCatalog: (String, String, String) -> Unit = { _, _, _ -> },
    onSelectTab: (Int) -> Unit = {},
    onLoadMoreForSelectedTab: () -> Unit = {},
    onSaveFocusState: (Int, Int, String?, Map<String, String>, Map<String, Int>, Map<String, String>, Int, Int) -> Unit,
    onItemFocus: (MetaPreview) -> Unit = {},
    onPreloadAdjacentItem: (MetaPreview) -> Unit = {},
    onCatalogItemLongPress: (MetaPreview, String) -> Unit = { _, _ -> },
    trailerPreviewUrls: Map<String, String> = emptyMap(),
    trailerPreviewAudioUrls: Map<String, String> = emptyMap(),
    onRequestTrailerPreview: (String, String, String?, String) -> Unit = { _, _, _, _ -> },
    onFocusedRowKeyChanged: (String?) -> Unit = {},
    scrollToTopTrigger: Int = 0
) {
    val homeState = uiState.followLayoutHomeState

    if (homeState == null || (homeState.isLoading && homeState.catalogRows.isEmpty())) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            LoadingIndicator()
        }
        return
    }

    val posterCardStyle = rememberPosterCardStyle(homeState.posterCardWidthDp, homeState.posterCardCornerRadiusDp)
    val noOpCwClick: (ContinueWatchingItem) -> Unit = remember { { } }
    val noOpRemoveCw: (String, Int?, Int?, Boolean) -> Unit = remember { { _, _, _, _ -> } }
    val noOpFolderDetail: (String, String) -> Unit = remember { { _, _ -> } }
    val isItemWatched: (MetaPreview) -> Boolean = remember(homeState.movieWatchedStatus) {
        { item -> homeState.movieWatchedStatus[com.nuvio.tv.ui.screens.home.homeItemStatusKey(item.id, item.apiType)] == true }
    }
    val loadMoreLabel = stringResource(R.string.action_load_more)

    when (uiState.homeLayout) {
        HomeLayout.CLASSIC -> {
            val classicPosterCardStyle = remember(posterCardStyle) {
                val scale = 1.35f // matches CLASSIC_CATALOG_POSTER_SCALE in ClassicHomeContent
                posterCardStyle.copy(
                    width = posterCardStyle.width * scale,
                    height = posterCardStyle.height * scale
                )
            }
            var focusedArtwork by remember { mutableStateOf<ClassicFocusArtwork?>(null) }
            val classicFocusGradientEnabled = homeState.classicFocusGradientEnabled
            val focusedPosterBackdropExpandEnabled = homeState.focusedPosterBackdropExpandEnabled

            LaunchedEffect(classicFocusGradientEnabled) {
                if (!classicFocusGradientEnabled) {
                    focusedArtwork = null
                }
            }

            val handleItemFocus: (MetaPreview) -> Unit = remember(classicFocusGradientEnabled, focusedPosterBackdropExpandEnabled) {
                { item ->
                    if (classicFocusGradientEnabled) {
                        focusedArtwork = item.toClassicFocusArtwork(focusedPosterBackdropExpandEnabled)
                    }
                    onItemFocus(item)
                }
            }

            Box(modifier = Modifier.fillMaxSize()) {
                ClassicFocusGradientBackdrop(
                    artworkProvider = { focusedArtwork },
                    enabled = classicFocusGradientEnabled,
                    modifier = Modifier.fillMaxSize()
                )
                RowsContent(
                    uiState = uiState,
                    focusState = focusState,
                    onNavigateToDetail = onNavigateToDetail,
                    onLoadMoreCatalog = onLoadMoreCatalog,
                    onSaveFocusState = onSaveFocusState,
                    isItemWatched = isItemWatched,
                    onItemFocus = handleItemFocus,
                    onItemLongPress = onCatalogItemLongPress,
                    posterCardStyle = classicPosterCardStyle,
                    focusedPosterBackdropExpandEnabled = focusedPosterBackdropExpandEnabled,
                    focusedPosterBackdropExpandDelaySeconds = homeState.focusedPosterBackdropExpandDelaySeconds,
                    focusedPosterBackdropTrailerEnabled = homeState.focusedPosterBackdropTrailerEnabled,
                    focusedPosterBackdropTrailerMuted = homeState.focusedPosterBackdropTrailerMuted,
                    trailerPreviewUrls = trailerPreviewUrls,
                    trailerPreviewAudioUrls = trailerPreviewAudioUrls
                )
            }
        }
        HomeLayout.GRID -> {
            Column(modifier = Modifier.fillMaxSize()) {
                TabbedGridContent(
                    uiState = uiState,
                    folder = uiState.folder ?: return,
                    tabFocusState = FolderDetailGridFocusState(),
                    previewCredits = previewCredits,
                    onSelectTab = onSelectTab,
                    onNavigateToDetail = onNavigateToDetail,
                    isItemWatched = isItemWatched,
                    onLoadMore = onLoadMoreForSelectedTab,
                    onSaveFocusState = { _, _, _ -> },
                    onItemLongPress = onCatalogItemLongPress
                )
            }
        }
        HomeLayout.MODERN -> ModernHomeContent(
            uiState = homeState,
            modernPresentation = homeState.modernHomePresentation,
            focusState = focusState,
            enrichingItemId = { enrichingItemId.value },
            enrichedPreviews = { enrichedPreviews.value },
            failedEnrichmentIds = { failedEnrichmentIds.value },
            trailerPreviewUrls = trailerPreviewUrls,
            trailerPreviewAudioUrls = trailerPreviewAudioUrls,
            onNavigateToDetail = onNavigateToDetail,
            onContinueWatchingClick = noOpCwClick,
            onRequestTrailerPreview = onRequestTrailerPreview,
            onLoadMoreCatalog = onLoadMoreCatalog,
            onRemoveContinueWatching = noOpRemoveCw,
            isCatalogItemWatched = isItemWatched,
            onCatalogItemLongPress = onCatalogItemLongPress,
            onNavigateToFolderDetail = noOpFolderDetail,
            onItemFocus = onItemFocus,
            onPreloadAdjacentItem = onPreloadAdjacentItem,
            onSaveFocusState = onSaveFocusState,
            onFocusedRowKeyChanged = onFocusedRowKeyChanged,
            scrollToTopTrigger = scrollToTopTrigger,
            blockLeftOnFirstExpandedItem = true
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun PersonalFolderFilterControls(
    state: FolderDetailUiState,
    searchAnchor: FocusRequester,
    onFilter: (CollectionWatchedFilter, String) -> Unit,
    onLoadMore: ((Int) -> Unit)? = null,
    facetSource: FolderDetailUiState,
    onFacets: (PersonalCollectionOwner, VitrineFacets) -> Unit,
    onSearch: () -> Unit
) {
    val owner = state.personalOwner
    val savedOrder = state.folder?.loadedTitleOrder
    val filters = state.displayFilters()
    Column(Modifier.padding(horizontal = NuvioTheme.spacing.xxxl)) {
        val facet = state.vitrineFacets
        val loaded = remember(facetSource.tabs) {
            facetSource.tabs.filterNot { it.isAllTab || it.isLoading }.flatMap { it.catalogRow?.items.orEmpty() }
        }
        val genres = remember(loaded) { loaded.flatMap { it.genres }.filter { it.isNotBlank() }.distinct().sorted() }
        val years = remember(loaded) { loaded.mapNotNull(::vitrineYear).distinct().sortedDescending() }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WatchPicker(filters.singleOrNull(), if (owner != null) Modifier.weight(1f) else Modifier.width(176.dp)) { onFilter(it, "all") }
            if (owner != null) {
                FolderPicker("Gênero", facet.genre.orEmpty(),
                    listOf(DiscoverOption("Todos", "")) + (genres + listOfNotNull(facet.genre)).distinct().map { DiscoverOption(it, it) },
                    Modifier.weight(1f)) { onFacets(owner, facet.copy(genre = it.takeIf(String::isNotBlank))) }
                FolderPicker("Tipo", facet.kind, listOf(DiscoverOption("Todos", "all"),
                    DiscoverOption("Filmes", "movie"), DiscoverOption("Séries", "series")),
                    Modifier.weight(1f)) { onFacets(owner, facet.copy(kind = it)) }
                FolderPicker("Ano", facet.year?.toString().orEmpty(),
                    listOf(DiscoverOption("Todos", "")) + (years + listOfNotNull(facet.year)).distinct().map {
                        DiscoverOption(it.toString(), it.toString())
                    }, Modifier.weight(1f)) { onFacets(owner, facet.copy(year = it.toIntOrNull())) }
                val orderValue = if (facet.order == VitrineOrder.SAVED &&
                    (savedOrder == null || savedOrder == CollectionLoadedOrder.ORIGINAL)) VitrineOrder.PROVIDER.name
                    else facet.order.name
                FolderPicker("Ordem", orderValue, listOf(
                    DiscoverOption("Provedor", VitrineOrder.PROVIDER.name),
                    DiscoverOption("Adicionados: antigos", VitrineOrder.ADDED_ASC.name),
                    DiscoverOption("Adicionados: recentes", VitrineOrder.ADDED_DESC.name),
                    DiscoverOption("A-Z", VitrineOrder.NAME_ASC.name),
                    DiscoverOption("Z-A", VitrineOrder.NAME_DESC.name)
                ), Modifier.weight(1f), labelOverride = "Ordem salva".takeIf { orderValue == VitrineOrder.SAVED.name }) {
                    onFacets(owner, facet.copy(order = VitrineOrder.valueOf(it)))
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
            val searchShape = RoundedCornerShape(14.dp)
            Card(
                onClick = onSearch,
                modifier = Modifier.width(56.dp).height(56.dp).focusRequester(searchAnchor),
                shape = CardDefaults.shape(shape = searchShape),
                colors = CardDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    focusedContainerColor = NuvioTheme.colors.FocusBackground
                ),
                border = CardDefaults.border(
                    border = Border(BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border), shape = searchShape),
                    focusedBorder = Border(NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs), shape = searchShape)
                ),
                scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = stringResource(R.string.danplus_collection_find_loaded),
                        tint = NuvioTheme.colors.TextPrimary
                    )
                }
            }
        }
        if (owner != null) {
            val partial = facetSource.tabs.any { tab ->
                !tab.isAllTab && (tab.isLoading || tab.catalogRow?.hasMore == true)
            }
            val dateOrder = facet.order == VitrineOrder.ADDED_ASC || facet.order == VitrineOrder.ADDED_DESC
            val unknownDates = if (dateOrder) remember(loaded, facetSource.folder, facetSource.personalAliases,
                facetSource.personalOwner) { loaded.any { facetSource.manualAddedAt(it) == null } } else false
            if (partial) Text("Filtros e ordem consideram os títulos já carregados.",
                style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary)
            if (unknownDates) Text("Títulos sem data de adição ficam no fim da lista.",
                style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary)
        }
        if (CollectionWatchedFilter.UNWATCHED in filters) {
            Text(stringResource(R.string.dp401_unknown), color = NuvioTheme.colors.TextSecondary)
        }
        if (onLoadMore != null && state.homeLayout == HomeLayout.MODERN) {
            state.tabs.forEachIndexed { index, tab ->
                if (!tab.isAllTab && tab.catalogRow?.let { it.items.isEmpty() && it.hasMore } == true) {
                    com.nuvio.tv.ui.scout.ScoutPageButton(
                        label = stringResource(R.string.action_load_more) + " · " + tab.label,
                        onClick = { onLoadMore(index) })
                }
            }
        }
        if (state.watchedFilterFailed) {
            Text(stringResource(R.string.danplus_personal_failed), color = NuvioTheme.colors.TextSecondary)
        }
    }
}

@Composable
private fun CollectionLocalSearchDialog(state: FolderDetailUiState, rawTabs: List<FolderTab>,
    query: String, onQuery: (String) -> Unit,
    onLoadPage: (Int,FolderTab) -> Boolean, onDismiss: () -> Unit, onOpen: (MetaPreview,String) -> Unit) {
    var remainingPages by remember(state.personalOwner,state.folder?.id) { mutableIntStateOf(3) }
    val nextPage = if (state.personalOwner != null && state.watchedFilterEnabled)
        nextCollectionSearchPage(rawTabs,remainingPages) else null
    var order by remember { mutableStateOf(CollectionLoadedOrder.ORIGINAL) }
    var result by remember(query,state.tabs,state.personalAliases) { mutableStateOf(CollectionLocalSearchResult(emptyList(),false)) }
    var searching by remember(query,state.tabs,state.personalAliases) { mutableStateOf(query.isNotBlank()) }
    LaunchedEffect(query,state.tabs,state.personalAliases) {
        result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            collectionLocalSearch(state.tabs,state.personalAliases,query)
        }
        searching = false
    }
    val ordered = remember(result,order,state.folder,state.personalAliases) { result.ordered(order,state.folder,state.personalAliases) }
    val field = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    val close = remember { FocusRequester() }
    var submitted by remember { mutableStateOf(false) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    var controller by remember { mutableStateOf<androidx.compose.ui.platform.SoftwareKeyboardController?>(null) }
    var dialogView by remember { mutableStateOf<android.view.View?>(null) }
    fun dismiss() {
        controller?.hide()
        onDismiss()
    }
    fun back() {
        val imeOpen = dialogView?.let { view ->
            androidx.core.view.ViewCompat.getRootWindowInsets(view)
                ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
        } == true
        if (imeOpen && controller != null) controller?.hide() else dismiss()
    }
    com.nuvio.tv.ui.components.NuvioDialog(onDismiss = ::back,
        title=stringResource(R.string.danplus_collection_find_loaded),width=600.dp, contentSpacing = 6.dp) {
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        val view = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.SideEffect { controller = keyboard; dialogView = view }
        BackHandler { back() }
        fun submit() {
            if (submitted) return
            keyboard?.hide()
            focus.clearFocus(force = true)
            submitted = true
        }
        LaunchedEffect(Unit) {
            if (field.requestFocusAfterFrames()) keyboard?.show()
        }
        LaunchedEffect(submitted, searching) {
            if (!submitted) return@LaunchedEffect
            if (searching) {
                close.requestFocusAfterFrames()
                return@LaunchedEffect
            }
            if (ordered.items.isNotEmpty()) list.scrollToItem(0)
            if (ordered.items.isEmpty() || !first.requestFocusAfterFrames()) close.requestFocusAfterFrames()
            submitted = false
        }
        androidx.compose.material3.OutlinedTextField(value=query,onValueChange={onQuery(it.take(120))},
            singleLine=true,modifier=Modifier.fillMaxWidth().focusRequester(field).onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                if (event.keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                    event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    if (event.action == android.view.KeyEvent.ACTION_UP && !event.isCanceled) submit()
                    true
                } else false
            },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                onSearch = { submit() }, onDone = { submit() }, onGo = { submit() }
            ),
            label={Text(stringResource(R.string.danplus_collection_find_loaded))})
        Text(stringResource(R.string.danplus_collection_find_scope),color=NuvioTheme.colors.TextSecondary)
        if (!searching && query.isNotBlank() && result.items.isEmpty())
            Text(stringResource(R.string.danplus_collection_find_empty))
        if (result.limited) Text(stringResource(R.string.danplus_collection_find_partial))
        if (!searching && query.isNotBlank() && result.limited && nextPage != null) {
            val source = rawTabs[nextPage]
            com.nuvio.tv.ui.components.PanelActionRow(
                label=stringResource(R.string.danplus_collection_find_next_page,source.label,remainingPages),
                onClick={ if (remainingPages > 0 && onLoadPage(nextPage,source)) remainingPages-- })
        }
        if (result.items.size > 1) {
            val orderLabel = stringResource(collectionOrderLabel(order))
            com.nuvio.tv.ui.components.PanelActionRow(label=stringResource(R.string.danplus_collection_order_loaded,orderLabel),
                onClick={
                    val choices=CollectionLoadedOrder.entries.filter { it != CollectionLoadedOrder.MANUAL || state.personalOwner != null }
                    order=choices[(choices.indexOf(order)+1)%choices.size]
                })
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=210.dp).weight(1f, fill = false), state = list) {
            items(ordered.items.size) { index ->
                val (item,origin) = ordered.items[index]
                com.nuvio.tv.ui.components.PlayerPanelRow(title=item.name,selected=false,
                    focusRequester = first.takeIf { index == 0 },
                    subtitle=collectionAddedLabel(state,item),onClick={keyboard?.hide(); onOpen(item,origin)})
            }
        }
        com.nuvio.tv.ui.components.PanelActionRow(label=stringResource(R.string.danplus_personal_close),onClick=::dismiss, focusRequester=close)
    }
}

@Composable
private fun CollectionLocateDialog(raw: FolderDetailUiState, visible: FolderDetailUiState,
    request: PersonalCollectionLocation, onDismiss: () -> Unit, onOpen: (MetaPreview,String,Boolean) -> Unit) {
    var result by remember(request,raw,visible.tabs) {
        mutableStateOf<Pair<CollectionLocationResult,CollectionLocationResult?>?>(null)
    }
    LaunchedEffect(request,raw,visible.tabs) {
        result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val located = locateCollectionTitle(raw.tabs,visible.tabs,request.title,visible.personalAliases)
            located to if (located.status == CollectionLocationStatus.FILTERED) watchedFilterReveal(raw,request) else null
        }
    }
    com.nuvio.tv.ui.components.NuvioDialog(onDismiss=onDismiss,
        title=stringResource(R.string.danplus_collection_view),width=560.dp) {
        val located = result?.first
        when (located?.status) {
            null -> Text(stringResource(R.string.danplus_personal_loading))
            CollectionLocationStatus.FOUND -> {
                val item = located.item
                val origin = located.origin
                if (item != null && origin != null) {
                    com.nuvio.tv.ui.components.PlayerPanelRow(title=item.name,selected=true,
                        subtitle=collectionAddedLabel(visible,item),onClick={onOpen(item,origin,false)})
                }
            }
            CollectionLocationStatus.FILTERED -> {
                Text(stringResource(R.string.danplus_collection_locate_filtered))
                val eligible = result?.second
                val item = eligible?.item
                val origin = eligible?.origin
                if (item != null && origin != null) {
                    com.nuvio.tv.ui.components.PlayerPanelRow(
                        title=stringResource(R.string.danplus_collection_reveal_once),selected=false,
                        subtitle=item.name,onClick={onOpen(item,origin,true)})
                }
            }
            CollectionLocationStatus.PARTIAL -> Text(stringResource(R.string.danplus_collection_find_partial))
            CollectionLocationStatus.NOT_LOADED -> Text(stringResource(R.string.danplus_collection_find_empty))
        }
        com.nuvio.tv.ui.components.PanelActionRow(label=stringResource(R.string.danplus_personal_close),onClick=onDismiss)
    }
}

@Composable
private fun collectionAddedLabel(state: FolderDetailUiState,item: MetaPreview): String? {
    val time = state.manualAddedAt(item) ?: return null
    val date = remember(time) { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(time)) }
    return stringResource(R.string.danplus_collection_added_on,date)
}

private fun collectionOrderLabel(order: CollectionLoadedOrder): Int = when (order) {
    CollectionLoadedOrder.ORIGINAL -> R.string.danplus_collection_order_original
    CollectionLoadedOrder.RECENT -> R.string.danplus_collection_order_recent
    CollectionLoadedOrder.ALPHABETICAL -> R.string.danplus_collection_order_alpha
    CollectionLoadedOrder.RATING -> R.string.danplus_collection_order_rating
    CollectionLoadedOrder.RELEASE -> R.string.danplus_collection_order_release
    CollectionLoadedOrder.MANUAL -> R.string.danplus_collection_order_manual
}

@Composable
private fun ManualCollectionOrderDialog(draft: ManualCollectionOrderDraft,onDismiss: () -> Unit,
    onSave: (List<com.nuvio.tv.domain.model.CollectionTitleRef>) -> Unit) {
    var ordered by remember(draft) { mutableStateOf(draft.movable) }
    fun move(index: Int,delta: Int) {
        val target=index+delta
        if (index !in ordered.indices || target !in ordered.indices) return
        ordered=ordered.toMutableList().apply { add(target,removeAt(index)) }
    }
    com.nuvio.tv.ui.components.NuvioDialog(onDismiss=onDismiss,
        title=stringResource(R.string.danplus_collection_order_manual),width=600.dp) {
        Text(stringResource(R.string.danplus_collection_manual_scope))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=320.dp)) {
            items(ordered.size) { index ->
                val ref=ordered[index]
                Column {
                    Text(draft.labels[ref].orEmpty(),maxLines=2,overflow=TextOverflow.Ellipsis)
                    Row {
                        if (index>0) com.nuvio.tv.ui.scout.ScoutPageButton(label=stringResource(R.string.danplus_collection_manual_up),
                            onClick={move(ordered.indexOf(ref),-1)})
                        if (index<ordered.lastIndex) com.nuvio.tv.ui.scout.ScoutPageButton(label=stringResource(R.string.danplus_collection_manual_down),
                            onClick={move(ordered.indexOf(ref),1)})
                    }
                }
            }
        }
        com.nuvio.tv.ui.components.PanelActionRow(label=stringResource(R.string.danplus_collection_manual_save),
            onClick={onSave(draft.permutation(ordered))})
        com.nuvio.tv.ui.components.PanelActionRow(label=stringResource(R.string.danplus_personal_close),onClick=onDismiss)
    }
}

@Composable
private fun ThemeReferencePicker(session: com.nuvio.tv.data.local.CollectionEditorSession,
    themeId: String,busy: Boolean,failed: Boolean,onDismiss:()->Unit,onChoose:(String?,String)->Unit) {
    var name by remember(session) { mutableStateOf("") }
    val source = com.nuvio.tv.domain.model.ScoutThemeCollectionSource(themeId)
    com.nuvio.tv.ui.components.NuvioDialog(onDismiss=onDismiss,
        title=stringResource(R.string.danplus_theme_reference_add),width=600.dp) {
        Text(stringResource(R.string.danplus_theme_reference_explain),color=NuvioTheme.colors.TextSecondary)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=280.dp)) {
            items(session.collections.size) { index ->
                val collection=session.collections[index]
                val included=collection.folders.any { source in it.sources }
                com.nuvio.tv.ui.components.PlayerPanelRow(title=collection.title,selected=included,
                    subtitle=if(included) stringResource(R.string.danplus_theme_reference_included) else null,
                    onClick={if(!busy && !included && !failed) onChoose(collection.id,"")})
            }
        }
        androidx.compose.material3.OutlinedTextField(value=name,onValueChange={name=it.take(120)},
            singleLine=true,modifier=Modifier.fillMaxWidth(),
            label={Text(stringResource(R.string.danplus_theme_reference_new_collection))})
        com.nuvio.tv.ui.components.PanelActionRow(label=stringResource(R.string.danplus_theme_reference_create),
            onClick={if(!busy && !failed && name.isNotBlank()) onChoose(null,name)})
        if(failed) Text(stringResource(R.string.danplus_personal_failed))
        if(busy) Text(stringResource(R.string.danplus_theme_reference_saving))
        com.nuvio.tv.ui.components.PanelActionRow(label=stringResource(R.string.danplus_personal_close),onClick=onDismiss)
    }
}

@Composable
private fun WatchPicker(selected: CollectionWatchedFilter?, modifier: Modifier = Modifier.width(176.dp), onSelect: (CollectionWatchedFilter) -> Unit) {
    FolderPicker(stringResource(R.string.library_filter_watched), selected?.name, listOf(
        DiscoverOption(stringResource(R.string.library_watched_filter_all), CollectionWatchedFilter.ALL.name),
        DiscoverOption(stringResource(R.string.library_watched_filter_watched), CollectionWatchedFilter.WATCHED.name),
        DiscoverOption(stringResource(R.string.library_watched_filter_unwatched), CollectionWatchedFilter.UNWATCHED.name)
    ), modifier) { onSelect(CollectionWatchedFilter.valueOf(it)) }
}

@Composable
private fun FolderPicker(title: String, value: String?, options: List<DiscoverOption>,
    modifier: Modifier = Modifier.width(176.dp), labelOverride: String? = null, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val label = labelOverride ?: options.firstOrNull { it.value == value }?.label ?: stringResource(R.string.dp401_mixed)
    DiscoverDropdownPicker(modifier, title, label,
        value, expanded, options, { expanded = it }, { expanded = false; onSelect(it.value) })
}
