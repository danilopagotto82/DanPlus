package com.nuvio.tv.ui.screens.collection

import kotlinx.coroutines.ensureActive
import com.nuvio.tv.core.tmdb.TmdbEnrichment
import com.nuvio.tv.domain.model.MetaCastMember
import com.nuvio.tv.data.mediaserver.ServerCatalog
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.tmdb.TmdbCollectionSourceResolver
import com.nuvio.tv.core.util.hasNoReleaseInfo
import com.nuvio.tv.core.util.isUnreleased
import com.nuvio.tv.core.trakt.TraktPublicListSourceResolver
import com.nuvio.tv.data.trailer.TrailerPlaybackFailures
import com.nuvio.tv.data.trailer.TrailerService
import com.nuvio.tv.data.trailer.isTrailerPreviewLinkExpired
import com.nuvio.tv.data.trailer.isTrailerPreviewMissFresh
import com.nuvio.tv.data.trailer.lookupTrailerPreview
import com.nuvio.tv.data.trailer.shouldRetryTrailerPreviewAfterFailure
import com.nuvio.tv.data.trailer.trailerPreviewMissTimestamp
import com.nuvio.tv.data.trailer.trailerPreviewYtIds
import com.nuvio.tv.data.local.CollectionsDataStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.CollectionOwner
import com.nuvio.tv.data.local.CollectionPersonalEdit
import com.nuvio.tv.domain.model.CollectionSourceIdentity
import com.nuvio.tv.domain.model.CollectionWatchedFilter
import com.nuvio.tv.domain.model.CollectionLoadedOrder
import com.nuvio.tv.domain.model.collectionWatchedFilter
import com.nuvio.tv.domain.model.AddonCatalogCollectionSource
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.CollectionSource
import com.nuvio.tv.domain.model.CollectionFolder
import com.nuvio.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.nuvio.tv.domain.model.FolderViewMode
import com.nuvio.tv.domain.model.CollectionCardFormat
import com.nuvio.tv.domain.model.HomeImdbRatingsVisibility
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.TmdbCollectionSource
import com.nuvio.tv.domain.model.TraktCollectionSource
import com.nuvio.tv.domain.model.ScoutThemeCollectionSource
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.model.findCollectionCatalog
import com.nuvio.tv.domain.model.mergeCatalogPage
import com.nuvio.tv.domain.model.nextCatalogSkip
import com.nuvio.tv.domain.model.skipStep
import com.nuvio.tv.domain.model.supportsExtra
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.screens.home.GridItem
import com.nuvio.tv.ui.screens.home.HomeRow
import com.nuvio.tv.ui.screens.home.HomeUiState
import com.nuvio.tv.ui.screens.home.ModernCarouselRowBuildCache
import com.nuvio.tv.ui.screens.home.ModernHomePresentationInput
import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL
import com.nuvio.tv.ui.screens.home.buildModernHomePresentation
import com.nuvio.tv.ui.screens.home.homeItemStatusKey
import com.nuvio.tv.domain.repository.CatalogRepository
import com.nuvio.tv.core.poster.withCustomPosterUrls
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject

internal data class FolderPreviewCredits(
    val director: String? = null,
    val creator: String? = null,
    val cast: List<MetaCastMember> = emptyList(),
    val episodeCount: Int? = null,
    val logo: String? = null,
    val directorMembers: List<MetaCastMember> = emptyList()
)

internal fun TmdbEnrichment.toFolderPreviewCredits(logo: String? = null) = FolderPreviewCredits(
    director = directors.firstOrNull(String::isNotBlank),
    creator = creators.firstOrNull(String::isNotBlank),
    cast = castMembers,
    episodeCount = episodeCount,
    logo = logo,
    directorMembers = directorMembers.filter { member -> directors.any { it.trim().equals(member.name.trim(), true) } }
)

internal data class FolderPortrait(val member: MetaCastMember, val role: Int)

internal fun folderPortraits(credits: FolderPreviewCredits?, fallbackDirector: String?): List<FolderPortrait> {
    val director = credits?.director?.takeIf(String::isNotBlank) ?: fallbackDirector?.takeIf(String::isNotBlank)
    val leading = director ?: credits?.creator?.takeIf(String::isNotBlank)
    val result = mutableListOf<FolderPortrait>()
    if (leading != null) {
        val member = (credits?.directorMembers.orEmpty() + credits?.cast.orEmpty()).firstOrNull { it.name.trim().equals(leading.trim(), true) && !it.photo.isNullOrBlank() }
            ?: MetaCastMember(leading)
        result += FolderPortrait(member, if (director != null) R.string.cast_role_director else R.string.cast_role_creator)
    }
    credits?.cast.orEmpty().filter { it.name.isNotBlank() && !it.character.equals("Director", true) && !it.character.equals("Writer", true) }
        .distinctBy { it.name.trim().lowercase(java.util.Locale.ROOT) }
        .filterNot { it.name.trim().equals(leading?.trim(), true) }
        .take(3 - result.size).forEach { result += FolderPortrait(it, R.string.danplus_folder_actor) }
    return result
}

enum class VitrineOrder { SAVED, PROVIDER, ADDED_ASC, ADDED_DESC, NAME_ASC, NAME_DESC }

data class VitrineFacets(
    val genre: String? = null,
    val kind: String = "all",
    val year: Int? = null,
    val order: VitrineOrder = VitrineOrder.SAVED
)

data class FolderDetailUiState(
    val folder: CollectionFolder? = null,
    val collectionTitle: String = "",
    val collectionBackdrop: String? = null,
    val signatureDynamicHero: Boolean = false,
    val signatureDescription: String? = null,
    val signatureLogoUrl: String? = null,
    val viewMode: FolderViewMode = FolderViewMode.TABBED_GRID,
    val homeLayout: HomeLayout = HomeLayout.MODERN,
    val homeImdbRatingsVisibility: HomeImdbRatingsVisibility = HomeImdbRatingsVisibility.SHOW_ALL,
    val posterLabelsEnabled: Boolean = true,
    val catalogAddonNameEnabled: Boolean = true,
    val catalogTypeSuffixEnabled: Boolean = true,
    val hideUnreleasedContent: Boolean = false,
    val showFullReleaseDate: Boolean = true,
    val modernLandscapePostersEnabled: Boolean = false,
    val contentCardFormat: CollectionCardFormat = CollectionCardFormat.INHERIT,
    val modernHeroFullScreenBackdropEnabled: Boolean = false,
    val alwaysShowLandscapeClearlogo: Boolean = false,
    val focusedPosterBackdropExpandEnabled: Boolean = false,
    val focusedPosterBackdropExpandDelaySeconds: Int = 3,
    val focusedPosterBackdropTrailerEnabled: Boolean = true,
    val focusedPosterBackdropTrailerMuted: Boolean = false,
    val focusedPosterBackdropTrailerPlaybackTarget: FocusedPosterTrailerPlaybackTarget =
        FocusedPosterTrailerPlaybackTarget.HERO_MEDIA,
    val classicFocusGradientEnabled: Boolean = false,
    val posterCardWidthDp: Int = 126,
    val posterCardHeightDp: Int = 189,
    val posterCardCornerRadiusDp: Int = 12,
    val tabs: List<FolderTab> = emptyList(),
    val selectedTabIndex: Int = 0,
    val isLoading: Boolean = true,
    val followLayoutHomeState: HomeUiState? = null,
    val movieWatchedStatus: Map<String, Boolean> = emptyMap(),
    val personalOwner: PersonalCollectionOwner? = null,
    val personalCollectionFilter: com.nuvio.tv.domain.model.CollectionWatchedFilter? = null,
    val personalFolderFilter: com.nuvio.tv.domain.model.CollectionWatchedFilter? = null,
    val personalIncompleteKeys: Set<String> = emptySet(),
    val watchedFilterEnabled: Boolean = false,
    // Screen lifetime only. Saved list overrides still belong to their original consumers.
    val displayWatchFilter: CollectionWatchedFilter? = null,
    val vitrineFacets: VitrineFacets = VitrineFacets(),
    val displayKind: String = "all",
    val globalWatchedFilter: CollectionWatchedFilter = CollectionWatchedFilter.ALL,
    val watchedFilterFailed: Boolean = false,
    val personalAliases: Map<String, String> = emptyMap()
)

data class FolderTab(
    val label: String,
    val typeLabel: String = "",
    val rawType: String = "",
    val source: CollectionSource? = null,
    val catalogRow: CatalogRow? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
    val isAllTab: Boolean = false,
    val scoutUnfilteredItems: List<MetaPreview>? = null,
    val isPersonalTab: Boolean = false,
    val filterSource: CollectionSourceIdentity? = null
)

/** Keep a filtered source reachable until its real pagination is exhausted.
 * The raw Scout buffer is present even when every item on the page was filtered out.
 */
internal fun FolderTab.showInFolderRows(watchedFilterEnabled: Boolean): Boolean {
    if (isAllTab) return false
    val row = catalogRow ?: return true
    if (isLoading || error != null || row.items.isNotEmpty()) return true
    return row.hasMore && (watchedFilterEnabled || scoutUnfilteredItems != null)
}

/** Copy presentation metadata only; do not mutate the source or the Home catalog. */
internal fun CatalogRow.forCollectionFormat(format: CollectionCardFormat): CatalogRow {
    if (format != CollectionCardFormat.PORTRAIT) return this
    return copy(items = items.map { item ->
        val shape = format.presentationShape(item.posterShape)
        if (shape == item.posterShape) item else item.copy(posterShape = shape)
    })
}

data class FolderDetailGridFocusState(
    val verticalScrollIndex: Int = 0,
    val verticalScrollOffset: Int = 0,
    val focusedItemKey: String? = null,
    val hasSavedFocus: Boolean = false
)

private const val TRAILER_PREVIEW_DEBOUNCE_MS = 180L

@HiltViewModel
class FolderDetailViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    savedStateHandle: SavedStateHandle,
    private val collectionsDataStore: CollectionsDataStore,
    private val addonRepository: AddonRepository,
    private val catalogRepository: CatalogRepository,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val watchProgressRepository: WatchProgressRepository,
    private val watchedSeriesStateHolder: com.nuvio.tv.data.local.WatchedSeriesStateHolder,
    private val tmdbService: com.nuvio.tv.core.tmdb.TmdbService,
    private val tmdbMetadataService: com.nuvio.tv.core.tmdb.TmdbMetadataService,
    private val tmdbSettingsDataStore: com.nuvio.tv.data.local.TmdbSettingsDataStore,
    private val mdbListRepository: com.nuvio.tv.data.repository.MDBListRepository,
    private val mdbListSettingsDataStore: com.nuvio.tv.data.local.MDBListSettingsDataStore,
    private val metaRepository: com.nuvio.tv.domain.repository.MetaRepository,
    private val trailerService: TrailerService,
    private val tmdbCollectionSourceResolver: TmdbCollectionSourceResolver,
    private val traktPublicListSourceResolver: TraktPublicListSourceResolver,
    private val serverCatalog: ServerCatalog,
    val posterOptions: com.nuvio.tv.ui.components.posteroptions.PosterOptionsController,
    private val builtInCatalogs: com.nuvio.tv.core.catalog.BuiltInCatalogs = com.nuvio.tv.core.catalog.BuiltInCatalogs.None,
    private val scoutFolders: com.nuvio.tv.core.scout.ScoutFolderSupport? = null,
    private val personalCollections: PersonalCollectionAccess? = null
) : ViewModel() {

    private val collectionId: String = savedStateHandle["collectionId"] ?: ""
    private val folderId: String = savedStateHandle["folderId"] ?: ""

    private val _uiState = MutableStateFlow(FolderDetailUiState())
    val uiState: StateFlow<FolderDetailUiState> = _uiState.asStateFlow()

    private var movieWatchedJob: Job? = null
    private var scoutVisibility: com.nuvio.tv.core.scout.ScoutWatchVisibility? = null
    private val _scoutThemeVisibility = MutableStateFlow<com.nuvio.tv.core.scout.ScoutWatchVisibility?>(null)
    internal val scoutThemeVisibility = _scoutThemeVisibility.asStateFlow()
    private var scoutThemeFilterJob: Job? = null
    private var scoutThemeOwner: CollectionOwner? = null
    private var themeReferenceOwner: CollectionOwner? = null

    private fun themeReferenceAllowed(owner: CollectionOwner): Boolean =
        com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED &&
            collectionsDataStore.collectionOwnerCurrent(owner) &&
            runCatching { scoutRatingGate?.let { it.limitFor(owner.profileId) == null } == true }.getOrDefault(false)

    internal fun themeReferenceTarget(): String? {
        val owner = themeReferenceOwner ?: return null
        if (!themeReferenceAllowed(owner)) return null
        return (_uiState.value.folder?.sources?.singleOrNull() as? ScoutThemeCollectionSource)?.themeId
            ?.takeIf(com.nuvio.tv.core.scout.ScoutSlices::supportsWatchFilter)
    }

    internal suspend fun confirmThemeReferenceTarget(expected: String): String? {
        val owner = themeReferenceOwner ?: return null
        if (themeReferenceTarget() != expected) return null
        val current = collectionsDataStore.isScoutThemeReferenceCurrent(owner,collectionId,folderId,expected)
        return expected.takeIf { current && themeReferenceOwner == owner &&
            themeReferenceTarget() == expected && themeReferenceAllowed(owner) }
    }

    internal fun canCreateThemeReference(): Boolean =
        scoutSliceId != null && scoutThemeOwnerCurrent() &&
            scoutThemeOwner?.let(::themeReferenceAllowed) == true

    internal suspend fun openThemeReferencePicker(): com.nuvio.tv.data.local.CollectionEditorSession {
        check(canCreateThemeReference())
        val owner = requireNotNull(scoutThemeOwner)
        return collectionsDataStore.openEditor(owner).also { check(canCreateThemeReference() && scoutThemeOwner == owner) }
    }

    internal suspend fun addThemeReference(session: com.nuvio.tv.data.local.CollectionEditorSession,
        collectionId: String?, collectionName: String, stillCurrent: () -> Boolean) {
        val id = requireNotNull(scoutSliceId)
        check(canCreateThemeReference() && session.owner == scoutThemeOwner && stillCurrent())
        val title = requireNotNull(com.nuvio.tv.core.scout.ScoutSlices.byId(id))
            .title { res, args -> appContext.getString(res,*args) }
        collectionsDataStore.createScoutThemeReference(session,collectionId,collectionName,id,title) {
            stillCurrent() && canCreateThemeReference() && session.owner == scoutThemeOwner && scoutSliceId == id
        }
    }

    internal val themeMosaicMembership: kotlinx.coroutines.flow.Flow<Boolean>?
        get() = scoutSliceId?.let { scoutFolders?.mosaicMembership(it) }
    internal suspend fun changeThemeMosaic(expected: Boolean) {
        check(scoutThemeOwnerCurrent())
        val id = requireNotNull(scoutSliceId)
        val owner = requireNotNull(scoutThemeOwner)
        check(scoutFolders?.setMosaicMembership(id,expected,owner.profileId,owner.selectionRevision) {
            scoutThemeOwner == owner && scoutThemeOwnerCurrent()
        } == true)
    }
    private var scoutThemeLimit: com.nuvio.tv.core.ratinglimit.RatingLimit? = null
    private val scoutRatingGate by lazy {
        runCatching { com.nuvio.tv.core.ratinglimit.ratingLimitGateOrNull(appContext) }.getOrNull()
    }

    private fun scoutThemeOwnerCurrent(): Boolean {
        val owner = scoutThemeOwner ?: return false
        val gate = scoutRatingGate ?: return false
        return collectionsDataStore.collectionOwnerCurrent(owner) &&
            runCatching { gate.limitFor(owner.profileId) == scoutThemeLimit }.getOrDefault(false)
    }

    private fun invalidateScoutTheme() {
        scoutThemeOwner = null
        scoutThemeFilterJob?.cancel()
        scoutVisibility = null
        _scoutThemeVisibility.value = null
        _uiState.update { it.copy(folder = null, tabs = emptyList(), isLoading = false,
            movieWatchedStatus = emptyMap(), followLayoutHomeState = null, watchedFilterFailed = false) }
    }
    internal val scoutHasThemeOverride: Boolean
        get() = scoutSliceId?.let { scoutFolders?.supportsThemeOverride(it) } == true
    private var enrichFocusJob: Job? = null
    private val enrichedItemIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val backgroundMetaPrefetchedIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val _enrichingItemId = MutableStateFlow<String?>(null)
    val enrichingItemId: StateFlow<String?> = _enrichingItemId.asStateFlow()
    private val _enrichedPreviews = MutableStateFlow<Map<String, MetaPreview>>(emptyMap())
    val enrichedPreviews: StateFlow<Map<String, MetaPreview>> = _enrichedPreviews.asStateFlow()
    private val _previewCredits = MutableStateFlow<Map<Pair<String, String>, FolderPreviewCredits>>(emptyMap())
    internal val previewCredits = _previewCredits.asStateFlow()
    private val _trailerPreviewUrls = MutableStateFlow<Map<String, String>>(emptyMap())
    val trailerPreviewUrls: StateFlow<Map<String, String>> = _trailerPreviewUrls.asStateFlow()
    private val _trailerPreviewAudioUrls = MutableStateFlow<Map<String, String>>(emptyMap())
    val trailerPreviewAudioUrls: StateFlow<Map<String, String>> = _trailerPreviewAudioUrls.asStateFlow()
    private val trailerPreviewLoadingIds = mutableSetOf<String>()
    private val trailerPreviewNegativeCache = mutableMapOf<String, Long>()
    private val trailerPreviewErrorRetryAt = mutableMapOf<String, Long>()
    private val modernCarouselRowBuildCache = ModernCarouselRowBuildCache()
    private var activeTrailerPreviewItemId: String? = null
    private var trailerPreviewRequestVersion: Long = 0L
    private var trailerPreviewJob: Job? = null

    /** Items for which enrichment was attempted but produced no enriched data. */
    private val _failedEnrichmentIds = MutableStateFlow<Set<String>>(emptySet())
    val failedEnrichmentIds: StateFlow<Set<String>> = _failedEnrichmentIds.asStateFlow()

    private val _scrollToTopTrigger = MutableStateFlow(0)
    val scrollToTopTrigger: StateFlow<Int> = _scrollToTopTrigger.asStateFlow()

    private var adjacentItemPrefetchJob: Job? = null
    private var pendingAdjacentPrefetchItemId: String? = null
    private val prefetchedTmdbIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val prefetchedExternalMetaIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    // MDBList batch prefetch for folder detail (follow-layout modern hero)
    private val mdbBatchNegativeIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private var mdbBatchJob: Job? = null
    @Volatile private var mdbBatchHasFired = false
    @Volatile private var mdbLastFocusedRowKey: String? = null
    @Volatile private var currentMdbListSettings: com.nuvio.tv.domain.model.MDBListSettings? = null

    private val _rowsFocusState = MutableStateFlow(com.nuvio.tv.ui.screens.home.HomeScreenFocusState())
    val rowsFocusState: StateFlow<com.nuvio.tv.ui.screens.home.HomeScreenFocusState> = _rowsFocusState.asStateFlow()

    private val _followLayoutFocusState = MutableStateFlow(com.nuvio.tv.ui.screens.home.HomeScreenFocusState())
    val followLayoutFocusState: StateFlow<com.nuvio.tv.ui.screens.home.HomeScreenFocusState> = _followLayoutFocusState.asStateFlow()

    private val _tabFocusStates = MutableStateFlow<Map<Int, FolderDetailGridFocusState>>(emptyMap())
    val tabFocusStates: StateFlow<Map<Int, FolderDetailGridFocusState>> = _tabFocusStates.asStateFlow()

    private var personalTabJob: Job? = null
    private var personalFilterJob: Job? = null
    private var watchedFilterOwner: CollectionOwner? = null

    init {
        posterOptions.bind(viewModelScope)
        loadFolder()
        if (com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED) observePersonalCollections()
        observeWatchedFilters()
        observeWatchedStatusCombined()
        if (scoutSliceId != null) observeScoutVisibility()
        observeTrailerPlaybackFailures()
        viewModelScope.launch {
            mdbListSettingsDataStore.settings.distinctUntilChanged().collect { currentMdbListSettings = it }
        }
    }

    private fun observeWatchedStatusCombined() {
        movieWatchedJob = viewModelScope.launch {
            val scoutHistory = if (scoutSliceId != null) scoutFolders?.watchedMovies else null
            val movies = combine(
                watchProgressRepository.observeWatchedMovieIds(),
                scoutHistory ?: kotlinx.coroutines.flow.flowOf(com.nuvio.tv.core.scout.ScoutWatchedMovies())
            ) { ids, history -> ids to history }
            combine(
                movies,
                watchedSeriesStateHolder.fullyWatchedSeriesIds,
                _uiState.map { state -> state.tabs.flatMap { it.catalogRow?.items.orEmpty() } }
                    .distinctUntilChanged()
            ) { movieHistory, seriesWatchedIds, allItems ->
                Triple(movieHistory, seriesWatchedIds, allItems)
            }.collectLatest { (movieHistory, seriesWatchedIds, allItems) ->
                if (watchedFilterOwner?.let { !collectionsDataStore.collectionOwnerCurrent(it) } == true) return@collectLatest
                val (movieWatchedIds, scoutWatched) = movieHistory
                val newStatus = mutableMapOf<String, Boolean>()
                allItems.forEach { item ->
                    val key = com.nuvio.tv.ui.screens.home.homeItemStatusKey(item.id, item.apiType)
                    val isWatched = when (item.apiType) {
                        "movie" -> item.id in movieWatchedIds ||
                            scoutWatched.contains(item.id, item.name, item.releaseInfo, item.imdbId)
                        "series", "tv" -> item.id in seriesWatchedIds
                        else -> false
                    }
                    newStatus[key] = isWatched
                }
                _uiState.update { s ->
                    if (s.movieWatchedStatus == newStatus) s else s.copy(movieWatchedStatus = newStatus)
                }
                rebuildFollowLayoutState()
            }
        }
    }

    val scoutSliceId: String? get() = scoutFolders?.sliceId(collectionId, folderId)
    val scoutSliceSaved: kotlinx.coroutines.flow.Flow<Boolean>?
        get() = scoutSliceId?.let { id -> scoutFolders?.isSaved(id) }

    fun toggleScoutSlice() {
        val id = scoutSliceId ?: return
        viewModelScope.launch { scoutFolders?.toggleSaved(id) }
    }

    internal val scoutShowWatched: kotlinx.coroutines.flow.Flow<Boolean>?
        get() = scoutFolders?.showWatched?.takeIf { scoutSliceId != null }

    internal fun toggleScoutShowWatched() {
        if (scoutSliceId != null) viewModelScope.launch { scoutFolders?.toggleShowWatched() }
    }

    internal fun cycleScoutThemeFilter() {
        val scout = scoutFolders ?: return
        val slice = scoutSliceId ?: return
        val visible = scoutVisibility ?: return
        if (!scoutThemeOwnerCurrent() || !scout.isCurrentVisibility(visible) || scoutThemeFilterJob?.isActive == true) return
        scoutThemeFilterJob = viewModelScope.launch {
            _uiState.update { it.copy(watchedFilterFailed = false) }
            try {
                check(scout.cycleThemeFilter(slice, visible))
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (scout.isCurrentVisibility(visible)) _uiState.update { it.copy(watchedFilterFailed = true) }
            }
        }
    }

    internal fun setVitrineFacets(expected: PersonalCollectionOwner, facets: VitrineFacets) {
        val state = _uiState.value
        val owner = watchedFilterOwner ?: return
        if (state.personalOwner != expected || state.folder == null || !state.watchedFilterEnabled ||
            !collectionsDataStore.collectionOwnerCurrent(owner)) return
        if (facets.kind !in setOf("all", "movie", "series")) return
        _uiState.update { current ->
            if (current.personalOwner != expected || current.folder == null) current
            else current.copy(vitrineFacets = facets)
        }
        rebuildFollowLayoutState()
    }

    internal fun setDisplayFilter(filter: CollectionWatchedFilter, kind: String) {
        val current = _uiState.value
        if (current.folder == null || kind !in setOf("all", "movie", "series")) return
        if (scoutSliceId == null) {
            val owner = watchedFilterOwner ?: return
            if (!current.watchedFilterEnabled || !collectionsDataStore.collectionOwnerCurrent(owner)) return
            _uiState.update { it.copy(displayWatchFilter = filter) }
        } else {
            val visibility = scoutVisibility ?: return
            if (!scoutThemeOwnerCurrent() || scoutFolders?.isCurrentVisibility(visibility) != true) return
            _uiState.update { state ->
                state.copy(displayWatchFilter = filter, displayKind = kind, tabs = state.tabs.map { tab ->
                    val row = tab.catalogRow ?: return@map tab
                    val raw = tab.scoutUnfilteredItems ?: return@map tab
                    tab.copy(catalogRow = row.copy(items = scoutVisible(raw, filter, kind)))
                })
            }
            rebuildAllTab()
        }
        rebuildFollowLayoutState()
    }

    private fun observeScoutVisibility() {
        val scout = scoutFolders ?: return
        val slice = scoutSliceId ?: return
        viewModelScope.launch {
            scout.themeVisibility(slice) { profileId ->
                layoutPreferenceDataStore.watchedTitlesModeForProfile(profileId).map { it.collectionWatchedFilter() }
            }.collect { visibility ->
                    if (!scout.isCurrentVisibility(visibility) || !scoutThemeOwnerCurrent()) return@collect
                    scoutVisibility = visibility
                    _scoutThemeVisibility.value = visibility
                    _uiState.update { state ->
                        state.copy(tabs = state.tabs.map { tab ->
                            val raw = tab.scoutUnfilteredItems
                            val row = tab.catalogRow
                            if (raw == null || row == null) tab else tab.copy(catalogRow = row.copy(items = scoutVisible(raw)))
                        })
                    }
                    rebuildAllTab()
                    rebuildFollowLayoutState()
                }
        }
    }

    private fun scoutVisible(items: List<MetaPreview>,
        filter: CollectionWatchedFilter? = _uiState.value.displayWatchFilter,
        kind: String = _uiState.value.displayKind
    ): List<MetaPreview> {
        if (!scoutThemeOwnerCurrent()) return emptyList()
        val current = scoutVisibility?.takeIf { scoutFolders?.isCurrentVisibility(it) == true } ?: return emptyList()
        val visible = if (filter == null) current else current.copy(themeFilter = filter)
        return items.filter { item ->
            (kind == "all" || item.apiType == kind || (kind == "series" && item.apiType == "tv")) && !visible.hides(item)
        }
    }

    private val hasAllTab: Boolean
        get() {
            val state = _uiState.value
            if (state.folder == null) return false
            return state.tabs.firstOrNull()?.isAllTab == true && state.tabs.size >= 3
        }

    private fun loadFolder() {
        viewModelScope.launch {
            val filterOwner = collectionsDataStore.captureCollectionOwner()
            if (scoutSliceId != null) {
                val gate = scoutRatingGate
                if (filterOwner == null || gate == null) {
                    invalidateScoutTheme()
                    return@launch
                }
                try {
                    scoutThemeLimit = gate.limitFor(filterOwner.profileId)
                } catch (_: Exception) {
                    invalidateScoutTheme()
                    return@launch
                }
                scoutThemeOwner = filterOwner
                viewModelScope.launch {
                    gate.limits.collect {
                        if (scoutThemeOwner != null && !scoutThemeOwnerCurrent()) invalidateScoutTheme()
                    }
                }
            }
            val owner = if (com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED) personalCollections?.owner() else null
            val collections = if (filterOwner != null) collectionsDataStore.getCollections(filterOwner.profileId)
                else collectionsDataStore.collections.first()
            val collection = collections.find { it.id == collectionId }
                ?: builtInCatalogs.collectionForFolders(collectionId)
            val dynamicTheme = if (scoutSliceId != null && collection?.id == collectionId &&
                collectionId == com.nuvio.tv.core.scout.ScoutCatalogProvider.TILES_COLLECTION_ID &&
                collections.none { it.id == collectionId }) {
                (builtInCatalogs.provider(com.nuvio.tv.core.scout.ScoutCatalogProvider.BASE_URL)
                    as? com.nuvio.tv.core.scout.ScoutCatalogProvider)?.folderForThemeId(folderId)
            } else null
            val folder = (collection?.folders?.find { it.id == folderId } ?: dynamicTheme)?.let { found ->
                val scout = scoutFolders
                if (scout?.sliceId(collectionId, folderId) != null) {
                    found.copy(title = scout.displayTitle(folderId, found.title))
                } else found
            }

            // A theme reference is a navigation slot, not a provider query. No flattening,
            // automatic publication, metadata request, or mixed-source execution.
            if (folder?.sources?.any { it is ScoutThemeCollectionSource } == true) {
                if (filterOwner == null || !collectionsDataStore.collectionOwnerCurrent(filterOwner) ||
                    collections.none { it.id == collectionId }) {
                    _uiState.update { it.copy(folder = null,tabs = emptyList(),isLoading = false) }
                    return@launch
                }
                themeReferenceOwner = filterOwner
                _uiState.update { it.copy(folder = folder,collectionTitle = collection?.title.orEmpty(),
                    tabs = emptyList(),isLoading = false) }
                return@launch
            }

            val personalOwner = owner?.takeIf { collection != null && collections.any { c -> c.id == collectionId } && personalCollections?.owner() == it }
            if (owner != null && personalCollections?.owner() != owner) return@launch
            val hasPersonal = personalOwner != null && folder != null
            if (folder == null || (folder.sources.isEmpty() && !hasPersonal && personalOwner == null)) {
                _uiState.update {
                    it.copy(
                        folder = folder,
                        collectionTitle = collection?.title ?: "",
                        collectionBackdrop = collection?.backdropImageUrl,
                        signatureDynamicHero = collection?.signatureDynamicHero == true,
                        signatureDescription = collection?.signatureDescription,
                        signatureLogoUrl = collection?.signatureLogoUrl,
                        viewMode = collection?.viewMode ?: FolderViewMode.TABBED_GRID,
                        isLoading = false
                    )
                }
                return@launch
            }

            val addons = addonRepository.getInstalledAddons().first().enabledAddons() + serverCatalog.addons.first()
            val homeLayout = layoutPreferenceDataStore.selectedLayout.first()
            val homeImdbRatingsVisibility = layoutPreferenceDataStore.homeImdbRatingsVisibility.first()
            val posterLabelsEnabled = layoutPreferenceDataStore.posterLabelsEnabled.first()
            val catalogAddonNameEnabled = layoutPreferenceDataStore.catalogAddonNameEnabled.first()
            val catalogTypeSuffixEnabled = layoutPreferenceDataStore.catalogTypeSuffixEnabled.first()
            val hideUnreleasedContent = layoutPreferenceDataStore.hideUnreleasedContent.first()
            val showFullReleaseDate = layoutPreferenceDataStore.showFullReleaseDate.first()
            val contentCardFormat = collection?.contentCardFormat ?: CollectionCardFormat.INHERIT
            val modernLandscapePosters = contentCardFormat.resolveLandscape(layoutPreferenceDataStore.landscapePosterScope.first().onAllScreens)
            val modernFullScreenBackdrop = layoutPreferenceDataStore.modernHeroFullScreenBackdropEnabled.first()
            val alwaysShowLandscapeClearlogo = layoutPreferenceDataStore.alwaysShowLandscapeClearlogo.first()
            val focusedPosterBackdropExpandEnabled = layoutPreferenceDataStore.focusedPosterBackdropExpandEnabled.first()
            val focusedPosterBackdropExpandDelaySeconds = layoutPreferenceDataStore.focusedPosterBackdropExpandDelaySeconds.first()
            val focusedPosterBackdropTrailerEnabled = layoutPreferenceDataStore.focusedPosterBackdropTrailerEnabled.first()
            val focusedPosterBackdropTrailerMuted = layoutPreferenceDataStore.focusedPosterBackdropTrailerMuted.first()
            val focusedPosterBackdropTrailerPlaybackTarget =
                layoutPreferenceDataStore.focusedPosterBackdropTrailerPlaybackTarget.first()
            val classicFocusGradientEnabled = layoutPreferenceDataStore.classicFocusGradientEnabled.first()
            val posterCardWidthDp = layoutPreferenceDataStore.posterCardWidthDp.first()
            val posterCardHeightDp = layoutPreferenceDataStore.posterCardHeightDp.first()
            val posterCardCornerRadiusDp = layoutPreferenceDataStore.posterCardCornerRadiusDp.first()
            val viewMode = collection?.viewMode ?: FolderViewMode.TABBED_GRID
            val showAll = !viewMode.usesShowcase &&
                (collection?.showAllTab ?: true) && folder.sources.size + (if (hasPersonal) 1 else 0) >= 2
            val useShimmerPlaceholders = viewMode == FolderViewMode.FOLLOW_LAYOUT &&
                (homeLayout == HomeLayout.MODERN || homeLayout == HomeLayout.CLASSIC)

            val sourceTabs = folder.sources.map { source ->
                val (name, typeLabel, rawType) = when (source) {
                    is AddonCatalogCollectionSource -> {
                        val addon = addons.find { it.id == source.addonId }
                        val catalog = addon?.catalogs?.findCollectionCatalog(source.type, source.catalogId)
                            ?: addon?.catalogs?.findCollectionCatalog(source.type, source.catalogId.substringBefore(","))
                            ?: addons.firstNotNullOfOrNull { a -> a.catalogs.findCollectionCatalog(source.type, source.catalogId) }
                        val labels = buildAddonTabLabels(source, catalog?.name)
                        Triple(labels.first, labels.second, catalog?.apiType ?: source.type)
                    }
                    is ScoutThemeCollectionSource -> error("Theme reference is not a source tab")
                    is TmdbCollectionSource -> Triple(source.title, buildTmdbTypeLabel(source), source.mediaType.value.toCollectionRawType())
                    is TraktCollectionSource -> Triple(source.title, buildTraktTypeLabel(source), source.mediaType.value.toCollectionRawType())
                }
                // Generate placeholder CatalogRow with shimmer items for Modern/Classic follow-layout
                val placeholderRow = if (useShimmerPlaceholders) {
                    val (placeholderAddonId, placeholderCatalogId, placeholderBaseUrl) = when (source) {
                        is AddonCatalogCollectionSource -> {
                            val baseUrl = addons.find { it.id == source.addonId }?.baseUrl ?: ""
                            Triple(source.addonId, source.catalogId, baseUrl)
                        }
                        is ScoutThemeCollectionSource -> error("Theme reference is not a provider")
                        is TmdbCollectionSource -> Triple("tmdb", buildTmdbSourceKey(source), "")
                        is TraktCollectionSource -> Triple("trakt", buildTraktSourceKey(source), "")
                    }
                    val apiType = rawType.ifBlank { "movie" }
                    val fakeItems = (0 until 8).map { i ->
                        MetaPreview(
                            id = "__placeholder_${placeholderCatalogId}_$i",
                            type = com.nuvio.tv.domain.model.ContentType.fromString(apiType),
                            rawType = apiType,
                            name = " ",
                            poster = PLACEHOLDER_IMAGE_URL,
                            posterShape = com.nuvio.tv.domain.model.PosterShape.POSTER,
                            background = null,
                            logo = null,
                            description = null,
                            releaseInfo = " ",
                            imdbRating = null,
                            genres = emptyList()
                        )
                    }
                    CatalogRow(
                        addonId = placeholderAddonId,
                        addonName = "",
                        addonBaseUrl = placeholderBaseUrl,
                        catalogId = placeholderCatalogId,
                        catalogName = name,
                        type = com.nuvio.tv.domain.model.ContentType.fromString(apiType),
                        rawType = apiType,
                        items = fakeItems,
                        isLoading = true,
                        hasMore = false
                    )
                } else null
                FolderTab(label = name, typeLabel = typeLabel, rawType = rawType, source = source, catalogRow = placeholderRow, isLoading = true)
            }

            if (owner != null && personalCollections?.owner() != owner) return@launch
            val aliases = if (personalOwner != null) personalCollections?.aliases(personalOwner).orEmpty() else emptyMap()
            if (owner != null && personalCollections?.owner() != owner) return@launch
            val personalTabs = if (hasPersonal) listOf(FolderTab(label = appContext.getString(R.string.danplus_personal_titles), isPersonalTab = true)) else emptyList()
            val tabs = if (showAll) {
                listOf(
                    FolderTab(
                        label = appContext.getString(com.nuvio.tv.R.string.collections_tab_all),
                        typeLabel = appContext.getString(com.nuvio.tv.R.string.collections_tab_combined),
                        isLoading = true,
                        isAllTab = true
                    )
                ) + sourceTabs + personalTabs
            } else {
                sourceTabs + personalTabs
            }

            val destinationOwner = filterOwner?.takeIf {
                scoutSliceId == null && collections.any { saved -> saved.id == collectionId }
            }
            val globalWatchedFilter = destinationOwner?.let {
                layoutPreferenceDataStore.watchedTitlesModeForProfile(it.profileId).first().collectionWatchedFilter()
            } ?: CollectionWatchedFilter.ALL
            if (filterOwner != null && !collectionsDataStore.collectionOwnerCurrent(filterOwner)) return@launch
            if (scoutSliceId != null && !scoutThemeOwnerCurrent()) return@launch
            watchedFilterOwner = destinationOwner
            val sourceKeys = if (destinationOwner == null) emptyList() else folder.sources.map(collectionsDataStore::sourceIdentity)
            val sourceCounts = sourceKeys.groupingBy { it }.eachCount()
            val editableSources = folder.sources.zip(sourceKeys).filter { (_, key) -> sourceCounts[key] == 1 }.toMap()
            _uiState.update {
                it.copy(
                    folder = folder,
                    collectionTitle = collection?.title ?: "",
                    collectionBackdrop = collection?.backdropImageUrl,
                    signatureDynamicHero = collection?.signatureDynamicHero == true,
                    signatureDescription = collection?.signatureDescription,
                    signatureLogoUrl = collection?.signatureLogoUrl,
                    viewMode = viewMode,
                    homeLayout = homeLayout,
                    homeImdbRatingsVisibility = homeImdbRatingsVisibility,
                    posterLabelsEnabled = posterLabelsEnabled,
                    catalogAddonNameEnabled = catalogAddonNameEnabled,
                    catalogTypeSuffixEnabled = catalogTypeSuffixEnabled,
                    hideUnreleasedContent = hideUnreleasedContent,
                    showFullReleaseDate = showFullReleaseDate,
                    modernLandscapePostersEnabled = modernLandscapePosters,
                    contentCardFormat = contentCardFormat,
                    modernHeroFullScreenBackdropEnabled = modernFullScreenBackdrop,
                    alwaysShowLandscapeClearlogo = alwaysShowLandscapeClearlogo,
                    focusedPosterBackdropExpandEnabled = focusedPosterBackdropExpandEnabled,
                    focusedPosterBackdropExpandDelaySeconds = focusedPosterBackdropExpandDelaySeconds,
                    focusedPosterBackdropTrailerEnabled = focusedPosterBackdropTrailerEnabled &&
                        AppFeaturePolicy.inAppTrailerPlaybackEnabled,
                    focusedPosterBackdropTrailerMuted = focusedPosterBackdropTrailerMuted,
                    focusedPosterBackdropTrailerPlaybackTarget = focusedPosterBackdropTrailerPlaybackTarget,
                    classicFocusGradientEnabled = classicFocusGradientEnabled && homeLayout == HomeLayout.CLASSIC,
                    posterCardWidthDp = posterCardWidthDp,
                    posterCardHeightDp = posterCardHeightDp,
                    posterCardCornerRadiusDp = posterCardCornerRadiusDp,
                    tabs = tabs.map { tab -> tab.copy(filterSource = tab.source?.let(editableSources::get)) },
                    personalOwner = personalOwner,
                    personalAliases = aliases,
                    personalCollectionFilter = collection?.watchedFilter,
                    personalFolderFilter = folder.watchedFilter,
                    watchedFilterEnabled = watchedFilterOwner != null,
                    // Use the persisted hierarchy until an explicit choice in this screen.
                    displayWatchFilter = null,
                    globalWatchedFilter = globalWatchedFilter,
                    isLoading = false
                )
            }
            watchedFilterOwner?.let(::observeDestinationFilters)

            // The offset for source tab indices when "All" tab is present
            val tabOffset = if (showAll) 1 else 0

            // Immediately build shimmer placeholders for FOLLOW_LAYOUT mode
            rebuildFollowLayoutState()

            folder.sources.forEachIndexed { index, source ->
                loadSourceForTab(index + tabOffset, source)
            }
            if (personalOwner != null && hasPersonal) loadPersonalTab(personalOwner, folder)
        }
    }

    private fun observeWatchedFilters() {
        viewModelScope.launch {
            collectionsDataStore.collectionOwnerChanges().collect { owner ->
                if (scoutThemeOwner?.let { it != owner || !scoutThemeOwnerCurrent() } == true) invalidateScoutTheme()
                if (themeReferenceOwner?.let { it != owner || !collectionsDataStore.collectionOwnerCurrent(it) } == true) {
                    themeReferenceOwner = null
                    _uiState.update { it.copy(folder = null,tabs = emptyList(),isLoading = false) }
                }
                val previous = watchedFilterOwner
                if (previous != null && owner != previous && !collectionsDataStore.collectionOwnerCurrent(previous)) {
                    watchedFilterOwner = null
                    personalFilterJob?.cancel()
                    _uiState.update { it.copy(
                        watchedFilterEnabled = false, watchedFilterFailed = false, folder = null, tabs = emptyList(),
                        movieWatchedStatus = emptyMap(), followLayoutHomeState = null
                    ) }
                }
            }
        }
    }

    private fun observeDestinationFilters(owner: CollectionOwner) {
        viewModelScope.launch {
            combine(
                collectionsDataStore.collectionsForProfile(owner.profileId),
                layoutPreferenceDataStore.watchedTitlesModeForProfile(owner.profileId)
            ) { collections, mode -> collections to mode.collectionWatchedFilter() }
                .collect { (collections, global) ->
                    if (watchedFilterOwner != owner || !collectionsDataStore.collectionOwnerCurrent(owner)) return@collect
                    val collection = collections.singleOrNull { it.id == collectionId }
                    val folder = collection?.folders?.singleOrNull { it.id == folderId }
                    val before = _uiState.value.folder
                    if (collection == null || folder == null || before == null || before.sources != folder.sources) {
                        watchedFilterOwner = null
                        personalFilterJob?.cancel()
                        _uiState.update { it.copy(watchedFilterEnabled = false, folder = null, tabs = emptyList(),
                            followLayoutHomeState = null) }
                        return@collect
                    }
                    _uiState.update { it.copy(
                        folder = before.copy(sourceWatchedFilters = folder.sourceWatchedFilters, loadedTitleOrder = folder.loadedTitleOrder),
                        personalCollectionFilter = collection.watchedFilter, personalFolderFilter = folder.watchedFilter,
                        globalWatchedFilter = global
                    ) }
                    rebuildFollowLayoutState()
                }
        }
    }

    private fun loadPersonalTab(owner: PersonalCollectionOwner, folder: CollectionFolder) {
        val access = personalCollections ?: return
        personalTabJob?.cancel()
        personalTabJob = viewModelScope.launch {
            try {
                val items = access.previews(owner, folder)
                val aliases = access.aliases(owner)
                ensureActive()
                if (access.owner() != owner || _uiState.value.personalOwner != owner ||
                    !sameManualTitleMembership(_uiState.value.folder?.manualTitles.orEmpty(),folder.manualTitles)) return@launch
                val label = appContext.getString(R.string.danplus_personal_titles)
                val row = CatalogRow(addonId = "danplus-personal", addonName = "DanPlus",
                    addonBaseUrl = "", catalogId = "personal:" + collectionId + ":" + folderId,
                    catalogName = label, type = com.nuvio.tv.domain.model.ContentType.MOVIE,
                    items = items, hasMore = false)
                _uiState.update { state ->
                    state.copy(personalAliases = aliases, tabs = state.tabs.map { tab ->
                        if (tab.isPersonalTab) tab.copy(catalogRow = row.filteredForRelease(state.hideUnreleasedContent),
                            isLoading = false, error = null) else tab
                    })
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (access.owner() == owner && _uiState.value.personalOwner == owner &&
                    sameManualTitleMembership(_uiState.value.folder?.manualTitles.orEmpty(),folder.manualTitles)) {
                    _uiState.update { state -> state.copy(tabs = state.tabs.map { tab ->
                        if (tab.isPersonalTab) tab.copy(isLoading = false, error = appContext.getString(R.string.danplus_personal_failed)) else tab
                    }) }
                }
            }
            rebuildAllTab()
            rebuildFollowLayoutState()
        }
    }

    private fun observePersonalCollections() {
        val access = personalCollections ?: return
        viewModelScope.launch {
            access.changes.collectLatest {
                val owner = _uiState.value.personalOwner
                if (owner != null && access.owner() != owner) {
                    personalTabJob?.cancel()
                    personalFilterJob?.cancel()
                    // Never publish the old owner's collection after a profile change.
                    _uiState.update { it.copy(personalOwner = null, folder = null, tabs = emptyList(),
                        movieWatchedStatus = emptyMap(), personalIncompleteKeys = emptySet(), personalAliases = emptyMap(), followLayoutHomeState = null) }
                }
            }
        }
        // Positive evidence of an unfinished title only; an absent record is not proof.
        viewModelScope.launch {
            combine(watchProgressRepository.allProgress, watchProgressRepository.observeRemoteProgressLoaded()) { progress, ready ->
                if (!ready) emptySet() else progress.filter { it.isInProgress() }.mapTo(mutableSetOf()) {
                    homeItemStatusKey(it.contentId, it.contentType)
                }
            }.collectLatest { keys ->
                val owner = _uiState.value.personalOwner
                if (owner != null && access.owner() == owner) {
                    _uiState.update { it.copy(personalIncompleteKeys = keys) }
                    rebuildFollowLayoutState()
                }
            }
        }
        viewModelScope.launch {
            _uiState.map { it.personalOwner }.distinctUntilChanged().collectLatest { owner ->
                if (owner == null) return@collectLatest
                collectionsDataStore.collectionsForProfile(owner.id).collect { collections ->
                    val state = _uiState.value
                    if (state.personalOwner != owner || access.owner() != owner) return@collect
                    val collection = collections.find { it.id == collectionId }
                    val folder = collection?.folders?.find { it.id == folderId }
                    val before = state.folder
                    if (collection == null || folder == null || before == null || folder.sources != before.sources) {
                        // Source topology changed or the destination was removed. Require a fresh entry.
                        personalTabJob?.cancel()
                        personalFilterJob?.cancel()
                        posterOptions.dismiss()
                        _uiState.update { it.copy(personalOwner = null, folder = null, tabs = emptyList(),
                            movieWatchedStatus = emptyMap(), personalIncompleteKeys = emptySet(), personalAliases = emptyMap(),
                            followLayoutHomeState = null) }
                        return@collect
                    }
                    _uiState.update { current ->
                        val retained = folder.manualTitles.mapTo(hashSetOf()) {
                            com.nuvio.tv.domain.model.CollectionPersonalTitles.canonical(it.ref, current.personalAliases)
                        }
                        val tabs = if (folder.manualTitles != before.manualTitles) current.tabs.map { tab ->
                            if (!tab.isPersonalTab) tab else tab.copy(catalogRow = tab.catalogRow?.let { row ->
                                row.copy(items = row.items.filter { item -> personalIdentity(item, current.personalAliases) in retained })
                            })
                        } else current.tabs
                        current.copy(folder = folder, personalCollectionFilter = collection.watchedFilter,
                            personalFolderFilter = folder.watchedFilter, tabs = tabs)
                    }
                    if (!sameManualTitleMembership(folder.manualTitles,before.manualTitles) && state.tabs.any { it.isPersonalTab }) {
                        // The current folder snapshot is published before any new metadata request.
                        loadPersonalTab(owner, folder)
                    }
                    rebuildAllTab()
                    rebuildFollowLayoutState()
                }
            }
        }
    }

    internal fun showPosterOptions(item: MetaPreview, addonBaseUrl: String?) {
        posterOptions.showWithCollectionEvidence(item, addonBaseUrl) {
            val state = _uiState.value
            val owner = state.personalOwner ?: return@showWithCollectionEvidence null
            val folder = state.folder ?: return@showWithCollectionEvidence null
            if (personalCollections?.owner() != owner) return@showWithCollectionEvidence null
            val observed = state.tabs.filter { !it.isAllTab && !it.isPersonalTab && !it.isLoading }
                .flatMap { it.catalogRow?.takeUnless { row -> row.isLoading }?.items.orEmpty() }
                .mapNotNull(::collectionTitleRef)
            PersonalCollectionEvidence(owner, collectionId, folderId, folder.sources, observed)
        }
    }

    internal fun saveManualFolderOrder(expectedOwner: PersonalCollectionOwner, expectedOrder: CollectionLoadedOrder?,
        expected: List<com.nuvio.tv.domain.model.CollectionManualTitle>,
        ordered: List<com.nuvio.tv.domain.model.CollectionTitleRef>) {
        val owner = watchedFilterOwner ?: return
        val state = _uiState.value
        if (!com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED ||
            state.personalOwner != expectedOwner || personalCollections?.owner() != expectedOwner ||
            state.folder?.loadedTitleOrder != expectedOrder || state.folder?.manualTitles != expected ||
            !collectionsDataStore.collectionOwnerCurrent(owner) || personalFilterJob?.isActive == true) return
        if (expectedOrder == CollectionLoadedOrder.MANUAL && expected.map { it.ref } == ordered) return
        personalFilterJob = viewModelScope.launch {
            _uiState.update { it.copy(watchedFilterFailed = false) }
            try {
                check(collectionsDataStore.editPersonalTitles(owner.profileId,owner.selectionRevision,collectionId,folderId,
                    CollectionPersonalEdit.ReorderManualTitles(owner,expectedOrder,expected,ordered)) {
                    personalCollections?.owner() == expectedOwner && _uiState.value.personalOwner == expectedOwner
                })
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (watchedFilterOwner == owner && collectionsDataStore.collectionOwnerCurrent(owner))
                    _uiState.update { it.copy(watchedFilterFailed = true) }
            }
        }
    }

    internal fun setPersonalFolderOrder(expected: CollectionLoadedOrder?, order: CollectionLoadedOrder) {
        if (order == CollectionLoadedOrder.MANUAL) return
        val owner = watchedFilterOwner ?: return
        val state = _uiState.value
        val personalOwner = state.personalOwner ?: return
        val requested = order.takeUnless { it == CollectionLoadedOrder.ORIGINAL }
        if (state.folder?.loadedTitleOrder != expected || expected == requested ||
            !com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED ||
            personalCollections?.owner() != personalOwner || !collectionsDataStore.collectionOwnerCurrent(owner) ||
            personalFilterJob?.isActive == true) return
        personalFilterJob = viewModelScope.launch {
            _uiState.update { it.copy(watchedFilterFailed = false) }
            try {
                check(collectionsDataStore.editPersonalTitles(owner.profileId,owner.selectionRevision,collectionId,folderId,
                    CollectionPersonalEdit.SetLoadedTitleOrder(owner,expected,requested)) {
                    personalCollections?.owner() == personalOwner && _uiState.value.personalOwner == personalOwner
                })
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (watchedFilterOwner == owner && collectionsDataStore.collectionOwnerCurrent(owner))
                    _uiState.update { it.copy(watchedFilterFailed = true) }
            }
        }
    }

    internal fun cyclePersonalFilter(folderOnly: Boolean, source: CollectionSourceIdentity? = null) {
        val owner = watchedFilterOwner ?: return
        val state = _uiState.value
        if (!collectionsDataStore.collectionOwnerCurrent(owner) || personalFilterJob?.isActive == true) return
        if (source != null && state.tabs.none { it.filterSource == source }) return
        val old = when {
            source != null -> state.folder?.sourceWatchedFilters?.get(source)
            folderOnly -> state.personalFolderFilter
            else -> state.personalCollectionFilter
        }
        val next = when (old) {
            null -> com.nuvio.tv.domain.model.CollectionWatchedFilter.ALL
            com.nuvio.tv.domain.model.CollectionWatchedFilter.ALL -> com.nuvio.tv.domain.model.CollectionWatchedFilter.WATCHED
            com.nuvio.tv.domain.model.CollectionWatchedFilter.WATCHED -> com.nuvio.tv.domain.model.CollectionWatchedFilter.UNWATCHED
            com.nuvio.tv.domain.model.CollectionWatchedFilter.UNWATCHED -> null
        }
        personalFilterJob = viewModelScope.launch {
            _uiState.update { it.copy(watchedFilterFailed = false) }
            try {
                check(collectionsDataStore.editPersonalTitles(
                    owner.profileId, owner.selectionRevision, collectionId, folderId.takeIf { folderOnly },
                    CollectionPersonalEdit.SetWatchedFilter(owner, source, old, next)
                ))
            }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (watchedFilterOwner == owner && collectionsDataStore.collectionOwnerCurrent(owner)) {
                    _uiState.update { it.copy(watchedFilterFailed = true) }
                }
            }
        }
    }

    private fun rebuildAllTab() {
        val state = _uiState.value
        if (!hasAllTab) return
        val sourceTabs = state.tabs.drop(1) // skip the All tab
        val anyLoading = sourceTabs.any { tab ->
            tab.catalogRow?.isLoading == true || tab.isLoading
        }
        // Only include real loaded rows (exclude placeholder shimmer rows)
        val loadedRows = sourceTabs.mapNotNull { tab ->
            tab.catalogRow?.takeIf { scoutSliceId != null || !it.isLoading }
        }

        if (loadedRows.isEmpty()) return

        val currentAllRow = state.tabs.getOrNull(0)?.catalogRow

        if (state.personalOwner == null && scoutSliceId == null && anyLoading && currentAllRow != null && currentAllRow.items.isNotEmpty()) {
            _uiState.update { s ->
                val tabs = s.tabs.toMutableList()
                tabs[0] = tabs[0].copy(
                    isLoading = false,
                    catalogRow = currentAllRow.copy(isLoading = true)
                )
                s.copy(tabs = tabs)
            }
            return
        }

        // All pending loads completed — compute the new batch of items via round-robin
        // and APPEND them to the existing ALL tab content (stable scroll position).
        val mergedItems = roundRobinMerge(loadedRows.map { it.items })
        val existingItems = currentAllRow?.items.orEmpty()
        val existingIds = existingItems.mapTo(mutableSetOf()) { it.apiType to it.id }
        val newItems = mergedItems.filter { (it.apiType to it.id) !in existingIds }
        val finalItems = when {
            state.personalOwner != null || state.watchedFilterEnabled -> {
                val manual = sourceTabs.filter { it.isPersonalTab && !it.isLoading }.flatMap { it.catalogRow?.items.orEmpty() }
                val automatic = personalRoundRobinRows(sourceTabs.filterNot { it.isPersonalTab }.mapNotNull { tab ->
                    tab.catalogRow?.takeUnless { it.isLoading }?.let {
                        if (state.personalOwner != null) personalAutomaticRow(it, state.folder, state.personalAliases) else it
                    }
                }, state.personalAliases)
                // Keep existing real rows during pagination; do not drop other sources while one loads.
                val pendingRows = sourceTabs.filterNot { it.isPersonalTab }.mapNotNull { tab ->
                    tab.catalogRow?.takeIf { it.isLoading && it.items.isNotEmpty() }?.let {
                        if (state.personalOwner != null) personalAutomaticRow(it,state.folder,state.personalAliases) else it
                    }
                }
                personalMergedItems(existingItems, manual, automatic + personalRoundRobinRows(pendingRows,state.personalAliases), state.personalAliases)
            }
            scoutSliceId != null -> mergedItems
            else -> existingItems + newItems
        }

        val templateRow = loadedRows.first()
        val hasMore = sourceTabs.any { tab -> tab.catalogRow?.hasMore == true }
        val mergedRow = templateRow.copy(
            catalogName = "All",
            items = finalItems,
            hasMore = hasMore,
            isLoading = false
        )

        _uiState.update { s ->
            val tabs = s.tabs.toMutableList()
            tabs[0] = tabs[0].copy(
                catalogRow = mergedRow,
                isLoading = false
            )
            s.copy(tabs = tabs)
        }
    }

    private fun rebuildFollowLayoutState() {
        val state = _uiState.value
        if (state.viewMode != FolderViewMode.FOLLOW_LAYOUT) return
        val sourceTabs = state.tabs.filter { !it.isAllTab }
        val loadedRows = sourceTabs.mapNotNull { it.catalogRow }
        val useShimmer = state.homeLayout == HomeLayout.MODERN || state.homeLayout == HomeLayout.CLASSIC

        // Build rows including placeholder shimmer rows for tabs still loading (Modern/Classic)
        val rawRows = if (useShimmer) {
            sourceTabs.map { tab ->
                if (tab.catalogRow != null) {
                    tab.catalogRow
                } else if (tab.isLoading) {
                    // Generate a placeholder CatalogRow with shimmer items
                    val (phAddonId, phCatalogId, phBaseUrl) = when (val src = tab.source) {
                        is AddonCatalogCollectionSource -> Triple(src.addonId, src.catalogId, "")
                        is TmdbCollectionSource -> Triple("tmdb", buildTmdbSourceKey(src), "")
                        is TraktCollectionSource -> Triple("trakt", buildTraktSourceKey(src), "")
                        else -> Triple("placeholder", tab.label, "")
                    }
                    val apiType = tab.rawType.ifBlank { "movie" }
                    val fakeItems = (0 until 8).map { i ->
                        MetaPreview(
                            id = "__placeholder_${phCatalogId}_$i",
                            type = com.nuvio.tv.domain.model.ContentType.fromString(apiType),
                            rawType = apiType,
                            name = " ",
                            poster = PLACEHOLDER_IMAGE_URL,
                            posterShape = com.nuvio.tv.domain.model.PosterShape.POSTER,
                            background = null,
                            logo = null,
                            description = null,
                            releaseInfo = " ",
                            imdbRating = null,
                            genres = emptyList()
                        )
                    }
                    CatalogRow(
                        addonId = phAddonId,
                        addonName = "",
                        addonBaseUrl = phBaseUrl,
                        catalogId = phCatalogId,
                        catalogName = tab.label,
                        type = com.nuvio.tv.domain.model.ContentType.fromString(apiType),
                        rawType = apiType,
                        items = fakeItems,
                        isLoading = true,
                        hasMore = false
                    )
                } else {
                    null // error state or other – skip
                }
            }.filterNotNull()
        } else {
            loadedRows
        }

        val allRows = rawRows.map { row ->
            val tab = sourceTabs.firstOrNull { it.catalogRow === row }
            state.personalDisplayRow(row, automatic = tab?.isPersonalTab != true, source = tab?.filterSource,
                placeholder = row.isLoading && tab?.isLoading != false)
                .forCollectionFormat(state.contentCardFormat)
        }
        if (allRows.isEmpty()) return

        val homeRows = allRows.map { HomeRow.Catalog(it) }
        // Only include real (non-placeholder) rows in grid items
        val realRows = allRows.filter { !it.isLoading }
        val gridItems = buildList<GridItem> {
            realRows.forEach { row ->
                add(GridItem.SectionDivider(
                    catalogName = row.catalogName,
                    catalogId = row.catalogId,
                    addonBaseUrl = row.addonBaseUrl,
                    addonId = row.addonId,
                    type = row.apiType
                ))
                row.items.forEach { item ->
                    add(GridItem.Content(
                        item = item,
                        addonBaseUrl = row.addonBaseUrl,
                        catalogId = row.catalogId,
                        catalogName = row.catalogName
                    ))
                }
                if (row.hasMore && !row.isLoading) {
                    add(GridItem.SeeAll(
                        catalogId = row.catalogId,
                        addonId = row.addonId,
                        addonBaseUrl = row.addonBaseUrl,
                        type = row.apiType
                    ))
                }
            }
        }

        val anyLoading = sourceTabs.any { it.isLoading }

        // Build modern presentation off the main thread to avoid jank.
        val needsModernPresentation = _uiState.value.homeLayout == HomeLayout.MODERN
        if (needsModernPresentation) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
                val tmdbSettings = tmdbSettingsDataStore.settings.first()
                val currentHomeLayout = _uiState.value.homeLayout
                val tmdbEnabledForModern = tmdbSettings.enabled &&
                    (currentHomeLayout != HomeLayout.MODERN || tmdbSettings.modernHomeEnabled)
                val externalMetaEnabled = layoutPreferenceDataStore.preferExternalMetaAddonDetail.first()
                val computedHeroEnrichmentEnabled = tmdbEnabledForModern || externalMetaEnabled
                val modernPresentation = buildModernHomePresentation(
                    input = ModernHomePresentationInput(
                        homeRows = homeRows,
                        catalogRows = allRows,
                        continueWatchingItems = emptyList(),
                        upcomingItems = emptyList(),
                        useLandscapePosters = state.modernLandscapePostersEnabled,
                        showCatalogTypeSuffix = state.catalogTypeSuffixEnabled,
                        showFullReleaseDate = state.showFullReleaseDate,
                        showImdbRatings = state.homeImdbRatingsVisibility.showRatings,
                        localeTag = com.nuvio.tv.LocaleCache.localeTag
                    ),
                    cache = modernCarouselRowBuildCache,
                    context = appContext
                )
                _uiState.update { s ->
                    if ((state.watchedFilterEnabled || state.personalOwner != null) &&
                        (s.vitrineFacets != state.vitrineFacets || s.displayWatchFilter != state.displayWatchFilter || s.watchedFilterEnabled != state.watchedFilterEnabled || s.globalWatchedFilter != state.globalWatchedFilter ||
                            s.personalOwner != state.personalOwner || s.tabs != state.tabs || s.personalFolderFilter != state.personalFolderFilter ||
                            s.personalCollectionFilter != state.personalCollectionFilter || s.movieWatchedStatus != state.movieWatchedStatus ||
                            s.personalIncompleteKeys != state.personalIncompleteKeys || s.personalAliases != state.personalAliases || s.folder != state.folder)
                    ) return@update s
                    val homeState = HomeUiState(
                        catalogRows = allRows,
                        homeRows = homeRows,
                        gridItems = gridItems,
                        heroItems = emptyList(),
                        heroSectionEnabled = false,
                        isLoading = anyLoading,
                        homeLayout = s.homeLayout,
                        homeImdbRatingsVisibility = s.homeImdbRatingsVisibility,
                        posterLabelsEnabled = if (s.homeLayout == HomeLayout.MODERN) false else s.posterLabelsEnabled,
                        modernLandscapePostersEnabled = s.modernLandscapePostersEnabled,
                        modernHeroFullScreenBackdropEnabled = s.modernHeroFullScreenBackdropEnabled,
                        alwaysShowLandscapeClearlogo = s.alwaysShowLandscapeClearlogo,
                        catalogAddonNameEnabled = s.catalogAddonNameEnabled,
                        catalogTypeSuffixEnabled = s.catalogTypeSuffixEnabled,
                        focusedPosterBackdropExpandEnabled = s.focusedPosterBackdropExpandEnabled,
                        focusedPosterBackdropExpandDelaySeconds = s.focusedPosterBackdropExpandDelaySeconds,
                        focusedPosterBackdropTrailerEnabled = s.focusedPosterBackdropTrailerEnabled,
                        focusedPosterBackdropTrailerMuted = s.focusedPosterBackdropTrailerMuted,
                        focusedPosterBackdropTrailerPlaybackTarget = s.focusedPosterBackdropTrailerPlaybackTarget,
                        posterCardWidthDp = s.posterCardWidthDp,
                        posterCardHeightDp = s.posterCardHeightDp,
                        posterCardCornerRadiusDp = s.posterCardCornerRadiusDp,
                        hideUnreleasedContent = s.hideUnreleasedContent,
                        showFullReleaseDate = s.showFullReleaseDate,
                        movieWatchedStatus = s.movieWatchedStatus,
                        heroEnrichmentEnabled = computedHeroEnrichmentEnabled,
                        classicFocusGradientEnabled = s.classicFocusGradientEnabled,
                        mdbListShowOnHero = currentMdbListSettings?.showOnHero ?: false,
                        mdbListRatingOrder = currentMdbListSettings?.enabledRatingOrder() ?: com.nuvio.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER
                    )
                    s.copy(followLayoutHomeState = homeState.copy(modernHomePresentation = modernPresentation))
                }
                scheduleMdbBatchPrefetch()
            }
        } else {
            _uiState.update { s ->
                val homeState = HomeUiState(
                    catalogRows = allRows,
                    homeRows = homeRows,
                    gridItems = gridItems,
                    heroItems = emptyList(),
                    heroSectionEnabled = false,
                    isLoading = anyLoading,
                    homeLayout = s.homeLayout,
                    homeImdbRatingsVisibility = s.homeImdbRatingsVisibility,
                    posterLabelsEnabled = s.posterLabelsEnabled,
                    modernLandscapePostersEnabled = s.modernLandscapePostersEnabled,
                    modernHeroFullScreenBackdropEnabled = s.modernHeroFullScreenBackdropEnabled,
                    alwaysShowLandscapeClearlogo = s.alwaysShowLandscapeClearlogo,
                    catalogAddonNameEnabled = s.catalogAddonNameEnabled,
                    catalogTypeSuffixEnabled = s.catalogTypeSuffixEnabled,
                    focusedPosterBackdropExpandEnabled = s.focusedPosterBackdropExpandEnabled,
                    focusedPosterBackdropExpandDelaySeconds = s.focusedPosterBackdropExpandDelaySeconds,
                    focusedPosterBackdropTrailerEnabled = s.focusedPosterBackdropTrailerEnabled,
                    focusedPosterBackdropTrailerMuted = s.focusedPosterBackdropTrailerMuted,
                    focusedPosterBackdropTrailerPlaybackTarget = s.focusedPosterBackdropTrailerPlaybackTarget,
                    posterCardWidthDp = s.posterCardWidthDp,
                    posterCardHeightDp = s.posterCardHeightDp,
                    posterCardCornerRadiusDp = s.posterCardCornerRadiusDp,
                    hideUnreleasedContent = s.hideUnreleasedContent,
                    showFullReleaseDate = s.showFullReleaseDate,
                    movieWatchedStatus = s.movieWatchedStatus,
                    heroEnrichmentEnabled = false,
                    classicFocusGradientEnabled = s.classicFocusGradientEnabled,
                    mdbListShowOnHero = currentMdbListSettings?.showOnHero ?: false,
                    mdbListRatingOrder = currentMdbListSettings?.enabledRatingOrder() ?: com.nuvio.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER
                )
                s.copy(followLayoutHomeState = homeState)
            }
            scheduleMdbBatchPrefetch()
        }
    }

    fun onFocusedRowChanged(rowKey: String?) {
        if (rowKey == null) return
        mdbLastFocusedRowKey = rowKey
        val state = _uiState.value
        if (state.viewMode != FolderViewMode.FOLLOW_LAYOUT || state.homeLayout != HomeLayout.MODERN) return
        val settings = currentMdbListSettings
        if (settings == null || !mdbListRepository.isAvailable(settings) || !settings.showOnHero) return

        val isFirst = !mdbBatchHasFired
        mdbBatchJob?.cancel()
        mdbBatchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (!isFirst) kotlinx.coroutines.delay(250)
            mdbBatchHasFired = true
            val homeState = _uiState.value.followLayoutHomeState ?: return@launch
            val allRows = homeState.modernHomePresentation.rows.list
            val focusedIdx = allRows.indexOfFirst { it.key == rowKey }
            if (focusedIdx < 0) return@launch

            val targetRowKeys = mutableListOf(rowKey)
            if (focusedIdx + 1 < allRows.size) {
                targetRowKeys.add(allRows[focusedIdx + 1].key)
            }

            val nearbyItems = targetRowKeys.flatMap { rk ->
                allRows.firstOrNull { it.key == rk }?.items?.list.orEmpty().mapNotNull { it.metaPreview }
            }
            val itemsToFetch = mdbRatingsToFetch(nearbyItems, mdbBatchNegativeIds)

            if (itemsToFetch.isEmpty()) return@launch
            val anyRated = java.util.concurrent.atomic.AtomicBoolean(false)
            val ratingOrder = settings.enabledRatingOrder()
            try {
                fetchMdbRatings(
                    items = itemsToFetch,
                    noRating = mdbBatchNegativeIds,
                    lookup = { item ->
                        val meta = com.nuvio.tv.domain.model.Meta(
                            id = item.id, type = item.type, name = item.name,
                            poster = item.poster, posterShape = item.posterShape,
                            background = item.background, logo = item.logo,
                            description = item.description, releaseInfo = item.releaseInfo,
                            imdbRating = item.imdbRating, genres = item.genres,
                            runtime = item.runtime, director = item.director,
                            cast = emptyList(), videos = emptyList(),
                            country = item.country, awards = null,
                            language = item.language, links = item.links
                        )
                        mdbListRepository.getRatingsForMeta(
                            meta = meta, fallbackItemId = item.id, fallbackItemType = item.apiType
                        )
                    },
                    onRated = { item, result ->
                        anyRated.set(true)
                        updateItemInTabs(item.id) { current ->
                            current.copy(
                                mdbListRatings = result.ratings,
                                mdbListRatingOrder = ratingOrder,
                                imdbRating = result.ratings.imdb?.toFloat() ?: current.imdbRating
                            )
                        }
                        val existing = _enrichedPreviews.value[item.id]
                        if (existing != null) {
                            val enriched = _uiState.value.tabs
                                .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == item.id } }
                            if (enriched != null) {
                                publishEnrichedPreview(item.id, enriched)
                            }
                        }
                    }
                )
            } finally {
                // Moving on cancels the batch: still show the ratings that already landed.
                if (anyRated.get()) rebuildFollowLayoutState()
            }
        }
    }

    private fun scheduleMdbBatchPrefetch() {
        val state = _uiState.value
        if (state.viewMode != FolderViewMode.FOLLOW_LAYOUT || state.homeLayout != HomeLayout.MODERN) return
        val homeState = state.followLayoutHomeState ?: return
        val rowKey = mdbLastFocusedRowKey
            ?: homeState.modernHomePresentation.rows.list.firstOrNull()?.key
            ?: return
        onFocusedRowChanged(rowKey)
    }

    private fun roundRobinMerge(lists: List<List<MetaPreview>>): List<MetaPreview> {
        val result = mutableListOf<MetaPreview>()
        val seen = mutableSetOf<Pair<String, String>>()
        val maxSize = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxSize) {
            for (list in lists) {
                val item = list.getOrNull(i) ?: continue
                if (seen.add(item.apiType to item.id)) {
                    result.add(item)
                }
            }
        }
        return result
    }

    private fun loadSourceForTab(tabIndex: Int, source: CollectionSource) {
        when (source) {
            is ScoutThemeCollectionSource -> Unit // Reference slots never load provider data.
            is AddonCatalogCollectionSource -> loadAddonCatalogForTab(tabIndex, source)
            is TmdbCollectionSource -> loadTmdbSourceForTab(tabIndex, source, page = 1, append = false)
            is TraktCollectionSource -> loadTraktSourceForTab(tabIndex, source, page = 1, append = false)
        }
    }

    private fun loadAddonCatalogForTab(tabIndex: Int, source: AddonCatalogCollectionSource) {
        val requestOwner = watchedFilterOwner
        fun requestCurrent(): Boolean = requestOwner == null ||
            (watchedFilterOwner == requestOwner && collectionsDataStore.collectionOwnerCurrent(requestOwner) &&
                _uiState.value.tabs.getOrNull(tabIndex)?.source == source)
        viewModelScope.launch {
            val addons = addonRepository.getInstalledAddons().first().enabledAddons() + serverCatalog.addons.first()
            if (!requestCurrent()) return@launch
            val addon = if (requestOwner != null) declaredCollectionAddon(addons,source.addonId)
                else addons.find { it.id == source.addonId }

            if (addon == null) {
                _uiState.update { state ->
                    val tabs = state.tabs.toMutableList()
                    if (tabIndex < tabs.size) {
                        tabs[tabIndex] = tabs[tabIndex].copy(
                            isLoading = false,
                            error = appContext.getString(R.string.addon_error_not_found)
                        )
                    }
                    state.copy(tabs = tabs)
                }
                return@launch
            }

            var catalog = if (requestOwner != null) {
                addon.catalogs.singleOrNull { it.id == source.catalogId &&
                    com.nuvio.tv.domain.model.catalogTypesMatch(it.apiType, source.type) }
            } else addon.catalogs.findCollectionCatalog(source.type, source.catalogId)
                ?: addon.catalogs.findCollectionCatalog(source.type, source.catalogId.substringBefore(","))
            // Protected destinations retain their declared source even if it is unavailable.
            // Keep legacy fallback for non-personal built-in layouts only.
            if (catalog == null && requestOwner != null) {
                _uiState.update { state ->
                    if (!requestCurrent()) return@update state
                    state.copy(tabs = state.tabs.mapIndexed { index, tab ->
                        if (index == tabIndex) tab.copy(isLoading = false,
                            error = appContext.getString(R.string.addon_error_not_found)) else tab
                    })
                }
                rebuildAllTab()
                rebuildFollowLayoutState()
                return@launch
            }
            var effectiveAddon: com.nuvio.tv.domain.model.Addon = addon
            if (catalog == null) {
                for (a in addons) {
                    val match = a.catalogs.findCollectionCatalog(source.type, source.catalogId)
                    if (match != null) {
                        effectiveAddon = a
                        catalog = match
                        break
                    }
                }
            }
            val tab = _uiState.value.tabs.getOrNull(tabIndex)
            val catalogName = catalog?.name
                ?: tab?.label?.takeIf { it.isNotBlank() }
                ?: source.catalogId

            val supportsSkip = catalog?.supportsExtra("skip") ?: false
            val skipStep = catalog?.skipStep() ?: 100
            val extraArgs = buildCatalogExtraArgs(source)

            catalogRepository.getCatalog(
                addonBaseUrl = effectiveAddon.baseUrl,
                addonId = effectiveAddon.id,
                addonName = effectiveAddon.displayName,
                catalogId = source.catalogId,
                catalogName = catalogName,
                type = catalog?.apiType ?: source.type,
                skip = 0,
                skipStep = skipStep,
                extraArgs = extraArgs,
                supportsSkip = supportsSkip,
                posterScreen = com.nuvio.tv.core.poster.CustomPosterScreen.COLLECTIONS
            ).collect { result ->
                if (!requestCurrent()) return@collect
                when (result) {
                    is NetworkResult.Success -> {
                        if (requestOwner != null && (result.data.addonId != addon.id ||
                                result.data.addonBaseUrl != addon.baseUrl || result.data.catalogId != source.catalogId ||
                                !com.nuvio.tv.domain.model.catalogTypesMatch(result.data.apiType, source.type) ||
                                result.data.extraArgs != extraArgs)) {
                            _uiState.update { state ->
                                if (!requestCurrent()) return@update state
                                state.copy(tabs = state.tabs.mapIndexed { index, tab ->
                                    if (index == tabIndex) tab.copy(isLoading = false,
                                        error = appContext.getString(R.string.addon_error_not_found)) else tab
                                })
                            }
                            rebuildAllTab()
                            rebuildFollowLayoutState()
                            return@collect
                        }
                        _uiState.update { state ->
                            val tabs = state.tabs.toMutableList()
                            if (tabIndex < tabs.size) {
                                tabs[tabIndex] = tabs[tabIndex].copy(
                                    catalogRow = result.data.filteredForRelease(state.hideUnreleasedContent),
                                    isLoading = false
                                )
                            }
                            state.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    is NetworkResult.Error -> {
                        _uiState.update { state ->
                            val tabs = state.tabs.toMutableList()
                            if (tabIndex < tabs.size) {
                                tabs[tabIndex] = tabs[tabIndex].copy(isLoading = false, error = result.message)
                            }
                            state.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    NetworkResult.Loading -> {}
                }
            }
        }
    }

    fun loadMoreItems(tabIndex: Int) {
        val state = _uiState.value
        val tab = state.tabs.getOrNull(tabIndex) ?: return

        // All tab: load more from all source tabs that still have more
        if (tab.isAllTab && hasAllTab) {
            val tabOffset = 1
            state.tabs.drop(tabOffset).forEachIndexed { index, sourceTab ->
                val sourceRow = sourceTab.catalogRow ?: return@forEachIndexed
                if (sourceRow.hasMore && !sourceRow.isLoading) {
                    loadMoreItems(index + tabOffset)
                }
            }
            return
        }

        val row = tab.catalogRow ?: return
        if (!row.hasMore || row.isLoading) return

        if (tab.source is TmdbCollectionSource) {
            loadTmdbSourceForTab(tabIndex, tab.source, page = row.currentPage + 1, append = true)
            return
        }

        if (tab.source is TraktCollectionSource) {
            loadTraktSourceForTab(tabIndex, tab.source, page = row.currentPage + 1, append = true)
            return
        }

        val pageOwner = watchedFilterOwner
        fun pageCurrent(): Boolean {
            if (pageOwner == null) return true
            if (watchedFilterOwner != pageOwner || !collectionsDataStore.collectionOwnerCurrent(pageOwner)) return false
            val currentTab = _uiState.value.tabs.getOrNull(tabIndex) ?: return false
            val current = currentTab.catalogRow ?: return false
            return currentTab.source == tab.source && sameCollectionPageOrigin(row,current) &&
                current.currentPage == row.currentPage && current.nextSkip == row.nextSkip
        }
        if (!pageCurrent()) return
        // Mark the tab's catalogRow as loading
        _uiState.update { s ->
            val tabs = s.tabs.toMutableList()
            if (tabIndex < tabs.size) {
                tabs[tabIndex] = tabs[tabIndex].copy(
                    catalogRow = row.copy(isLoading = true)
                )
            }
            s.copy(tabs = tabs)
        }
        rebuildAllTab()
        rebuildFollowLayoutState()

        viewModelScope.launch {
            val nextSkip = row.nextCatalogSkip()

            catalogRepository.getCatalog(
                addonBaseUrl = row.addonBaseUrl,
                addonId = row.addonId,
                addonName = row.addonName,
                catalogId = row.catalogId,
                catalogName = row.catalogName,
                type = row.apiType,
                skip = nextSkip,
                skipStep = row.skipStep,
                extraArgs = row.extraArgs,
                supportsSkip = row.supportsSkip,
                posterScreen = com.nuvio.tv.core.poster.CustomPosterScreen.COLLECTIONS
            ).collect { result ->
                if (!pageCurrent()) return@collect
                when (result) {
                    is NetworkResult.Success -> {
                        if (pageOwner != null && !sameCollectionPageOrigin(row,result.data)) {
                            _uiState.update { s ->
                                if (!pageCurrent()) return@update s
                                s.copy(tabs = s.tabs.mapIndexed { index, current ->
                                    if (index == tabIndex) current.copy(catalogRow = current.catalogRow?.copy(isLoading = false),
                                        error = appContext.getString(R.string.addon_error_not_found)) else current
                                })
                            }
                            rebuildAllTab()
                            rebuildFollowLayoutState()
                            return@collect
                        }
                        _uiState.update { s ->
                            val currentTab = s.tabs.getOrNull(tabIndex)
                            val currentRow = currentTab?.catalogRow ?: return@update s
                            val incomingFiltered = if (s.hideUnreleasedContent) {
                                val today = java.time.LocalDate.now()
                                result.data.items.filterNot { it.isUnreleased(today) }
                            } else {
                                result.data.items
                            }
                            val mergedRow = currentRow.mergeCatalogPage(result.data, incomingFiltered)

                            val tabs = s.tabs.toMutableList()
                            tabs[tabIndex] = tabs[tabIndex].copy(
                                catalogRow = mergedRow.copy(isLoading = false)
                            )
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    is NetworkResult.Error -> {
                        _uiState.update { s ->
                            val currentRow = s.tabs.getOrNull(tabIndex)?.catalogRow ?: return@update s
                            val tabs = s.tabs.toMutableList()
                            tabs[tabIndex] = tabs[tabIndex].copy(
                                catalogRow = currentRow.copy(isLoading = false)
                            )
                            s.copy(tabs = tabs)
                        }
                    }
                    NetworkResult.Loading -> {}
                }
            }
        }
    }

    fun loadMoreForCatalog(catalogId: String, addonId: String, type: String) {
        val state = _uiState.value
        val tabIndex = state.tabs.indexOfFirst { tab ->
            val row = tab.catalogRow ?: return@indexOfFirst false
            row.catalogId == catalogId && row.addonId == addonId && row.apiType == type
        }
        if (tabIndex >= 0) loadMoreItems(tabIndex)
    }

    internal fun locationCurrent(request: PersonalCollectionLocation): Boolean =
        com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED &&
            request.collectionId == collectionId && request.folderId == folderId &&
            request.owner == _uiState.value.personalOwner && personalCollections?.owner() == request.owner

    internal fun watchedFilterRevealCurrent(request: PersonalCollectionLocation, item: MetaPreview, origin: String): Boolean {
        if (!locationCurrent(request)) return false
        val result = watchedFilterReveal(_uiState.value,request) ?: return false
        return result.item?.id == item.id && result.item.apiType == item.apiType && result.origin == origin
    }

    internal fun requestCollectionSearchPage(owner: PersonalCollectionOwner, expected: FolderTab, index: Int): Boolean {
        val state = _uiState.value
        val filterOwner = watchedFilterOwner ?: return false
        if (!com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED ||
            state.personalOwner != owner || personalCollections?.owner() != owner ||
            !collectionsDataStore.collectionOwnerCurrent(filterOwner) ||
            nextCollectionSearchPage(state.tabs,1) != index ||
            !collectionSourcePageCurrent(expected,state.tabs.getOrNull(index),true)) return false
        loadMoreItems(index)
        return true
    }

    fun selectTab(index: Int) {
        _uiState.update { it.copy(selectedTabIndex = index) }
    }

    fun saveTabFocusState(
        tabIndex: Int,
        verticalScrollIndex: Int,
        verticalScrollOffset: Int,
        focusedItemKey: String?
    ) {
        val nextState = FolderDetailGridFocusState(
            verticalScrollIndex = verticalScrollIndex,
            verticalScrollOffset = verticalScrollOffset,
            focusedItemKey = focusedItemKey,
            hasSavedFocus = true
        )
        _tabFocusStates.update { states ->
            if (states[tabIndex] == nextState) states else states + (tabIndex to nextState)
        }
    }

    fun saveRowsFocusState(
        verticalScrollIndex: Int,
        verticalScrollOffset: Int,
        focusedRowKey: String?,
        focusedItemKeyByRow: Map<String, String>,
        catalogRowScrollStates: Map<String, Int>,
        catalogRowScrollAnchors: Map<String, String>,
        focusedRowIndex: Int = 0,
        focusedItemIndex: Int = 0
    ) {
        val nextState = com.nuvio.tv.ui.screens.home.HomeScreenFocusState(
            verticalScrollIndex = verticalScrollIndex,
            verticalScrollOffset = verticalScrollOffset,
            focusedRowKey = focusedRowKey,
            focusedItemKeyByRow = focusedItemKeyByRow,
            catalogRowScrollStates = catalogRowScrollStates,
            catalogRowScrollAnchors = catalogRowScrollAnchors,
            focusedRowIndex = focusedRowIndex,
            focusedItemIndex = focusedItemIndex,
            hasSavedFocus = true
        )
        if (_rowsFocusState.value != nextState) {
            _rowsFocusState.value = nextState
        }
    }

    fun saveFollowLayoutFocusState(
        verticalScrollIndex: Int,
        verticalScrollOffset: Int,
        focusedRowKey: String?,
        focusedItemKeyByRow: Map<String, String>,
        catalogRowScrollStates: Map<String, Int>,
        catalogRowScrollAnchors: Map<String, String>,
        focusedRowIndex: Int = 0,
        focusedItemIndex: Int = 0
    ) {
        val nextState = com.nuvio.tv.ui.screens.home.HomeScreenFocusState(
            verticalScrollIndex = verticalScrollIndex,
            verticalScrollOffset = verticalScrollOffset,
            focusedRowKey = focusedRowKey,
            focusedItemKeyByRow = focusedItemKeyByRow,
            catalogRowScrollStates = catalogRowScrollStates,
            catalogRowScrollAnchors = catalogRowScrollAnchors,
            focusedRowIndex = focusedRowIndex,
            focusedItemIndex = focusedItemIndex,
            hasSavedFocus = true
        )
        if (_followLayoutFocusState.value != nextState) {
            _followLayoutFocusState.value = nextState
        }
    }

    fun saveFollowLayoutGridFocusState(
        verticalScrollIndex: Int,
        verticalScrollOffset: Int,
        focusedItemKey: String?
    ) {
        val nextState = com.nuvio.tv.ui.screens.home.HomeScreenFocusState(
            verticalScrollIndex = verticalScrollIndex,
            verticalScrollOffset = verticalScrollOffset,
            focusedItemKey = focusedItemKey,
            hasSavedFocus = true
        )
        if (_followLayoutFocusState.value != nextState) {
            _followLayoutFocusState.value = nextState
        }
    }

    private fun loadTmdbSourceForTab(tabIndex: Int, source: TmdbCollectionSource, page: Int, append: Boolean) {
        val isScoutTheme = scoutSliceId != null
        val requestOwner = scoutThemeOwner
        val collectionOwner = watchedFilterOwner
        val expectedTab = _uiState.value.tabs.getOrNull(tabIndex) ?: return
        fun requestCurrent(): Boolean {
            if (isScoutTheme && (requestOwner == null || requestOwner != scoutThemeOwner || !scoutThemeOwnerCurrent())) return false
            if (collectionOwner != null && (watchedFilterOwner != collectionOwner ||
                !collectionsDataStore.collectionOwnerCurrent(collectionOwner))) return false
            return collectionSourcePageCurrent(expectedTab,_uiState.value.tabs.getOrNull(tabIndex),append)
        }
        if (!requestCurrent()) return
        if (append) {
            _uiState.update { s ->
                val tabs = s.tabs.toMutableList()
                val row = tabs.getOrNull(tabIndex)?.catalogRow
                if (row != null) tabs[tabIndex] = tabs[tabIndex].copy(catalogRow = row.copy(isLoading = true))
                s.copy(tabs = tabs)
            }
            rebuildAllTab()
            rebuildFollowLayoutState()
        }
        viewModelScope.launch {
            tmdbCollectionSourceResolver.resolve(source, page).collect { result ->
                if (!requestCurrent()) return@collect
                when (result) {
                    is NetworkResult.Success -> {
                        val posterPattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
                        val enabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
                        val isScout = scoutSliceId != null
                        val pageItems = if (isScout) {
                            val visible = result.data.filteredForRelease(
                                hideUnreleased = _uiState.value.hideUnreleasedContent,
                                treatMissingDateAsUnreleased = true
                            )
                            val gate = scoutRatingGate ?: return@collect
                            val limit = scoutThemeLimit
                            // Apply eligibility before storing a raw buffer that a later filter can reveal.
                            val allowed = if (limit == null) visible.items else try {
                                gate.keepFitting(limit,visible.items) { it.id to it.apiType }
                            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                            catch (_: Exception) { emptyList() }
                            if (!requestCurrent()) return@collect
                            allowed
                        } else null
                        if (!requestCurrent()) return@collect
                        val pattern = com.nuvio.tv.core.poster.patternForScreen(
                            posterPattern, com.nuvio.tv.core.poster.CustomPosterScreen.COLLECTIONS, enabledScreens
                        )
                        _uiState.update { s ->
                            val tabs = s.tabs.toMutableList()
                            val currentRow = tabs.getOrNull(tabIndex)?.catalogRow
                            val filteredData = result.data.filteredForRelease(
                                hideUnreleased = s.hideUnreleasedContent,
                                treatMissingDateAsUnreleased = true
                            )
                            val incoming = pageItems ?: filteredData.items
                            val row = if (append && currentRow != null) {
                                val existing = tabs[tabIndex].scoutUnfilteredItems ?: currentRow.items
                                val existingIds = existing.map { "${it.apiType}:${it.id}" }.toHashSet()
                                val newItems = incoming.filter { "${it.apiType}:${it.id}" !in existingIds }
                                filteredData.copy(
                                    items = existing + newItems,
                                    hasMore = filteredData.hasMore && (isScout || newItems.isNotEmpty()),
                                    isLoading = false
                                )
                            } else {
                                filteredData.copy(items = incoming)
                            }
                            if (tabIndex < tabs.size) {
                                val withArt = row.items.withCustomPosterUrls(pattern)
                                tabs[tabIndex] = tabs[tabIndex].copy(
                                    catalogRow = row.copy(items = if (isScout) scoutVisible(withArt) else withArt),
                                    isLoading = false,
                                    scoutUnfilteredItems = withArt.takeIf { isScout }
                                )
                            }
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    is NetworkResult.Error -> {
                        _uiState.update { s ->
                            val tabs = s.tabs.toMutableList()
                            val current = tabs.getOrNull(tabIndex)
                            if (current != null) {
                                tabs[tabIndex] = current.copy(
                                    isLoading = false,
                                    error = result.message,
                                    catalogRow = current.catalogRow?.copy(isLoading = false)
                                )
                            }
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    NetworkResult.Loading -> {}
                }
            }
        }
    }

    private fun loadTraktSourceForTab(tabIndex: Int, source: TraktCollectionSource, page: Int, append: Boolean) {
        val collectionOwner = watchedFilterOwner
        val expectedTab = _uiState.value.tabs.getOrNull(tabIndex) ?: return
        fun requestCurrent(): Boolean {
            if (collectionOwner != null && (watchedFilterOwner != collectionOwner ||
                !collectionsDataStore.collectionOwnerCurrent(collectionOwner))) return false
            return collectionSourcePageCurrent(expectedTab,_uiState.value.tabs.getOrNull(tabIndex),append)
        }
        if (!requestCurrent()) return
        if (append) {
            _uiState.update { s ->
                val tabs = s.tabs.toMutableList()
                val row = tabs.getOrNull(tabIndex)?.catalogRow
                if (row != null) tabs[tabIndex] = tabs[tabIndex].copy(catalogRow = row.copy(isLoading = true))
                s.copy(tabs = tabs)
            }
            rebuildAllTab()
            rebuildFollowLayoutState()
        }
        viewModelScope.launch {
            traktPublicListSourceResolver.resolve(source, page).collect { result ->
                if (!requestCurrent()) return@collect
                when (result) {
                    is NetworkResult.Success -> {
                        val posterPattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
                        val enabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
                        if (!requestCurrent()) return@collect
                        _uiState.update { s ->
                            val tabs = s.tabs.toMutableList()
                            val currentRow = tabs.getOrNull(tabIndex)?.catalogRow
                            val filteredData = result.data.filteredForRelease(
                                hideUnreleased = s.hideUnreleasedContent,
                                treatMissingDateAsUnreleased = true
                            )
                            val row = if (append && currentRow != null) {
                                val existingIds = currentRow.items.map { "${it.apiType}:${it.id}" }.toHashSet()
                                val newItems = filteredData.items.filter { "${it.apiType}:${it.id}" !in existingIds }
                                filteredData.copy(
                                    items = currentRow.items + newItems,
                                    hasMore = filteredData.hasMore && newItems.isNotEmpty(),
                                    isLoading = false
                                )
                            } else {
                                filteredData
                            }
                            if (tabIndex < tabs.size) tabs[tabIndex] = tabs[tabIndex].copy(catalogRow = row.copy(items = row.items.withCustomPosterUrls(com.nuvio.tv.core.poster.patternForScreen(posterPattern, com.nuvio.tv.core.poster.CustomPosterScreen.COLLECTIONS, enabledScreens))), isLoading = false)
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    is NetworkResult.Error -> {
                        _uiState.update { s ->
                            val tabs = s.tabs.toMutableList()
                            val current = tabs.getOrNull(tabIndex)
                            if (current != null) {
                                tabs[tabIndex] = current.copy(
                                    isLoading = false,
                                    error = result.message,
                                    catalogRow = current.catalogRow?.copy(isLoading = false)
                                )
                            }
                            s.copy(tabs = tabs)
                        }
                        rebuildAllTab()
                        rebuildFollowLayoutState()
                    }
                    NetworkResult.Loading -> {}
                }
            }
        }
    }

    private fun buildAddonTabLabels(source: AddonCatalogCollectionSource, catalogName: String?): Pair<String, String> {
        val typeLabel = when (source.type.lowercase()) {
            "movie" -> appContext.getString(R.string.type_movies)
            "series" -> appContext.getString(R.string.type_series_plural)
            else -> com.nuvio.tv.ui.util.formatAddonTypeLabel(source.type)
        }
        val baseName = if (!catalogName.isNullOrBlank()) {
            catalogName.replaceFirstChar { it.uppercase() }
        } else {
            typeLabel
        }
        val effectiveGenre = source.genre?.takeIf { it.isNotBlank() && !it.equals("None", ignoreCase = true) }
        val name = effectiveGenre?.let { "$baseName · $it" } ?: baseName
        return name to typeLabel
    }

    private fun buildTmdbTypeLabel(source: TmdbCollectionSource): String {
        return when (source.sourceType.name) {
            "LIST" -> appContext.getString(R.string.collections_editor_tmdb_default_list)
            "COLLECTION" -> appContext.getString(R.string.collections_editor_tmdb_movie_collection)
            "COMPANY" -> appContext.getString(R.string.collections_editor_tmdb_mode_production)
            "NETWORK" -> appContext.getString(R.string.collections_editor_tmdb_mode_network)
            "PERSON" -> appContext.getString(R.string.collections_editor_tmdb_person_credits)
            "DIRECTOR" -> appContext.getString(R.string.collections_editor_tmdb_director_credits)
            else -> appContext.getString(R.string.collections_editor_tmdb_default_discover)
        }
    }

    private fun buildTraktTypeLabel(source: TraktCollectionSource): String {
        return when (source.mediaType) {
            com.nuvio.tv.domain.model.TmdbCollectionMediaType.MOVIE -> appContext.getString(R.string.collections_editor_trakt_movie_list)
            com.nuvio.tv.domain.model.TmdbCollectionMediaType.TV -> appContext.getString(R.string.collections_editor_trakt_series_list)
        }
    }

    private fun buildTmdbSourceKey(source: TmdbCollectionSource): String {
        return buildString {
            append("tmdb_")
            append(source.sourceType.name.lowercase(java.util.Locale.US))
            source.tmdbId?.let {
                append("_")
                append(it)
            }
            append("_")
            append(source.mediaType.value)
            append("_")
            append(source.sortBy.replace('.', '_'))
            if (source.sourceType == com.nuvio.tv.domain.model.TmdbCollectionSourceType.DISCOVER) {
                append("_")
                append(source.filters.hashCode().toUInt().toString(16))
            }
        }
    }

    private fun buildTraktSourceKey(source: TraktCollectionSource): String {
        return listOf(
            "trakt",
            "list",
            source.traktListId.toString(),
            source.mediaType.value,
            source.sortBy.lowercase(java.util.Locale.US),
            source.sortHow.lowercase(java.util.Locale.US)
        ).joinToString("_")
    }

    private fun String.toCollectionRawType(): String {
        return if (lowercase() == "tv") "series" else this
    }

    private fun buildCatalogExtraArgs(source: AddonCatalogCollectionSource): Map<String, String> {
        val genre = source.genre?.takeIf { it.isNotBlank() && !it.equals("None", ignoreCase = true) } ?: return emptyMap()
        return mapOf("genre" to genre)
    }

    private fun savePreviewCredits(item: MetaPreview, credits: FolderPreviewCredits) {
        val key = item.apiType to item.id
        _previewCredits.update { previews ->
            val previous = previews[key] ?: FolderPreviewCredits()
            previews + (key to FolderPreviewCredits(
                director = previous.director ?: credits.director,
                creator = previous.creator ?: credits.creator,
                cast = (previous.cast + credits.cast).filter { it.name.isNotBlank() }
                    .groupBy { it.name.trim().lowercase(java.util.Locale.ROOT) }.values
                    .map { members -> members.firstOrNull { !it.photo.isNullOrBlank() } ?: members.first() }.take(3),
                episodeCount = credits.episodeCount ?: previous.episodeCount,
                logo = previous.logo ?: credits.logo,
                directorMembers = (credits.directorMembers + previous.directorMembers).filter { it.name.isNotBlank() }
                    .sortedBy { it.photo.isNullOrBlank() }.distinctBy { it.name.trim().lowercase(java.util.Locale.ROOT) }
            ))
        }
    }

    internal fun onPreviewFocus(item: MetaPreview?) {
        if (item == null) enrichFocusJob?.cancel() else onItemFocused(item)
    }

    fun onItemFocused(item: MetaPreview) {
        enrichFocusJob?.cancel()
        // Clear enriching for previous item immediately.
        if (_enrichingItemId.value != null && _enrichingItemId.value != item.id) {
            _enrichingItemId.value = null
        }
        if (item.id in enrichedItemIds) {
            // Ensure enrichedPreviews has this item for hero display.
            if (item.id !in _enrichedPreviews.value) {
                val enrichedItem = _uiState.value.tabs
                    .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == item.id } }
                if (enrichedItem != null) {
                    publishEnrichedPreview(item.id, enrichedItem)
                }
            }
            return
        }
        enrichFocusJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(350)

            // Background-prefetch meta from addons so detail screen opens instantly.
            val previewOnly = _uiState.value.viewMode == FolderViewMode.PREVIEW_GRID
            if (!previewOnly && backgroundMetaPrefetchedIds.add(item.id)) {
                viewModelScope.launch {
                    metaRepository.getMetaFromAllAddons(
                        type = item.apiType,
                        id = item.id
                    ).first { it !is com.nuvio.tv.core.network.NetworkResult.Loading }
                }
            }

            val tmdbSettings = tmdbSettingsDataStore.settings.first()
            val homeLayout = _uiState.value.homeLayout
            val tmdbEnabled = tmdbSettings.enabled &&
                (previewOnly || homeLayout != HomeLayout.MODERN || tmdbSettings.modernHomeEnabled)
            val externalMetaEnabled = layoutPreferenceDataStore.preferExternalMetaAddonDetail.first()

            // Only signal enriching if at least one source is active and we're
            // in modern follow-layout mode — prevents hero from hiding indefinitely
            // when no enrichment source can provide data.
            val viewMode = _uiState.value.viewMode
            val willEnrich = tmdbEnabled || externalMetaEnabled
            if (willEnrich && viewMode == FolderViewMode.FOLLOW_LAYOUT && homeLayout == HomeLayout.MODERN) {
                _enrichingItemId.value = item.id
            }

            if (!tmdbEnabled && !externalMetaEnabled) {
                // No enrichment source is active — mark as failed so the hero
                // shows addon data immediately instead of waiting indefinitely.
                _failedEnrichmentIds.value = _failedEnrichmentIds.value + item.id
                if (_enrichingItemId.value == item.id) _enrichingItemId.value = null
                return@launch
            }

            val tmdbId = if (tmdbEnabled) {
                runCatching { tmdbService.ensureTmdbId(item.id, item.apiType, item.imdbId) }.getOrNull()
                    .also { ensureActive() }
            } else null
            val enrichment = tmdbId?.let { id ->
                tmdbMetadataService.fetchEnrichment(id, item.type, tmdbSettings.language)
            }
            ensureActive()

            if (enrichment == null && !externalMetaEnabled) {
                // Mark as failed so the UI can show addon data immediately.
                if (item.id !in _enrichedPreviews.value) {
                    _failedEnrichmentIds.value = _failedEnrichmentIds.value + item.id
                }
                if (_enrichingItemId.value == item.id) _enrichingItemId.value = null
                return@launch
            }
            if (!previewOnly) enrichedItemIds.add(item.id)

            if (enrichment != null) {
                updateItemInTabs(item.id) { merged ->
                    var result = merged
                    if (tmdbSettings.useBasicInfo) {
                        val isModern = _uiState.value.homeLayout == HomeLayout.MODERN
                        result = result.copy(
                            name = if (isModern) enrichment.localizedTitle ?: result.name else result.name,
                            description = enrichment.description ?: result.description,
                            genres = enrichment.genres.ifEmpty { result.genres }
                        )
                    }
                    if (tmdbSettings.useArtwork) {
                        result = result.copy(
                            background = enrichment.backdrop ?: result.background,
                            logo = if (previewOnly) result.logo else enrichment.logo ?: result.logo
                        )
                    }
                    if (tmdbSettings.useDetails) {
                        result = result.copy(
                            runtime = enrichment.runtimeMinutes?.toString() ?: result.runtime,
                            ageRating = enrichment.ageRating ?: result.ageRating,
                            status = enrichment.status ?: result.status,
                            releaseInfo = if (previewOnly) enrichment.releaseInfo ?: result.releaseInfo else result.releaseInfo,
                            imdbRating = if (previewOnly) result.imdbRating ?: enrichment.rating?.toFloat() else result.imdbRating
                        )
                    }
                    // The trailer pipeline can reuse localized IDs when its direct lookup misses.
                    val enrichedYtIds = enrichment.trailers.mapNotNull { it.ytId }.distinct()
                    if (enrichedYtIds.isNotEmpty() && result.trailerYtIds.isEmpty()) {
                        result = result.copy(trailerYtIds = enrichedYtIds)
                    }
                    result
                }
                if (previewOnly) {
                    val credits = enrichment.toFolderPreviewCredits()
                    savePreviewCredits(item, credits)
                    if (tmdbSettings.useArtwork) {
                        val focusLogo = tmdbMetadataService.fetchFocusDockLogo(checkNotNull(tmdbId), item.type, enrichment.language)
                        ensureActive()
                        if (focusLogo != null) savePreviewCredits(item, credits.copy(logo = focusLogo))
                    }
                }
            }

            // If the trailer pipeline already ran for this item without a hit and
            // enrichment just brought localized YT ids, retry now using them as
            // fallback. Mirrors the behaviour in HomeViewModelPresentationPipeline.
            if (!previewOnly && enrichment != null) {
                val ytFallback = enrichment.trailers.mapNotNull { it.ytId }.firstOrNull()
                if (ytFallback != null && !_trailerPreviewUrls.value.containsKey(item.id)) {
                    trailerPreviewNegativeCache.remove(item.id)
                    trailerPreviewLoadingIds.remove(item.id)
                    if (activeTrailerPreviewItemId == item.id) trailerPreviewRequestVersion++
                    val refreshedItem = findItemInTabs(item.id)
                    if (refreshedItem != null) {
                        requestTrailerPreview(
                            itemId = refreshedItem.id,
                            title = refreshedItem.name,
                            releaseInfo = refreshedItem.releaseInfo,
                            apiType = refreshedItem.apiType,
                            fallbackYtId = ytFallback
                        )
                    }
                }
            }

            // External meta addon fallback:
            // 1. When TMDB didn't enrich at all, OR
            // 2. When TMDB enriched but useArtwork is off and the item still lacks a logo.
            val artworkStillMissing = enrichment != null && !tmdbSettings.useArtwork &&
                item.logo.isNullOrBlank()
            val needsExternalAddon = enrichment == null || artworkStillMissing
            if (needsExternalAddon && externalMetaEnabled) {
                val metaResult = metaRepository.getMetaFromAllAddons(item.apiType, item.id, item.sourceAddonBaseUrl)
                    .first { it is NetworkResult.Success || it is NetworkResult.Error }
                ensureActive()
                when {
                    metaResult is NetworkResult.Success -> {
                        val meta = metaResult.data
                        if (previewOnly) {
                            savePreviewCredits(item, FolderPreviewCredits(
                                director = meta.director.firstOrNull(String::isNotBlank)?.takeIf { item.apiType == "movie" },
                                cast = meta.castMembers.ifEmpty { meta.cast.map { MetaCastMember(it) } },
                                directorMembers = meta.castMembers.filter { member -> meta.director.any { it.trim().equals(member.name.trim(), true) } }
                            ))
                        }
                        if (artworkStillMissing) {
                            // Only apply artwork — TMDB already provided the rest.
                            updateItemInTabs(item.id) { merged ->
                                merged.copy(
                                    background = meta.background?.takeIf { it.isNotBlank() } ?: merged.background,
                                    logo = meta.logo?.takeIf { it.isNotBlank() } ?: merged.logo
                                )
                            }
                        } else {
                            updateItemInTabs(item.id) { merged ->
                                merged.copy(
                                    name = meta.name.takeIf { it.isNotBlank() } ?: merged.name,
                                    description = meta.description?.takeIf { it.isNotBlank() } ?: merged.description,
                                    background = meta.background?.takeIf { it.isNotBlank() } ?: merged.background,
                                    logo = meta.logo?.takeIf { it.isNotBlank() } ?: merged.logo,
                                    genres = meta.genres.takeIf { it.isNotEmpty() } ?: merged.genres,
                                    imdbRating = meta.imdbRating ?: merged.imdbRating,
                                    releaseInfo = meta.releaseInfo?.takeIf { it.isNotBlank() } ?: merged.releaseInfo
                                )
                            }
                        }
                    }
                    metaResult is NetworkResult.Error && metaResult.code == NetworkResult.SOURCE_SUFFICIENT_CODE -> {
                        // Catalog already has the best available meta — no update needed.
                    }
                    else -> {
                        // External meta also failed — mark as failed enrichment.
                        if (item.id !in _enrichedPreviews.value) {
                            _failedEnrichmentIds.value = _failedEnrichmentIds.value + item.id
                        }
                    }
                }
            }

            // Sync enriched tabs into followLayoutHomeState for FOLLOW_LAYOUT mode.
            if (_enrichingItemId.value == item.id) _enrichingItemId.value = null
            // Emit enriched preview for Modern expanded poster cards.
            val enrichedItem = _uiState.value.tabs
                .firstNotNullOfOrNull { tab ->
                    tab.catalogRow?.items?.firstOrNull { it.id == item.id }
                }
            if (enrichedItem != null) {
                publishEnrichedPreview(item.id, enrichedItem)
            }
            enrichedItemIds.add(item.id)
            rebuildFollowLayoutState()
        }
    }

    internal fun cancelTrailerPreview() {
        trailerPreviewJob?.cancel()
        trailerPreviewRequestVersion++
        trailerPreviewLoadingIds.clear()
    }

    fun requestTrailerPreview(
        itemId: String,
        title: String,
        releaseInfo: String?,
        apiType: String,
        fallbackYtId: String? = null
    ) {
        if (!AppFeaturePolicy.inAppTrailerPlaybackEnabled) return
        if (activeTrailerPreviewItemId != itemId) {
            trailerPreviewJob?.cancel()
            trailerPreviewLoadingIds.clear()
            activeTrailerPreviewItemId = itemId
            trailerPreviewRequestVersion++
        }
        trailerPreviewNegativeCache[itemId]?.let { missedAt ->
            if (isTrailerPreviewMissFresh(missedAt, System.currentTimeMillis())) return
            trailerPreviewNegativeCache.remove(itemId)
        }
        _trailerPreviewUrls.value[itemId]?.let { url ->
            if (!isTrailerPreviewLinkExpired(url, _trailerPreviewAudioUrls.value[itemId], Instant.now())) return
            _trailerPreviewUrls.update { it - itemId }
            _trailerPreviewAudioUrls.update { it - itemId }
        }
        if (!trailerPreviewLoadingIds.add(itemId)) return

        val requestVersion = trailerPreviewRequestVersion
        trailerPreviewJob?.cancel()
        trailerPreviewJob = viewModelScope.launch {
            val folderItem = findItemInTabs(itemId)
            val lookup = try {
                // Wait for focus to settle before hitting the network, as the home screen does.
                delay(TRAILER_PREVIEW_DEBOUNCE_MS)
                if (trailerPreviewRequestVersion != requestVersion) return@launch
                lookupTrailerPreview(
                    trailerService = trailerService,
                    tmdbService = tmdbService,
                    itemId = itemId,
                    apiType = apiType,
                    title = title,
                    year = extractYear(releaseInfo),
                    imdbId = folderItem?.imdbId,
                    ytIds = trailerPreviewYtIds(folderItem?.trailerYtIds.orEmpty() + listOfNotNull(fallbackYtId))
                )
            } finally {
                if (trailerPreviewRequestVersion == requestVersion) trailerPreviewLoadingIds.remove(itemId)
            }

            val isLatestFocusedItem =
                activeTrailerPreviewItemId == itemId && trailerPreviewRequestVersion == requestVersion
            if (!isLatestFocusedItem) return@launch

            val resolvedSource = lookup.source
            if (resolvedSource == null) {
                // While YouTube is rate limiting, a miss isn't remembered, so the
                // trailer comes back on a later focus once the pause is over.
                if (!trailerService.isRateLimited()) {
                    trailerPreviewNegativeCache[itemId] =
                        trailerPreviewMissTimestamp(lookup.rememberMiss, System.currentTimeMillis())
                }
                _trailerPreviewUrls.update { it - itemId }
                _trailerPreviewAudioUrls.update { it - itemId }
            } else {
                _trailerPreviewUrls.update { it + (itemId to resolvedSource.videoUrl) }
                val audioUrl = resolvedSource.audioUrl
                if (audioUrl.isNullOrBlank()) {
                    _trailerPreviewAudioUrls.update { it - itemId }
                } else {
                    _trailerPreviewAudioUrls.update { it + (itemId to audioUrl) }
                }
            }
        }
    }

    private fun observeTrailerPlaybackFailures() {
        viewModelScope.launch {
            TrailerPlaybackFailures.events.collect { failedUrl ->
                val itemId = _trailerPreviewUrls.value.entries.firstOrNull { it.value == failedUrl }?.key
                    ?: return@collect
                _trailerPreviewUrls.update { it - itemId }
                _trailerPreviewAudioUrls.update { it - itemId }
                val now = System.currentTimeMillis()
                if (!shouldRetryTrailerPreviewAfterFailure(trailerPreviewErrorRetryAt[itemId], now)) {
                    trailerPreviewNegativeCache[itemId] = now
                    return@collect
                }
                trailerPreviewErrorRetryAt[itemId] = now
                if (activeTrailerPreviewItemId == itemId) {
                    findItemInTabs(itemId)?.let { item ->
                        requestTrailerPreview(item.id, item.name, item.releaseInfo, item.apiType)
                    }
                }
            }
        }
    }

    private fun findItemInTabs(itemId: String): MetaPreview? =
        _uiState.value.tabs.firstNotNullOfOrNull { tab ->
            tab.catalogRow?.items?.firstOrNull { it.id == itemId }
        }

    private fun extractYear(releaseInfo: String?): String? {
        if (releaseInfo.isNullOrBlank()) return null
        return Regex("\\b(19|20)\\d{2}\\b").find(releaseInfo)?.value
    }

    private fun publishEnrichedPreview(itemId: String, item: MetaPreview) {
        val withRatings = if (item.mdbListRatings == null) {
            val existingRatings = _enrichedPreviews.value[itemId]?.mdbListRatings
            val tabsRatings = if (existingRatings == null) {
                _uiState.value.tabs
                    .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == itemId } }
                    ?.mdbListRatings
            } else null
            val ratings = existingRatings ?: tabsRatings
            if (ratings != null) {
                val order = _enrichedPreviews.value[itemId]?.mdbListRatingOrder
                    ?: _uiState.value.tabs
                        .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == itemId } }
                        ?.mdbListRatingOrder
                    ?: currentMdbListSettings?.enabledRatingOrder()
                    ?: com.nuvio.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER
                item.copy(
                    mdbListRatings = ratings,
                    mdbListRatingOrder = order,
                    imdbRating = ratings.imdb?.toFloat() ?: item.imdbRating
                )
            } else item
        } else item
        _enrichedPreviews.update { it + (itemId to withRatings) }
    }

    private fun updateItemInTabs(itemId: String, transform: (MetaPreview) -> MetaPreview) {
        _uiState.update { state ->
            var changed = false
            val updatedTabs = state.tabs.map { tab ->
                val row = tab.catalogRow ?: return@map tab
                val items = replaceEveryCopy(row.items, itemId, transform) ?: return@map tab
                changed = true
                tab.copy(
                    catalogRow = row.copy(items = items),
                    scoutUnfilteredItems = tab.scoutUnfilteredItems?.let { raw ->
                        replaceEveryCopy(raw, itemId, transform) ?: raw
                    }
                )
            }
            if (changed) state.copy(tabs = updatedTabs) else state
        }
    }

    fun scrollToTop() {
        _scrollToTopTrigger.value++
    }

    /**
     * Preloads enrichment data for an adjacent item (next item in the row) so that
     * when the user navigates to it, the hero/backdrop data is already available.
     * Mirrors HomeViewModel.preloadAdjacentItem behavior.
     */
    fun preloadAdjacentItem(item: MetaPreview) {
        if (item.id in enrichedItemIds) return
        if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) return
        if (pendingAdjacentPrefetchItemId == item.id) return

        pendingAdjacentPrefetchItemId = item.id
        adjacentItemPrefetchJob?.cancel()
        adjacentItemPrefetchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(600)
            if (pendingAdjacentPrefetchItemId != item.id) return@launch
            if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) return@launch

            val tmdbSettings = tmdbSettingsDataStore.settings.first()
            val homeLayout = _uiState.value.homeLayout
            val tmdbEnabled = tmdbSettings.enabled &&
                (homeLayout != HomeLayout.MODERN || tmdbSettings.modernHomeEnabled)
            val externalMetaEnabled = layoutPreferenceDataStore.preferExternalMetaAddonDetail.first()

            if (!tmdbEnabled && !externalMetaEnabled) return@launch

            try {
                var tmdbEnriched = false
                if (tmdbEnabled) {
                    val tmdbId = runCatching { tmdbService.ensureTmdbId(item.id, item.apiType) }.getOrNull()
                    if (tmdbId != null) {
                        val enrichment = runCatching {
                            tmdbMetadataService.fetchEnrichment(
                                tmdbId = tmdbId,
                                contentType = item.type,
                                language = tmdbSettings.language
                            )
                        }.getOrNull()
                        if (enrichment != null) {
                            prefetchedTmdbIds.add(item.id)
                            // Only mark fully done if artwork was applied or not needed.
                            if (tmdbSettings.useArtwork || !item.logo.isNullOrBlank()) {
                                prefetchedExternalMetaIds.add(item.id)
                                enrichedItemIds.add(item.id)
                            }
                            updateItemInTabs(item.id) { merged ->
                                var result = merged
                                if (tmdbSettings.useBasicInfo) {
                                    val isModern = _uiState.value.homeLayout == HomeLayout.MODERN
                                    result = result.copy(
                                        name = if (isModern) enrichment.localizedTitle ?: result.name else result.name,
                                        description = enrichment.description ?: result.description,
                                        genres = if (enrichment.genres.isNotEmpty()) enrichment.genres else result.genres
                                    )
                                }
                                if (tmdbSettings.useArtwork) {
                                    result = result.copy(
                                        background = enrichment.backdrop ?: result.background,
                                        logo = enrichment.logo ?: result.logo
                                    )
                                }
                                if (tmdbSettings.useDetails) {
                                    result = result.copy(
                                        runtime = enrichment.runtimeMinutes?.toString() ?: result.runtime,
                                        ageRating = enrichment.ageRating ?: result.ageRating,
                                        status = enrichment.status ?: result.status
                                    )
                                }
                                result
                            }
                            // Don't emit enrichedPreviews yet if artwork fallback is pending —
                            // avoids flashing hero without logo.
                            val artworkWillFollow = !tmdbSettings.useArtwork && item.logo.isNullOrBlank() && externalMetaEnabled
                            if (!artworkWillFollow) {
                                val enrichedItem = _uiState.value.tabs
                                    .firstNotNullOfOrNull { tab ->
                                        tab.catalogRow?.items?.firstOrNull { it.id == item.id }
                                    }
                                if (enrichedItem != null) {
                                    publishEnrichedPreview(item.id, enrichedItem)
                                }
                                rebuildFollowLayoutState()
                            }
                            tmdbEnriched = true
                        }
                    }
                }
                if (!tmdbEnriched && externalMetaEnabled && item.id !in prefetchedExternalMetaIds) {
                    prefetchedExternalMetaIds.add(item.id)
                    val result = metaRepository.getMetaFromAllAddons(item.apiType, item.id, item.sourceAddonBaseUrl)
                        .first { it is com.nuvio.tv.core.network.NetworkResult.Success || it is com.nuvio.tv.core.network.NetworkResult.Error }
                    if (result is com.nuvio.tv.core.network.NetworkResult.Success) {
                        enrichedItemIds.add(item.id)
                        val meta = result.data
                        updateItemInTabs(item.id) { merged ->
                            merged.copy(
                                name = meta.name.takeIf { it.isNotBlank() } ?: merged.name,
                                description = meta.description?.takeIf { it.isNotBlank() } ?: merged.description,
                                background = meta.background?.takeIf { it.isNotBlank() } ?: merged.background,
                                logo = meta.logo?.takeIf { it.isNotBlank() } ?: merged.logo,
                                genres = meta.genres.takeIf { it.isNotEmpty() } ?: merged.genres,
                                imdbRating = meta.imdbRating ?: merged.imdbRating,
                                releaseInfo = meta.releaseInfo?.takeIf { it.isNotBlank() } ?: merged.releaseInfo
                            )
                        }
                        val enrichedItem = _uiState.value.tabs
                            .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == item.id } }
                        if (enrichedItem != null) {
                            publishEnrichedPreview(item.id, enrichedItem)
                        }
                    } else if (result is com.nuvio.tv.core.network.NetworkResult.Error && result.code == com.nuvio.tv.core.network.NetworkResult.SOURCE_SUFFICIENT_CODE) {
                        enrichedItemIds.add(item.id)
                        val enrichedItem = _uiState.value.tabs
                            .firstNotNullOfOrNull { tab -> tab.catalogRow?.items?.firstOrNull { it.id == item.id } }
                        if (enrichedItem != null) {
                            publishEnrichedPreview(item.id, enrichedItem)
                        }
                    }
                }
                // Artwork-only fallback: TMDB enriched but useArtwork is off and item lacks logo.
                val adjArtworkMissing = tmdbEnriched && !tmdbSettings.useArtwork &&
                    item.logo.isNullOrBlank() && item.id !in prefetchedExternalMetaIds
                if (adjArtworkMissing && externalMetaEnabled) {
                    prefetchedExternalMetaIds.add(item.id)
                    val result = metaRepository.getMetaFromAllAddons(item.apiType, item.id, item.sourceAddonBaseUrl)
                        .first { it is com.nuvio.tv.core.network.NetworkResult.Success || it is com.nuvio.tv.core.network.NetworkResult.Error }
                    if (result is com.nuvio.tv.core.network.NetworkResult.Success) {
                        val meta = result.data
                        updateItemInTabs(item.id) { merged ->
                            merged.copy(
                                background = meta.background?.takeIf { it.isNotBlank() } ?: merged.background,
                                logo = meta.logo?.takeIf { it.isNotBlank() } ?: merged.logo
                            )
                        }
                        val enrichedItem = _uiState.value.tabs
                            .firstNotNullOfOrNull { tab ->
                                tab.catalogRow?.items?.firstOrNull { it.id == item.id }
                            }
                        if (enrichedItem != null) {
                            publishEnrichedPreview(item.id, enrichedItem)
                        }
                        enrichedItemIds.add(item.id)
                        rebuildFollowLayoutState()
                    } else if (result is com.nuvio.tv.core.network.NetworkResult.Error && result.code == com.nuvio.tv.core.network.NetworkResult.SOURCE_SUFFICIENT_CODE) {
                        // Source addon matched — catalog data is sufficient, mark as enriched.
                        enrichedItemIds.add(item.id)
                    } else {
                        // External addon failed — still mark as enriched to avoid infinite retries.
                        enrichedItemIds.add(item.id)
                    }
                }
            } finally {
                if (pendingAdjacentPrefetchItemId == item.id) {
                    pendingAdjacentPrefetchItemId = null
                }
            }
        }
    }

}

/**
 * Drops unreleased items from a freshly-loaded row when the user toggle is on.
 * [treatMissingDateAsUnreleased] additionally drops items that have no release
 * information at all — used for TMDB- and Trakt-resolved rows, where a missing
 * release date means the title is unannounced (#2793). Addon rows keep the
 * lenient behavior because sparse addon metadata often omits dates for
 * released content.
 */
internal fun CatalogRow.filteredForRelease(
    hideUnreleased: Boolean,
    treatMissingDateAsUnreleased: Boolean = false
): CatalogRow {
    if (!hideUnreleased) return this
    val today = java.time.LocalDate.now()
    val filtered = items.filterNot { item ->
        item.isUnreleased(today) || (treatMissingDateAsUnreleased && item.hasNoReleaseInfo())
    }
    return if (filtered.size == items.size) this else copy(items = filtered)
}
