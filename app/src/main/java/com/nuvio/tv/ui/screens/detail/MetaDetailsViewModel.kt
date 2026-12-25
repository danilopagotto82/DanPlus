package com.nuvio.tv.ui.screens.detail

import kotlinx.coroutines.flow.onStart
import com.nuvio.tv.core.stream.withFileSizeVisibility
import com.nuvio.tv.core.stream.withSourceLineVisibility
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.health.AddonHealthStore
import com.nuvio.tv.core.health.HealthOutcome
import com.nuvio.tv.core.player.StreamAutoPlayPolicy
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.poster.withCustomPosterUrls
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.data.repository.MetaCaller
import com.nuvio.tv.data.repository.TITLE_PAGE_META_CALLER
import kotlinx.coroutines.flow.flowOn
import com.nuvio.tv.core.tmdb.TmdbMovieCollection
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.MDBListSettingsDataStore
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.repository.rankedEntries
import com.nuvio.tv.data.repository.ImdbEpisodeRatingsRepository
import com.nuvio.tv.data.repository.canonicalRatingsImdbId
import com.nuvio.tv.domain.model.EpisodeRatingsResult
import com.nuvio.tv.data.trailer.TrailerPlaybackFailures
import com.nuvio.tv.data.trailer.lookupTrailerPreview
import com.nuvio.tv.data.trailer.YouTubeUnplayableReason
import com.nuvio.tv.data.trailer.shouldRetryTrailerPreviewAfterFailure
import com.nuvio.tv.data.repository.MDBListRepository
import com.nuvio.tv.data.repository.TraktRelatedService
import com.nuvio.tv.data.repository.parseContentIds
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.core.tracking.TrackingMembershipApplyResult
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingMembershipRemovalConfirmation
import com.nuvio.tv.core.tracking.toggleTrackingMembershipSelection
import com.nuvio.tv.core.tracking.TrackingProgressRefreshCoordinator
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaTrailer
import com.nuvio.tv.domain.model.NextToWatch
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.model.TmdbReview
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.data.local.TrailerSettingsDataStore
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.mediaserver.withoutUnmarked
import com.nuvio.tv.data.trailer.TrailerService
import com.nuvio.tv.data.trailer.OfficialTrailerDiscovery
import com.nuvio.tv.data.trailer.OfficialTrailerKnownReferences
import com.nuvio.tv.data.trailer.OfficialTrailerUiOwner
import com.nuvio.tv.data.trailer.OfficialTrailerProfilePreferences
import com.nuvio.tv.data.trailer.lookupOfficialTrailerReference
import com.nuvio.tv.data.trailer.officialTrailerKnownReferences
import com.nuvio.tv.data.trailer.youTubeVideoIdOf
import com.nuvio.tv.core.util.withAppLocale
import com.nuvio.tv.core.util.isUnreleased
import com.nuvio.tv.core.util.selectEpisodeReleaseValue
import java.time.LocalDate
import dagger.hilt.android.lifecycle.HiltViewModel
import com.nuvio.tv.core.stream.SourcePrefetchPhase
import com.nuvio.tv.core.stream.SourcePrefetchPriority
import com.nuvio.tv.core.stream.SourcePrefetchSignal
import com.nuvio.tv.core.stream.SourcePrefetchSignalStore
import com.nuvio.tv.core.stream.StreamPrefetchCache
import com.nuvio.tv.data.local.StreamAutoPlayMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

private const val TAG = "MetaDetailsViewModel"
private const val STREAM_PREFETCH_DEBOUNCE_MS = 300L
private const val HERO_SOURCE_VISUAL_TIMEOUT_MS = 12_000L
private const val HERO_SOURCE_RANK_TIMEOUT_MS = 3_000L

// Episode focus moves on every D-pad press while scrolling a season,
// which is far faster than opening a details page, so this is deliberately
// longer than STREAM_PREFETCH_DEBOUNCE_MS. collectLatest cancels a pending
// delay when focus moves again, so scrolling past an episode starts no work
// at all and only a deliberate pause triggers a scrape. 2x the hero debounce.
private const val EPISODE_FOCUS_PREFETCH_DEBOUNCE_MS = 600L

private const val SERVER_STATES_TIMEOUT_MS = 3_000L
private const val ADDON_RETRY_WINDOW_MS = 60_000L

/**
 * Whether pressing Back on the full-screen trailer should hand playback back to the
 * detail page as a background trailer instead of stopping it.
 */
internal fun shouldContinueTrailerInBackgroundOnBack(
    isTrailerPlaying: Boolean,
    autoplayEnabled: Boolean,
    playInBackground: Boolean
): Boolean = isTrailerPlaying && autoplayEnabled && playInBackground

@HiltViewModel
class MetaDetailsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val metaRepository: MetaRepository,
    // Used only to pre-scrape the play target while this page is open.
    private val streamRepository: com.nuvio.tv.domain.repository.StreamRepository,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val tmdbService: TmdbService,
    private val tmdbMetadataService: TmdbMetadataService,
    private val imdbEpisodeRatingsRepository: ImdbEpisodeRatingsRepository,
    private val mdbListRepository: MDBListRepository,
    private val mdbListSettingsDataStore: MDBListSettingsDataStore,
    private val libraryRepository: LibraryRepository,
    private val personalCollectionAccess: com.nuvio.tv.ui.screens.collection.PersonalCollectionAccess,
    private val watchProgressRepository: WatchProgressRepository,
    private val watchedItemsPreferences: WatchedItemsPreferences,
    private val trailerService: TrailerService,
    private val trailerSettingsDataStore: TrailerSettingsDataStore,
    private val traktAuthDataStore: TraktAuthDataStore,
    private val traktRelatedService: TraktRelatedService,
    private val traktSettingsDataStore: TraktSettingsDataStore,
    private val simklRelatedService: com.nuvio.tv.data.simkl.SimklRelatedService,
    private val weTrakrRelatedService: com.nuvio.tv.data.wetrakr.WeTrakrRelatedService,
    private val simklAuthRepository: com.nuvio.tv.data.simkl.SimklAuthRepository,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val episodeShuffleStore: com.nuvio.tv.data.local.EpisodeShuffleStore,
    private val episodeShuffle: com.nuvio.tv.domain.model.EpisodeShuffle,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val parentalGuideRepository: com.nuvio.tv.data.repository.ParentalGuideRepository,
    private val watchedSeriesStateHolder: com.nuvio.tv.data.local.WatchedSeriesStateHolder,
    val posterOptions: com.nuvio.tv.ui.components.posteroptions.PosterOptionsController,
    private val prefetchSelectionSupplier: com.nuvio.tv.core.stream.PrefetchSelectionSupplier,
    savedStateHandle: SavedStateHandle,
    private val healthStore: AddonHealthStore,
    private val trackingProgressRefreshCoordinator: TrackingProgressRefreshCoordinator,
    // Scopes the watched-episodes refresh to the active profile.
    private val profileManager: com.nuvio.tv.core.profile.ProfileManager,
    private val sourceLimits: com.nuvio.tv.core.ratinglimit.RatingLimitGate,
    private val streamBadgeSettingsDataStore: com.nuvio.tv.data.local.StreamBadgeSettingsDataStore,
    private val serverEpisodeStates: com.nuvio.tv.data.mediaserver.ServerEpisodeStates,
    private val addonRepository: com.nuvio.tv.domain.repository.AddonRepository,
    private val detailTraktProgress: com.nuvio.tv.data.repository.TraktProgressService,
    private val deviceLocalPlayerPreferences: com.nuvio.tv.data.local.DeviceLocalPlayerPreferences
) : ViewModel() {
    private val traceSetup = com.nuvio.tv.core.performance.DetailEntryTrace.mark("viewmodel_setup")
    private val itemId: String = savedStateHandle["itemId"] ?: ""
    private val isServerItem = ServerItemRef.isServerId(itemId)
    private val itemType: String = savedStateHandle["itemType"] ?: ""
    private val preferredAddonBaseUrl: String? = savedStateHandle.get<String>("addonBaseUrl")
        ?.takeUnless { it.startsWith(com.nuvio.tv.core.catalog.BuiltInCatalogs.BASE_PREFIX) }

    internal suspend fun loadWatchProviders(meta: Meta) = tmdbService.watchProvidersInBrazil(
        id = meta.id,
        mediaType = if (meta.apiType.equals("movie", ignoreCase = true)) "movie" else "tv",
        imdbId = meta.imdbId
    )

    private val _uiState = MutableStateFlow(MetaDetailsUiState())
    private val shuffleVisit = System.nanoTime()
    val uiState: StateFlow<MetaDetailsUiState> = combine(
        _uiState, episodeShuffleStore.profiles, watchProgressRepository.continueWatching
    ) { state, profile, progress ->
        applyDetailShuffle(state, profile, progress, episodeShuffle, shuffleVisit, localizedContext)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, MetaDetailsUiState())

    // The details page resolves its play target (NextToWatch -> the
    // "Next S1 E2" / "Resume ..." button) well before the press, but the addon
    // scrape cannot start until StreamScreenViewModel exists, which is after it.
    // That scrape takes about 2-3 s on every play, so kick it off here instead.
    //
    // Debounced so an accidental open that is immediately backed out of does not
    // scrape. Every millisecond of debounce is a millisecond of head start given
    // up, so it is deliberately short. StreamPrefetchCache keeps at most one
    // prefetch in flight and drops the result if nothing consumes it.
    private data class StreamPrefetchTarget(
        val type: String,
        val videoId: String,
        val season: Int?,
        val episode: Int?,
        /** The meta id, for the binge-group cache the stream screen reads. */
        val contentId: String?
    )

    private var metaLoadJob: Job? = null
    private var addonRetryJob: Job? = null
    private var addonUrlsAtLoad: List<String>? = null
    private val presentationGate = DetailPresentationGate()
    private val secondaryContentReady = MutableStateFlow(false)
    val secondaryReady = secondaryContentReady.asStateFlow()
    private val detailsResumed = MutableStateFlow(true)
    private val heroSourceStore = SourcePrefetchSignalStore()
    private val sourceProfileRevision = profileManager.profileSelectionRevision
    private data class SourceProfile(val id: Int, val revision: Long, val generation: Long)
    private val sourceProfile = combine(
        profileManager.activeProfileId, sourceProfileRevision, profileManager.activeProfileReady,
        profileManager.profileHistoryGenerationChanges
    ) { id, revision, ready, generation -> SourceProfile(id, revision, generation).takeIf { ready } }

    private fun currentSourceProfile(): SourceProfile? =
        SourceProfile(profileManager.activeProfileId.value, sourceProfileRevision.value,
            profileManager.profileHistoryGenerationChanges.value)
            .takeIf { profileManager.activeProfileReady.value }

    private fun detailListIdentity(meta: Meta?): Pair<String, String>? =
        meta?.let { it.id.ifBlank { itemId } to it.apiType.ifBlank { itemType } }?.takeIf { it.first.isNotBlank() }

    internal val confirmedLists = combine(
        _uiState.map { detailListIdentity(it.meta) }.distinctUntilChanged(), sourceProfile, sourceLimits.limits
    ) { key, profile, _ -> if (key != null && profile != null) key to profile else null }
        .flatMapLatest { current ->
            if (current == null) kotlinx.coroutines.flow.flowOf(emptyList<com.nuvio.tv.domain.repository.ConfirmedDetailList>())
            else libraryRepository.confirmedDetailLists(current.first.first, current.first.second).map { lists ->
                val limit = sourceLimits.limitFor(current.second.id)
                val safe = if (limit == null) lists else lists.map { list ->
                    list.copy(entries = list.entries.filter { sourceLimits.knownToFit(limit, it.id, it.type) == true })
                }
                if (currentSourceProfile() == current.second && detailListIdentity(_uiState.value.meta) == current.first) safe else emptyList()
            }.onStart { emit(emptyList()) }
        }

    internal suspend fun revalidateDetailList(key: String): com.nuvio.tv.domain.repository.ConfirmedDetailList? {
        val owner = currentSourceProfile() ?: return null
        val identity = detailListIdentity(_uiState.value.meta) ?: return null
        val list = libraryRepository.confirmedDetailLists(identity.first, identity.second).first().firstOrNull { it.key == key } ?: return null
        val limit = sourceLimits.limitFor(owner.id)
        val safe = if (limit == null) list else list.copy(entries = list.entries.filter {
            sourceLimits.knownToFit(limit, it.id, it.type) == true
        })
        return safe.takeIf { currentSourceProfile() == owner && detailListIdentity(_uiState.value.meta) == identity &&
            sourceLimits.limitFor(owner.id) == limit }
    }

    internal val detailWatchedDate = combine(_uiState.map { it.meta }.distinctUntilChanged(), sourceProfile) { meta, owner ->
        if (meta?.type != com.nuvio.tv.domain.model.ContentType.MOVIE || owner == null) null
        else buildSet {
            listOfNotNull(meta.id, meta.imdbId).filter { it.matches(Regex("tt[0-9]+|tmdb:[0-9]+|trakt:[0-9]+")) }.forEach { add(it) }
        }.takeIf { it.isNotEmpty() }?.let { it to owner }
    }.flatMapLatest { target ->
        if (target == null) kotlinx.coroutines.flow.flowOf<Long?>(null)
        else combine(
            detailTraktProgress.observeDetailMovieDate(target.first),
            watchedItemsPreferences.observeAllItems(target.second.id)
        ) { traktDate, items ->
            com.nuvio.tv.data.repository.detailRecordedMovieDate(target.first, items, traktDate, System.currentTimeMillis())
                .takeIf { currentSourceProfile() == target.second }
        }.onStart { emit(null) }
    }.distinctUntilChanged()

    private fun confirmedCollectionRef(meta: Meta?): com.nuvio.tv.domain.model.CollectionTitleRef? {
        val current = meta ?: return null
        val id = current.id.ifBlank { itemId }
        val type = when (current.apiType.ifBlank { itemType }.trim().lowercase()) {
            "movie" -> "movie"
            "tv", "series" -> "series"
            else -> return null
        }
        return when {
            id.startsWith("tt") -> com.nuvio.tv.domain.model.CollectionTitleRef.create("imdb", type, id)
            id.startsWith("tmdb:") -> com.nuvio.tv.domain.model.CollectionTitleRef.create("tmdb", type, id.removePrefix("tmdb:"))
            else -> null
        }
    }

    internal val confirmedPersonalCollections = combine(
        _uiState.map { confirmedCollectionRef(it.meta) }.distinctUntilChanged(), sourceProfile, secondaryContentReady
    ) { ref, profile, ready -> if (ready && ref != null && profile != null) ref to profile else null }
        .distinctUntilChanged().flatMapLatest { current ->
            if (current == null) kotlinx.coroutines.flow.flowOf(emptyList<com.nuvio.tv.ui.screens.collection.ConfirmedPersonalCollectionBadge>())
            else personalCollectionAccess.confirmedBadges(current.first).map { badges ->
                if (currentSourceProfile() != current.second || confirmedCollectionRef(_uiState.value.meta) != current.first) emptyList() else badges
            }.onStart { emit(emptyList()) }
        }

    internal suspend fun openConfirmedPersonalCollection(badge: com.nuvio.tv.ui.screens.collection.ConfirmedPersonalCollectionBadge): com.nuvio.tv.ui.screens.collection.PersonalCollectionLocation? {
        val owner = currentSourceProfile() ?: return null
        if (owner.id != badge.location.owner.id || owner.revision != badge.location.owner.revision ||
            confirmedCollectionRef(_uiState.value.meta) != badge.location.title) return null
        return try {
            personalCollectionAccess.revalidateBadge(badge)?.takeIf {
                currentSourceProfile() == owner && confirmedCollectionRef(_uiState.value.meta) == badge.location.title
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    private val activeHeroSettings = sourceProfile.flatMapLatest { profile ->
        if (profile == null) kotlinx.coroutines.flow.flowOf(null) else heroSettings(profile)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val heroSourceSignal: StateFlow<SourcePrefetchSignal?> = combine(
        heroSourceStore.signals,
        playerSettingsDataStore.playerSettings,
        streamBadgeSettingsDataStore.settings,
        activeHeroSettings
    ) { signal, settings, badgeSettings, hero ->
        if (signal == null || hero == null || !StreamPrefetchCache.isCurrentRequestKey(signal.uiKey) ||
            !(hero.ask || heroSourceLineOn(settings.speculativeStreamSearchEnabled, hero.mode))
        ) {
            null
        } else if (hero.ask && !hero.language.usesSessionTracks) {
            SourcePrefetchSignal(signal.uiKey, SourcePrefetchPhase.AWAITING_LANGUAGE, null)
        } else {
            signal.withFileSizeVisibility(badgeSettings.showFileSizeBadges)
                .withSourceLineVisibility(settings.showSourceLineBadges, settings.showSourceLineReleaseGroup)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val heroSourceLineEnabled: kotlinx.coroutines.flow.StateFlow<Boolean> =
        combine(playerSettingsDataStore.playerSettings, activeHeroSettings) { settings, hero ->
            (hero?.ask ?: settings.askPlaybackLanguage) ||
                heroSourceLineOn(settings.speculativeStreamSearchEnabled, hero?.mode ?: settings.streamAutoPlayMode)
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)

    val suppressTrueHdOnlyAtmos: StateFlow<Boolean> = playerSettingsDataStore.playerSettings
        .map { settings -> settings.surroundTvArcSoundbar && !settings.allowTruehdPassthrough }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val permanentPlaybackLanguage: StateFlow<String> = deviceLocalPlayerPreferences.permanentPlaybackLanguage
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            com.nuvio.tv.data.local.DeviceLocalPlayerPreferences.PERMANENT_LANGUAGE_ASK
        )

    fun setOneShotPlaybackLanguage(mode: String) {
        com.nuvio.tv.data.local.DeviceLocalPlayerPreferences.setOneShotLanguageOverride(mode)
    }

    fun resetPermanentPlaybackLanguageToAsk() {
        viewModelScope.launch {
            deviceLocalPlayerPreferences.setPermanentPlaybackLanguage(
                com.nuvio.tv.data.local.DeviceLocalPlayerPreferences.PERMANENT_LANGUAGE_ASK
            )
        }
    }

    /**
     * Kick the stream prefetch as early as the play target is knowable -
     * at raw-meta time, before enrichment - so the prewarm has the maximum head
     * start to finish before the user presses. Mirrors the post-applyMeta
     * observer's target selection. The observer owns the visible request and
     * can join this metadata warm-up.
     */
    private fun launchEarlyStreamPrefetch(rawMeta: Meta) {
        val profile = currentSourceProfile() ?: return
        viewModelScope.launch {
            val isSeries = rawMeta.videos.any { it.season != null }
            val target: StreamPrefetchTarget? = if (isSeries) {
                val (progressMap, watchedEpisodes) = nextToWatchSnapshotInputs()
                val current = _uiState.value.nextToWatch
                val ntw = if (
                    current != null && nextToWatchFromData &&
                    !hasNextToWatchData(progressMap, watchedEpisodes, serverStates.size)
                ) {
                    current
                } else {
                    computeNextToWatch(rawMeta, progressMap, watchedEpisodes)
                }
                // Fork: caught-up suppresses the hero
                // source line entirely - no early scrape, no hero key. The
                // Play button still targets the last episode; a press pays a
                // normal scrape under the user's auto/manual selection mode.
                // Without this gate the early path fires for the (non-null)
                // replay target and the line flashes before the observer
                // hides it.
                if (ntw.isCaughtUp) {
                    null
                } else ntw.nextVideoId?.let {
                    StreamPrefetchTarget(rawMeta.apiType, it, ntw.nextSeason, ntw.nextEpisode, rawMeta.id)
                }
            } else {
                StreamPrefetchTarget(rawMeta.apiType, rawMeta.id, null, null, rawMeta.id)
            }
            if (target != null) warmDetailTarget(target, profile, "details_hero_early")
        }
    }

    private suspend fun warmDetailTarget(target: StreamPrefetchTarget, profile: SourceProfile, source: String) {
        presentationGate.awaitPresentation()
        delay(STREAM_PREFETCH_DEBOUNCE_MS)
        if (!detailsResumed.value || profile != currentSourceProfile() ||
            !StreamPrefetchCache.speculationAllowed.value || heroSourceStore.signals.value?.phase == SourcePrefetchPhase.SEARCHING
        ) return
        val settings = playerSettingsDataStore.playerSettingsForProfile(profile.id).first()
        if (profile != currentSourceProfile() || !detailsResumed.value) return
        StreamPrefetchCache.prefetch(
            repository = streamRepository,
            type = target.type,
            videoId = target.videoId,
            season = target.season,
            episode = target.episode,
            source = source,
            background = true,
            capMs = settings.eagerReadyCapMs(),
            rank = if (settings.askPlaybackLanguage || settings.preferredSessionLanguage.usesSessionTracks) null else { groups ->
                prefetchSelectionSupplier.rankForPrefetch(
                    groups, target.contentId, target.season, target.episode,
                    type = target.type, videoId = target.videoId, profileId = profile.id
                )
            }
        )
    }

    private data class HeroPrefetchSettings(
        val mode: StreamAutoPlayMode,
        val ask: Boolean,
        val language: com.nuvio.tv.core.player.PlaybackLanguageChoice,
        val capMs: Long?,
        val audio: String,
        val subtitles: String,
        val cinema: com.nuvio.tv.core.player.CinemaPreferences?
    )

    private fun heroSettings(profile: SourceProfile) =
        combine(playerSettingsDataStore.playerSettingsForProfile(profile.id), sourceLimits.limits,
            prefetchSelectionSupplier.automaticCinema(profile.id)) { settings, limits, cinema ->
            val fixed = settings.preferredSessionLanguage
            val ask = settings.askPlaybackLanguage || (fixed.usesSessionTracks && limits[profile.id] != null) ||
                (cinema != null && !fixed.usesSessionTracks)
            val preview = if (ask && limits[profile.id] == null && !fixed.usesSessionTracks)
                settings.previewSessionLanguage else fixed
            val tracks = preview.playerSettings(settings)
            HeroPrefetchSettings(
                if (cinema == null) settings.streamAutoPlayMode else StreamAutoPlayMode.QUALITY_RANK,
                ask, preview, settings.eagerReadyCapMs(), tracks.preferredAudioLanguage,
                tracks.subtitleStyle.preferredLanguage, cinema
            )
        }.distinctUntilChanged()

    private suspend fun observeHeroRequest(target: StreamPrefetchTarget, settings: HeroPrefetchSettings, profile: SourceProfile) {
        presentationGate.awaitPresentation()
        delay(STREAM_PREFETCH_DEBOUNCE_MS)
        fun ownsScreen() = detailsResumed.value && profile == currentSourceProfile()
        fun ownsRequest() = ownsScreen() && StreamPrefetchCache.speculationAllowed.value &&
            (!settings.language.usesSessionTracks || sourceLimits.limitFor(profile.id) == null)

        if (!ownsScreen()) return
        val key = StreamPrefetchCache.keyOf(target.type, target.videoId, target.season, target.episode)
        val metadata = if (ownsRequest()) StreamPrefetchCache.prefetch(
            repository = streamRepository,
            type = target.type,
            videoId = target.videoId,
            season = target.season,
            episode = target.episode,
            source = "details_hero",
            capMs = settings.capMs
        ) else null
        if (!ownsScreen()) return
        if (settings.ask && (!settings.language.usesSessionTracks || sourceLimits.limitFor(profile.id) != null)) {
            heroSourceStore.begin(key, SourcePrefetchPhase.AWAITING_LANGUAGE)
            return
        }
        if (!ownsRequest() || settings.mode == StreamAutoPlayMode.MANUAL) return
        if (metadata == null) {
            heroSourceStore.begin(key, SourcePrefetchPhase.UNAVAILABLE)
            return
        }
        // The labels are configured priorities, not a claim about the selected stream.
        val previewPreferences = try {
            withTimeoutOrNull(500L) { prefetchSelectionSupplier.previewPreferences(profile.id) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        if (!ownsRequest()) return
        val priority = SourcePrefetchPriority(settings.mode, previewPreferences, settings.audio, settings.subtitles,
            prefersCache = settings.mode == StreamAutoPlayMode.QUALITY_RANK &&
                previewPreferences?.preferConfirmedCache != false)
        val ticket = heroSourceStore.begin(key, SourcePrefetchPhase.SEARCHING, priority)
        heroSourceStore.complete(ticket, HERO_SOURCE_VISUAL_TIMEOUT_MS, ::ownsRequest) {
            val groups = metadata.await()
            if (!ownsRequest()) return@complete SourcePrefetchSignal(key, SourcePrefetchPhase.UNAVAILABLE, null)
            val ranking = viewModelScope.async(Dispatchers.Default) {
                val selection = prefetchSelectionSupplier.rankForPrefetch(
                    groups, target.contentId, target.season, target.episode,
                    type = target.type, videoId = target.videoId, profileId = profile.id,
                    contentName = _uiState.value.meta?.takeIf { it.id == target.contentId }?.name,
                    expectedLanguage = settings.language,
                    cinemaPreview = settings.cinema != null
                ) ?: return@async SourcePrefetchSignal(key, SourcePrefetchPhase.EMPTY, null)
                currentCoroutineContext().ensureActive()
                if (!ownsRequest()) return@async SourcePrefetchSignal(key, SourcePrefetchPhase.UNAVAILABLE, null)
                StreamPrefetchCache.rememberSelection(key, groups, selection)
                val usesQualityRank = selection.snapshot.inputs.mode == StreamAutoPlayMode.QUALITY_RANK
                prefetchSelectionSupplier.rankedSignal(key, selection).copy(
                    priority = SourcePrefetchPriority(
                        selection.snapshot.inputs.mode, selection.snapshot.preferences,
                        settings.audio, settings.subtitles,
                        prefersCache = usesQualityRank && selection.snapshot.preferences?.preferConfirmedCache != false
                    )
                )
            }
            try {
                withTimeoutOrNull(HERO_SOURCE_RANK_TIMEOUT_MS) { ranking.await() }
                    ?: SourcePrefetchSignal(key, SourcePrefetchPhase.TIMED_OUT, null)
            } finally {
                ranking.cancel()
            }
        }
    }

    /**
     * Prefetch for an episode picked from the list. The hero button's target
     * and the top Continue Watching entry are prefetched elsewhere; without this
     * any OTHER episode starts from cold: full scrape, full rank, full debrid
     * resolve, all after the press.
     *
     * MetaDetailsContent does not receive the ViewModel, but the episode focus
     * callback already writes lastFocusedEpisodeIdBySeason here, so this hooks
     * into that callback rather than adding a MetaDetailsEvent.
     *
     * Focus is not intent, so this is debounced harder than the hero path. The
     * warmer yields to the hero request. Resolution and media access require
     * an explicit playback selection.
     */
    fun onEpisodeFocusedForPrefetch(episode: Video) {
        val meta = _uiState.value.meta ?: return
        if (episode.id.isBlank()) return
        episodeFocusPrefetchRequests.tryEmit(
            StreamPrefetchTarget(
                type = meta.apiType,
                videoId = episode.id,
                season = episode.season,
                episode = episode.episode,
                contentId = meta.id
            )
        )
    }

    private val episodeFocusPrefetchRequests =
        MutableSharedFlow<StreamPrefetchTarget>(extraBufferCapacity = 16)

    private val episodeFocusPrefetchObserver: Job = viewModelScope.launch {
        episodeFocusPrefetchRequests
            .distinctUntilChanged()
            .collectLatest { target ->
                val profile = currentSourceProfile() ?: return@collectLatest
                delay(EPISODE_FOCUS_PREFETCH_DEBOUNCE_MS)
                warmDetailTarget(target, profile, "episode_focus")
            }
    }

    private val streamPrefetchObserver: Job = viewModelScope.launch {
        _uiState
            .map { state ->
                val meta = state.meta
                val ntw = state.nextToWatch
                val nextId = ntw?.nextVideoId
                when {
                    meta == null -> null
                    // Fork: caught-up is checked BEFORE nextId - the
                    // caught-up target is the non-null LAST episode, which
                    // would otherwise match the branch below and key the hero
                    // line to a replay the user did not ask to preview.
                    ntw?.isCaughtUp == true -> null
                    // Series: the hero button plays this exact video id.
                    nextId != null -> StreamPrefetchTarget(meta.apiType, nextId, ntw?.nextSeason, ntw?.nextEpisode, meta.id)
                    // Movie: the hero button plays the meta id itself.
                    state.seasons.isEmpty() -> StreamPrefetchTarget(meta.apiType, meta.id, null, null, meta.id)
                    else -> null
                }
            }
            .distinctUntilChanged()
            .combine(detailsResumed) { target, resumed -> target.takeIf { resumed } }
            .combine(sourceProfile) { target, profile -> target to profile }
            .combine(StreamPrefetchCache.speculationAllowed) { (target, profile), allowed ->
                Triple(target, profile, allowed)
            }
            .distinctUntilChanged()
            .collectLatest { (target, profile) ->
                heroSourceStore.clear()
                if (target == null || profile == null) return@collectLatest
                heroSettings(profile).collectLatest { settings ->
                    heroSourceStore.clear()
                    observeHeroRequest(target, settings, profile)
                }
            }
    }

    private val _posterCardCornerRadiusDp = MutableStateFlow(12)
    val posterCardCornerRadiusDp: StateFlow<Int> = _posterCardCornerRadiusDp.asStateFlow()

    private val localizedContext: Context
        get() = context.withAppLocale()
    val effectiveAutoplayEnabled = playerSettingsDataStore.playerSettings
        .map(StreamAutoPlayPolicy::isEffectivelyEnabled)
        .distinctUntilChanged()

    private var idleTimerJob: Job? = null
    private var trailerFetchJob: Job? = null
    private var sharedTrailerJob: Job? = null
    private var officialTrailerOwner: OfficialTrailerUiOwner? = null
    private var trailerLookupInterrupted = false
    private var trailerCandidateProfile: SourceProfile? = null
    private var currentTrailerSource: com.nuvio.tv.data.trailer.TrailerPlaybackSource? = null
    private var moreLikeThisJob: Job? = null
    private var collectionJob: Job? = null

    val lastFocusedEpisodeIdBySeason = androidx.compose.runtime.mutableStateMapOf<Int, String>()
    private var parentalGuideJob: Job? = null
    private var trailerLookupKey: Triple<String, String?, List<String>>? = null
    private var parentalGuideImdbId: String? = null
    private var nextToWatchJob: Job? = null
    @Volatile
    private var nextToWatchFromData = false

    @Volatile
    private var serverStates: List<com.nuvio.tv.data.mediaserver.ServerUserState> = emptyList()
    private var serverStatesJob: Job? = null
    private val serverUnmarks = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Long>()
    private var commentsJob: Job? = null
    private var commentsLoadMoreJob: Job? = null
    private var pendingDefaultLibraryToggle: LibraryEntryInput? = null

    private var trailerDelayMs = 7000L
    private var trailerAutoplayEnabled = false
    private var trailerPlayInBackground = false
    private var trailerHasPlayed = false
    private var trailerPlaybackRetriedAtMs: Long? = null
    private var sharedTrailerRetriedYtId: String? = null
    private var suppressSeasonAutoSwitch = false

    private var isPlayButtonFocused = false
    private var hideUnreleasedContent = false
    private var traktAuthenticated = false
    private var moreLikeThisSourcePreference = com.nuvio.tv.data.local.MoreLikeThisSourcePreference.TRAKT

    /** Content ID used for watch-progress and watched-items lookups.
     *  Starts as the navigation [itemId] (which may be "tmdb:123") and is
     *  updated to [Meta.id] once meta loads (typically an IMDB ID like "tt0396375").
     *  This ensures progress is read from the same key it was written under. */
    private val _effectiveContentId = MutableStateFlow(itemId)
    private val _optimisticMarks = mutableSetOf<Pair<Int, Int>>()
    private val _optimisticUnmarks = mutableSetOf<Pair<Int, Int>>()

    init {
        viewModelScope.launch {
            tmdbSettingsDataStore.settings.map { it.showComments }.distinctUntilChanged().collect { enabled ->
                if (enabled) {
                    _uiState.value.meta?.let(::loadComments)
                } else {
                    commentsJob?.cancel()
                    commentsLoadMoreJob?.cancel()
                    _uiState.update {
                        it.copy(
                            comments = emptyList(), commentsCurrentPage = 0, commentsPageCount = 0,
                            isCommentsLoadingMore = false, shouldShowCommentsSection = false, selectedComment = null
                        )
                    }
                }
            }
        }
        if (com.nuvio.tv.domain.model.ScoutFeature.available) {
            com.nuvio.tv.core.scout.ScoutOpenedLog.mark(context, profileManager.activeProfileId.value, itemId, itemType)
        }
        posterOptions.bind(viewModelScope)
        observeMetaViewSettings()
        observeTrailerAutoplaySettings()
        observeTrailerPlaybackFailures()
        observeTrackingRecommendations()
        observeLibraryState()
        observeWatchProgress()
        observeMovieResumeProgress()
        observeWatchedEpisodes()
        observeMovieWatched()
        observeRelatedWatchedStatus()
        observeBlurUnwatchedEpisodes()
        observeEpisodeOptionsOverlayStyle()
        observeEpisodeSynopsisUnderRow()
        observeOverallRatingsVisibility()
        observeDetailImdbRatingsVisibility()
        viewModelScope.launch {
            layoutPreferenceDataStore.posterCardCornerRadiusDp
                .collect { _posterCardCornerRadiusDp.value = it }
        }
        observeShowFullReleaseDate()
        observeHideUnreleasedContent()
        loadMeta()
    }

    private fun observeHideUnreleasedContent() {
        viewModelScope.launch {
            layoutPreferenceDataStore.hideUnreleasedContent
                .distinctUntilChanged()
                .collectLatest { enabled ->
                    hideUnreleasedContent = enabled
                }
        }
    }

    private fun observeMetaViewSettings() {
        viewModelScope.launch {
            layoutPreferenceDataStore.detailPageTrailerButtonEnabled
                .distinctUntilChanged()
                .collectLatest { enabled ->
                    _uiState.update { state ->
                        if (state.trailerButtonEnabled == enabled) {
                            state
                        } else {
                            state.copy(trailerButtonEnabled = enabled)
                        }
                    }
                }
        }
    }

    private fun observeTrackingRecommendations() {
        viewModelScope.launch {
            traktSettingsDataStore.moreLikeThisSource.collectLatest { source ->
                moreLikeThisSourcePreference = source
            }
        }
        viewModelScope.launch {
            traktAuthDataStore.isAuthenticated.distinctUntilChanged().collectLatest { authenticated ->
                traktAuthenticated = authenticated
                _uiState.value.meta?.let(::loadMoreLikeThisAsync)
            }
        }
    }

    private fun setTrailerPlaybackState(
        isPlaying: Boolean,
        showControls: Boolean,
        hideLogo: Boolean,
        isBackgroundPlaying: Boolean = false
    ) {
        _uiState.update { state ->
            if (state.isTrailerPlaying == isPlaying &&
                state.isBackgroundTrailerPlaying == isBackgroundPlaying &&
                state.showTrailerControls == showControls &&
                state.hideLogoDuringTrailer == hideLogo
            ) {
                state
            } else {
                state.copy(
                    isTrailerPlaying = isPlaying,
                    isBackgroundTrailerPlaying = isBackgroundPlaying,
                    showTrailerControls = showControls,
                    hideLogoDuringTrailer = hideLogo
                )
            }
        }
    }

    private fun updateNextToWatch(nextToWatch: NextToWatch, source: String, fromData: Boolean) {
        val current = _uiState.value.nextToWatch
        if (!shouldReplaceNextToWatch(current, nextToWatchFromData, nextToWatch, fromData)) {
            if (current == nextToWatch) {
                if (fromData) nextToWatchFromData = true
            } else {
                Log.d(TAG, "nextToWatch $source kept S${current?.nextSeason}E${current?.nextEpisode}, no data for S${nextToWatch.nextSeason}E${nextToWatch.nextEpisode}")
            }
            return
        }
        Log.d(TAG, "nextToWatch $source -> S${nextToWatch.nextSeason}E${nextToWatch.nextEpisode} resume=${nextToWatch.isResume} data=$fromData")
        nextToWatchFromData = fromData
        _uiState.update { state ->
            if (state.nextToWatch == nextToWatch) return@update state
            val nextSeason = nextToWatch.nextSeason
            val meta = state.meta
            val shouldSwitchSeason = !suppressSeasonAutoSwitch &&
                nextSeason != null &&
                nextSeason != state.selectedSeason &&
                meta != null &&
                state.seasons.contains(nextSeason)
            if (shouldSwitchSeason) {
                state.copy(
                    nextToWatch = nextToWatch,
                    selectedSeason = nextSeason,
                    episodesForSeason = getEpisodesForSeason(meta, nextSeason)
                )
            } else {
                state.copy(nextToWatch = nextToWatch)
            }
        }
    }

    private fun observeTrailerAutoplaySettings() {
        viewModelScope.launch {
            trailerSettingsDataStore.settings.collectLatest { settings ->
                trailerAutoplayEnabled = settings.enabled
                trailerDelayMs = settings.delaySeconds * 1000L
                trailerPlayInBackground = settings.playInBackground
                _uiState.update { state ->
                    if (state.pauseBackgroundTrailerOnScroll == settings.pauseOnScroll) {
                        state
                    } else {
                        state.copy(pauseBackgroundTrailerOnScroll = settings.pauseOnScroll)
                    }
                }
                if (!settings.enabled) {
                    idleTimerJob?.cancel()
                }
            }
        }
    }

    fun onEvent(event: MetaDetailsEvent) {
        when (event) {
            is MetaDetailsEvent.OnSeasonSelected -> selectSeason(event.season)
            is MetaDetailsEvent.OnEpisodeClick -> { /* Navigate to stream */ }
            MetaDetailsEvent.OnPlayClick -> { /* Start playback */ }
            MetaDetailsEvent.OnToggleLibrary -> toggleLibrary()
            MetaDetailsEvent.OnRetry -> loadMeta()
            MetaDetailsEvent.OnLoadMoreComments -> loadMoreComments()
            is MetaDetailsEvent.OnCommentSelected -> openCommentOverlay(event.review)
            is MetaDetailsEvent.OnAdvanceCommentOverlay -> advanceCommentOverlay(event.direction)
            MetaDetailsEvent.OnDismissCommentOverlay -> dismissCommentOverlay()
            MetaDetailsEvent.OnBackPress -> { /* Handle in screen */ }
            MetaDetailsEvent.OnUserInteraction -> handleUserInteraction()
            MetaDetailsEvent.OnPlayButtonFocused -> handlePlayButtonFocused()
            MetaDetailsEvent.OnTrailerButtonClick -> handleTrailerButtonClick()
            MetaDetailsEvent.OnTrailerEnded -> handleTrailerEnded()
            MetaDetailsEvent.OnTrailerBackPress -> handleTrailerBackPress()
            is MetaDetailsEvent.OnSharedTrailerSelected -> handleSharedTrailerSelected(event.trailer)
            MetaDetailsEvent.OnDismissSharedTrailer -> dismissSharedTrailerOverlay()
            MetaDetailsEvent.OnRetrySharedTrailer -> retrySharedTrailer()
            MetaDetailsEvent.OnToggleMovieWatched -> toggleMovieWatched()
            is MetaDetailsEvent.OnToggleEpisodeWatched -> toggleEpisodeWatched(event.video)
            is MetaDetailsEvent.OnMarkSeasonWatched -> markSeasonWatched(event.season)
            is MetaDetailsEvent.OnMarkSeasonUnwatched -> markSeasonUnwatched(event.season)
            is MetaDetailsEvent.OnMarkPreviousEpisodesWatched -> markPreviousEpisodesWatched(event.video)
            is MetaDetailsEvent.OnMarkPreviousSeasonsWatched -> markPreviousSeasonsWatched(event.season)
            MetaDetailsEvent.OnLibraryLongPress -> openListPicker()
            is MetaDetailsEvent.OnPickerMembershipToggled -> togglePickerMembership(event.listKey)
            MetaDetailsEvent.OnPickerSave -> savePickerMembership()
            MetaDetailsEvent.OnPickerDismiss -> dismissListPicker()
            MetaDetailsEvent.OnRemovalConfirmed -> confirmPickerRemoval()
            MetaDetailsEvent.OnRemovalCancelled -> cancelPickerRemoval()
            MetaDetailsEvent.OnClearMessage -> clearMessage()
            MetaDetailsEvent.OnLifecyclePause -> handleLifecyclePause()
            MetaDetailsEvent.OnLifecycleResume -> handleLifecycleResume()
        }
    }

    private fun observeLibraryState() {
        viewModelScope.launch {
            libraryRepository.sourceMode
                .distinctUntilChanged()
                .collectLatest { sourceMode ->
                    _uiState.update { state ->
                        if (state.librarySourceMode == sourceMode) {
                            state
                        } else {
                            state.copy(librarySourceMode = sourceMode)
                        }
                    }
                }
        }

        viewModelScope.launch {
            libraryRepository.membershipListTabs
                .distinctUntilChanged()
                .collectLatest { tabs ->
                _uiState.update { state ->
                    val selectedMembership = state.pickerMembership
                    val filteredMembership = if (selectedMembership.isEmpty()) {
                        selectedMembership
                    } else {
                        tabs.associate { tab -> tab.key to (selectedMembership[tab.key] == true) }
                    }
                    if (state.libraryListTabs == tabs &&
                        state.pickerMembership == filteredMembership
                    ) {
                        state
                    } else {
                        state.copy(
                            libraryListTabs = tabs,
                            pickerMembership = filteredMembership
                        )
                    }
                }
            }
        }

        // Observe library/watchlist on the *same* (id, type) pair that
        // `toggleLibrary` writes via `meta.toLibraryEntryInput()`. Falling back
        // to navigation (itemId, itemType) until meta loads keeps the button
        // responsive but pre-meta (when toggle is unavailable anyway).
        val canonicalKey = _uiState
            .map { state ->
                val id = state.meta?.id?.takeIf { it.isNotBlank() } ?: itemId
                val type = state.meta?.apiType?.takeIf { it.isNotBlank() } ?: itemType
                id to type
            }
            .distinctUntilChanged()

        viewModelScope.launch {
            canonicalKey
                .flatMapLatest { (id, type) -> libraryRepository.isInLibrary(itemId = id, itemType = type) }
                .distinctUntilChanged()
                .collectLatest { inLibrary ->
                    _uiState.update { state ->
                        if (state.isInLibrary == inLibrary) state else state.copy(isInLibrary = inLibrary)
                    }
                }
        }

        viewModelScope.launch {
            canonicalKey
                .flatMapLatest { (id, type) -> libraryRepository.isInWatchlist(itemId = id, itemType = type) }
                .distinctUntilChanged()
                .collectLatest { inWatchlist ->
                    _uiState.update { state ->
                        if (state.isInWatchlist == inWatchlist) state else state.copy(isInWatchlist = inWatchlist)
                    }
                }
        }
    }

    private fun observeWatchProgress() {
        if (itemType.lowercase() == "movie") return
        viewModelScope.launch {
            _effectiveContentId.flatMapLatest { cid ->
                if (itemType.equals("other", ignoreCase = true)) {
                    // For "other" type, videos lack season/episode.
                    // Build progress map by matching video IDs to their
                    // position in the meta video list.
                    watchProgressRepository.allProgress.map { allProgress ->
                        val meta = _uiState.value.meta
                        val videos = meta?.videos ?: emptyList()
                        val progressByVideoId = allProgress
                            .filter { it.contentId == cid }
                            .associateBy { it.videoId }
                        val result = mutableMapOf<Pair<Int, Int>, WatchProgress>()
                        videos.forEachIndexed { index, video ->
                            val progress = progressByVideoId[video.id]
                            if (progress != null) {
                                // Use synthetic season=1, episode=index+1 as key
                                result[1 to (index + 1)] = progress
                            }
                        }
                        result as Map<Pair<Int, Int>, WatchProgress>
                    }
                } else {
                    watchProgressRepository.getAllEpisodeProgress(cid)
                }
            }
                .distinctUntilChanged()
                .collectLatest { progressMap ->
                _uiState.update { state ->
                    if (state.episodeProgressMap == progressMap) {
                        state
                    } else {
                        state.copy(episodeProgressMap = progressMap)
                    }
                }
                revalidateLocalWatchedEpisodesAgainstActiveProvider(progressMap)
                // Recalculate next to watch when progress changes
                reevaluateSeriesWatchedBadge()
                calculateNextToWatch()
            }
        }
    }

    private fun observeMovieResumeProgress() {
        if (!itemType.equals("movie", ignoreCase = true)) return

        viewModelScope.launch {
            _effectiveContentId
                .flatMapLatest { contentId -> watchProgressRepository.getProgress(contentId) }
                .distinctUntilChanged()
                .collectLatest { calculateNextToWatch() }
        }
    }

    private fun revalidateLocalWatchedEpisodesAgainstActiveProvider(
        providerProgressMap: Map<Pair<Int, Int>, WatchProgress>
    ) {
        if (itemType.equals("other", ignoreCase = true)) return
        if (itemType.equals("movie", ignoreCase = true)) return
        if (providerProgressMap.isEmpty()) return
        val hasCompletedEntries = providerProgressMap.values.any { it.isCompleted() }
        if (!hasCompletedEntries) return
        val profileId = profileManager.activeProfileId.value

        viewModelScope.launch(Dispatchers.IO) {
            if (!watchProgressRepository.activeProviderOwnsCompletedHistoryProjection()) return@launch
            if (profileManager.activeProfileId.value != profileId) return@launch

            val contentId = _effectiveContentId.value
            val localWatched = watchedItemsPreferences
                .getWatchedEpisodesForContent(contentId, profileId)
                .first()
            if (profileManager.activeProfileId.value != profileId) return@launch
            if (localWatched.isEmpty()) return@launch
            val loadedProgress = watchProgressRepository.activeProviderLoadedEpisodeProgress(contentId)
                ?: return@launch

            val staleEpisodes = staleLocalWatchedEpisodes(localWatched, providerProgressMap, loadedProgress)

            if (staleEpisodes.isNotEmpty()) {
                Log.d(TAG, "revalidateWatchedEpisodes: pruning ${staleEpisodes.size} stale entries for $contentId")
                watchedItemsPreferences.unmarkAsWatchedBatch(
                    contentId = contentId,
                    episodes = staleEpisodes.toList(),
                    profileId = profileId
                )
            }
        }
    }

    private fun observeWatchedEpisodes() {
        if (itemType.lowercase() == "movie") return
        viewModelScope.launch {
            _effectiveContentId.flatMapLatest { cid ->
                combine(
                    watchedItemsPreferences.getWatchedEpisodesForContent(cid),
                    watchProgressRepository.getAllEpisodeProgress(cid),
                    _uiState.map { it.meta?.videos }.distinctUntilChanged(),
                ) { localWatched, progressMap, videos ->
                    val fromProgress = progressMap.filterValues { it.isCompleted() }.keys
                    val merged = (localWatched + fromProgress).toMutableSet()
                    // Remove optimistic unmarks — episodes the user just batch-unmarked
                    // that may still linger in localWatched/fromProgress briefly.
                    merged -= _optimisticUnmarks
                    if (videos.isNullOrEmpty()) return@combine merged
                    for (video in videos) {
                        val s = video.season ?: continue
                        val e = video.episode ?: continue
                        val key = s to e
                        val watchedByVideoId = watchProgressRepository.isWatchedByVideoId(video.id, e)
                        val isWatched = resolveEpisodeWatchedState(
                            currentlyWatched = key in merged,
                            completedByProgress = key in fromProgress,
                            optimisticallyMarked = key in _optimisticMarks,
                            optimisticallyUnmarked = key in _optimisticUnmarks,
                            watchedByVideoId = watchedByVideoId
                        )
                        if (isWatched) merged += key else merged -= key
                    }
                    merged as Set<Pair<Int, Int>>
                }
            }
                .distinctUntilChanged()
                .collectLatest { watchedSet ->
                val previous = _uiState.value.watchedEpisodes
                _uiState.update { state ->
                    if (state.watchedEpisodes == watchedSet) {
                        state
                    } else {
                        state.copy(watchedEpisodes = watchedSet)
                    }
                }
                if (previous != watchedSet) onWatchedEpisodesChangedForServer()
                reevaluateSeriesWatchedBadge()
                calculateNextToWatch()
            }
        }
        // Re-calculate next-to-watch when "furthest episode" preference changes
        viewModelScope.launch {
            layoutPreferenceDataStore.nextUpFromFurthestEpisode
                .collectLatest {
                    calculateNextToWatch()
                }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun observeMovieWatched() {
        if (itemType.lowercase() != "movie") return
        viewModelScope.launch {
            _effectiveContentId.flatMapLatest { cid ->
                _uiState.map { it.meta?.imdbId?.takeIf { id -> id != cid && id.isNotBlank() } }
                    .distinctUntilChanged()
                    .flatMapLatest { videoId ->
                        watchProgressRepository.isWatched(cid, videoId = videoId)
                    }
            }
                .distinctUntilChanged()
                .collectLatest { watched ->
                _uiState.update { state ->
                    if (state.isMovieWatched == watched) state else state.copy(isMovieWatched = watched)
                }
            }
        }
    }

    private fun observeBlurUnwatchedEpisodes() {
        viewModelScope.launch {
            layoutPreferenceDataStore.blurUnwatchedEpisodes
                .distinctUntilChanged()
                .collectLatest { enabled ->
                _uiState.update { state ->
                    if (state.blurUnwatchedEpisodes == enabled) state else state.copy(blurUnwatchedEpisodes = enabled)
                }
                }
        }
    }

    private fun observeEpisodeOptionsOverlayStyle() {
        viewModelScope.launch {
            layoutPreferenceDataStore.episodeOptionsOverlayStyle
                .distinctUntilChanged()
                .collectLatest { style ->
                    _uiState.update { state ->
                        if (state.episodeOptionsOverlayStyle == style) {
                            state
                        } else {
                            state.copy(episodeOptionsOverlayStyle = style)
                        }
                    }
                }
        }
    }

    private fun observeEpisodeSynopsisUnderRow() {
        viewModelScope.launch {
            layoutPreferenceDataStore.episodeSynopsisUnderRow
                .distinctUntilChanged()
                .collectLatest { enabled ->
                    _uiState.update { state ->
                        if (state.episodeSynopsisUnderRow == enabled) state else state.copy(episodeSynopsisUnderRow = enabled)
                    }
                }
        }
    }

    suspend fun setEpisodeShuffle(settings: com.nuvio.tv.domain.model.EpisodeShuffleSettings): Boolean {
        val meta = uiState.value.meta ?: return false
        val profileId = profileManager.activeProfileId.value
        val previous = uiState.value.episodeShuffle
        return try {
            episodeShuffleStore.save(meta.id, settings, profileId)
            if (profileManager.activeProfileId.value != profileId) return false
            if (previous.enabled != settings.enabled || (settings.enabled && previous.includeWatched != settings.includeWatched)) {
                val message = when {
                    !settings.enabled -> R.string.shuffle_disabled
                    settings.includeWatched -> R.string.shuffle_enabled_all
                    else -> R.string.shuffle_enabled_unwatched
                }
                showMessage(localizedContext.getString(message))
            }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            showMessage(localizedContext.getString(R.string.shuffle_save_failed), isError = true)
            false
        }
    }

    private fun observeDetailImdbRatingsVisibility() {
        viewModelScope.launch {
            layoutPreferenceDataStore.detailImdbRatingsVisibility
                .distinctUntilChanged()
                .collectLatest { visibility ->
                    _uiState.update { state ->
                        if (state.detailImdbRatingsVisibility == visibility) {
                            state
                        } else {
                            state.copy(detailImdbRatingsVisibility = visibility)
                        }
                    }
                }
        }
    }

    private fun observeOverallRatingsVisibility() {
        viewModelScope.launch {
            layoutPreferenceDataStore.homeImdbRatingsVisibility
                .distinctUntilChanged()
                .collectLatest { visibility ->
                    _uiState.update { state ->
                        if (state.overallRatingsVisibility == visibility) {
                            state
                        } else {
                            state.copy(overallRatingsVisibility = visibility)
                        }
                    }
                }
        }
    }

    private fun observeRelatedWatchedStatus() {
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                watchProgressRepository.observeWatchedMovieIds(),
                watchedSeriesStateHolder.fullyWatchedSeriesIds
            ) { movieIds, seriesIds ->
                buildMap {
                    movieIds.forEach { id -> put("${id}|movie", true) }
                    seriesIds.forEach { id -> put("${id}|series", true) }
                }
            }.distinctUntilChanged().collect { status ->
                _uiState.update { state ->
                    if (state.relatedWatchedStatus == status) state else state.copy(relatedWatchedStatus = status)
                }
            }
        }
    }

    private fun observeShowFullReleaseDate() {
        viewModelScope.launch {
            layoutPreferenceDataStore.showFullReleaseDate
                .distinctUntilChanged()
                .collectLatest { enabled ->
                _uiState.update { state ->
                    if (state.showFullReleaseDate == enabled) state else state.copy(showFullReleaseDate = enabled)
                }
            }
        }
    }

    fun onHeroPresented(token: Int) {
        com.nuvio.tv.core.performance.DetailEntryTrace.mark("hero_ack")
        presentationGate.acknowledge(token)
    }
    fun onSecondaryContentRequested() {
        presentationGate.requestSecondary()
        secondaryContentReady.value = true
    }

    private suspend fun awaitHeroPresentation() {
        val token = presentationGate.begin()
        _uiState.update { it.copy(heroPresentationToken = token) }
        presentationGate.awaitPresentation()
    }

    private fun loadMeta() {
        metaLoadJob?.cancel()
        secondaryContentReady.value = false
        metaLoadJob = viewModelScope.launch {
            // Metadata timing instrument. Grep anchor: MetaTiming. metaLoadStartMs
            // is read in applyMetaWithEnrichment (always the next step on the
            // meta) to measure addon-meta-ready, enrich and total text-ready
            // latency. Logging only.
            metaLoadStartMs = android.os.SystemClock.elapsedRealtime()
            addonUrlsAtLoad = currentAddonUrls()
            cancelCommentsRequests()
            val mdbListSettings = mdbListSettingsDataStore.settings.first()
            val isMdbListActive = mdbListRepository.isAvailable(mdbListSettings)
            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    episodeRatingsBySeason = emptyMap(),
                    mdbListRatings = null,
                    isMdbListRatingsActive = isMdbListActive,
                    tmdbRating = null,
                    moreLikeThis = emptyList(),
                    moreLikeThisSource = null,
                    collection = emptyList(),
                    collectionName = null,
                    comments = emptyList(),
                    commentsCurrentPage = 0,
                    commentsPageCount = 0,
                    isCommentsLoadingMore = false,
                    shouldShowCommentsSection = false,
                    selectedComment = null,
                    isSharedTrailerOverlayVisible = false,
                    isSharedTrailerLoading = false,
                    sharedTrailerUrl = null,
                    sharedTrailerAudioUrl = null,
                    sharedTrailerErrorMessage = null,
                    selectedSharedTrailer = null
                )
            }

            val metaLookupId = resolveMetaLookupId(itemId = itemId, itemType = itemType)
            // Update effective content ID as early as possible so watch-progress
            // observers use the canonical (usually IMDB) ID, not the navigation ID.
            if (metaLookupId != itemId) {
                _effectiveContentId.value = metaLookupId
            }
            val preferExternal = layoutPreferenceDataStore.preferExternalMetaAddonDetail.first()

            if (preferExternal) {
                // 1) Try meta addons first
                metaRepository.getMetaFromAllAddons(type = itemType, id = metaLookupId).flowOn(MetaCaller(TITLE_PAGE_META_CALLER)).collect { result ->
                    when (result) {
                        is NetworkResult.Success -> {
                            applyMetaWithEnrichment(result.data)
                        }
                        is NetworkResult.Error -> {
                            // 2) Fallback: try originating addon if meta addons failed
                            val preferred = preferredAddonBaseUrl?.takeIf { it.isNotBlank() }
                            val preferredMeta: Meta? = preferred?.let { baseUrl ->
                                when (val fallbackResult = metaRepository.getMeta(addonBaseUrl = baseUrl, type = itemType, id = metaLookupId)
                                    .first { it !is NetworkResult.Loading }) {
                                    is NetworkResult.Success -> fallbackResult.data
                                    else -> null
                                }
                            }

                            if (preferredMeta != null) {
                                applyMetaWithEnrichment(preferredMeta)
                            } else if (tryApplyTmdbFallbackMeta()) {
                                Unit
                            } else {
                                val errorMsg = buildMetaLoadErrorMessage(result.message, metaLookupId)
                                _uiState.update { it.copy(isLoading = false, error = errorMsg) }
                                retryWhenAddonsChange()
                            }
                        }
                        NetworkResult.Loading -> {
                            _uiState.update { it.copy(isLoading = true) }
                        }
                    }
                }
            } else {
                // Original: prefer catalog addon
                val preferred = preferredAddonBaseUrl?.takeIf { it.isNotBlank() }
                val preferredMeta: Meta? = preferred?.let { baseUrl ->
                    when (val result = metaRepository.getMeta(addonBaseUrl = baseUrl, type = itemType, id = metaLookupId)
                        .first { it !is NetworkResult.Loading }) {
                        is NetworkResult.Success -> result.data
                        else -> null
                    }
                }

                if (preferredMeta != null) {
                    applyMetaWithEnrichment(preferredMeta)
                } else {
                    metaRepository.getMetaFromAllAddons(type = itemType, id = metaLookupId).flowOn(MetaCaller(TITLE_PAGE_META_CALLER)).collect { result ->
                        when (result) {
                            is NetworkResult.Success -> applyMetaWithEnrichment(result.data)
                            is NetworkResult.Error -> {
                                if (!tryApplyTmdbFallbackMeta()) {
                                    val errorMsg = buildMetaLoadErrorMessage(result.message, metaLookupId)
                                    _uiState.update { it.copy(isLoading = false, error = errorMsg) }
                                    retryWhenAddonsChange()
                                }
                            }
                            NetworkResult.Loading -> {
                                _uiState.update { it.copy(isLoading = true) }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun tryApplyTmdbFallbackMeta(): Boolean {
        val type = ContentType.fromString(itemType)
        val tmdbId = itemId
            .takeIf { it.startsWith("tmdb:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.substringBefore(':')
            ?.toIntOrNull()
            ?: runCatching {
                tmdbService.ensureTmdbId(itemId, itemType)?.toIntOrNull()
            }.getOrNull()
            ?: return false
        val settings = tmdbSettingsDataStore.settings.first()
        val enrichment = tmdbMetadataService.fetchEnrichment(
            tmdbId = tmdbId.toString(),
            contentType = type,
            language = settings.language,
            onHeroReady = { hero ->
                withContext(Dispatchers.Main.immediate) {
                    publishMetaToUi(Meta(
                        id = itemId, type = type, rawType = itemType,
                        name = hero.title ?: context.getString(R.string.detail_tmdb_fallback_title, tmdbId),
                        poster = hero.poster, posterShape = com.nuvio.tv.domain.model.PosterShape.POSTER,
                        background = hero.backdrop, logo = hero.logo, description = hero.description,
                        releaseInfo = hero.releaseInfo, imdbRating = hero.rating?.toFloat(),
                        genres = hero.genres, runtime = hero.runtimeMinutes?.toString(),
                        director = emptyList(), cast = emptyList(), videos = emptyList(),
                        country = null, awards = null, language = null, links = emptyList()
                    ))
                    awaitHeroPresentation()
                    secondaryContentReady.value = true
                }
            }
        ) ?: return false
        val meta = Meta(
            id = itemId,
            type = type,
            rawType = itemType,
            name = enrichment.localizedTitle ?: enrichment.originalTitle
                ?: context.getString(R.string.detail_tmdb_fallback_title, tmdbId),
            poster = enrichment.poster,
            posterShape = com.nuvio.tv.domain.model.PosterShape.POSTER,
            background = enrichment.backdrop,
            logo = enrichment.logo,
            description = enrichment.description,
            releaseInfo = enrichment.releaseInfo,
            status = enrichment.status,
            imdbRating = enrichment.rating?.toFloat(),
            genres = enrichment.genres,
            runtime = enrichment.runtimeMinutes?.toString(),
            director = enrichment.director,
            writer = enrichment.writer,
            cast = enrichment.castMembers.map { it.name },
            castMembers = enrichment.castMembers,
            videos = emptyList(),
            productionCompanies = enrichment.productionCompanies,
            networks = enrichment.networks,
            ageRating = enrichment.ageRating,
            country = enrichment.countries?.joinToString(", "),
            awards = null,
            language = enrichment.language,
            links = emptyList(),
            // Honor the "Disable Trailers in TMDB Enrichment" toggle even on
            // this synthetic fallback meta (issue #1647). The main enrichment
            // merge at the bottom of applyMetaWithEnrichment already gates on
            // settings.useTrailers; without the same gate here, the fallback
            // path would smuggle TMDB trailers in unconditionally.
            trailers = if (settings.useTrailers) enrichment.trailers else emptyList()
        )
        applyMetaWithEnrichment(meta)
        return true
    }

    private suspend fun resolveMetaLookupId(itemId: String, itemType: String): String {
        val raw = itemId.trim()
        if (!raw.startsWith("tmdb:", ignoreCase = true)) return raw

        val tmdbNumericId = raw
            .substringAfter(':', missingDelimiterValue = "")
            .substringBefore(':')
            .toIntOrNull()
            ?: return raw

        // Use a short timeout so a blocked TMDB API doesn't stall the detail screen.
        return kotlinx.coroutines.withTimeoutOrNull(5_000L) {
            tmdbService.tmdbToImdb(tmdbNumericId, itemType)
        }
            ?.takeIf { it.isNotBlank() }
            ?: raw
    }

    /** Opened before the addons finished loading (start-up, profile switch): try again once they arrive. */
    private fun retryWhenAddonsChange() {
        if (addonRetryJob?.isActive == true) return
        addonRetryJob = viewModelScope.launch {
            val before = addonUrlsAtLoad ?: currentAddonUrls()
            val addonUrls = addonRepository.getInstalledAddons().map { addons -> addons.enabledAddons().map { it.baseUrl } }
            withTimeoutOrNull(ADDON_RETRY_WINDOW_MS) { addonUrls.first { it != before } } ?: return@launch
            if (_uiState.value.error != null) loadMeta()
        }
    }

    private suspend fun currentAddonUrls(): List<String> =
        addonRepository.getInstalledAddons().first().enabledAddons().map { it.baseUrl }

    private fun buildMetaLoadErrorMessage(originalMessage: String?, lookupId: String): String {
        val base = originalMessage ?: "Failed to load metadata"
        return "$base\n\nID: $lookupId"
    }

    /**
     * Render-raw-first: publishes meta to the UI state only, the
     * part that makes the details screen appear. Split out of applyMeta so the
     * raw addon meta can be painted immediately, before the ~900ms TMDB
     * enrichment, then re-published (with backdrop/logo/etc.) on the enriched
     * pass. Side effects run once, on the enriched applyMeta below.
     */
    private fun publishMetaToUi(meta: Meta) {
        com.nuvio.tv.core.performance.DetailEntryTrace.mark("metadata_publish")
        // Update the effective content ID so watch-progress observers pick up
        // the canonical ID (e.g. IMDB "tt0396375") instead of the navigation ID
        // (which may be "tmdb:13836").  Don't downgrade from an IMDB ID to a
        // less canonical one (e.g. tmdb:): Trakt stores progress under IMDB.
        if (meta.id.isNotBlank() && meta.id != itemId) {
            val currentIsImdb = _effectiveContentId.value.startsWith("tt")
            val newIsImdb = meta.id.startsWith("tt")
            if (!currentIsImdb || newIsImdb) {
                _effectiveContentId.value = meta.id
            }
        }

        val seasons = if (meta.apiType.equals("tv", ignoreCase = true)) {
            meta.videos
                .filter { it.season != null || it.episode != null }
                .map { it.season ?: 0 }
                .distinct()
                .sorted()
        } else {
            meta.videos
                .mapNotNull { it.season }
                .distinct()
                .sorted()
                .ifEmpty {
                    // For "other" type content videos lack season/episode numbers.
                    // Treat them as a single virtual season so the episodes UI can display them.
                    if (meta.videos.isNotEmpty()) listOf(1) else emptyList()
                }
        }

        val defaultEpisodeSeason = findPreferredDefaultEpisode(meta)?.season
        // Prefer addon-specified default episode season, otherwise first regular season (> 0), fallback to season 0 (specials)
        val selectedSeason = defaultEpisodeSeason
            ?.takeIf { it in seasons }
            ?: seasons.firstOrNull { it > 0 }
            ?: seasons.firstOrNull()
            ?: 1
        val episodesForSeason = getEpisodesForSeason(meta, selectedSeason)

        _uiState.update {
            // If nextToWatch already set a season (from pre-computed remap), prefer it
            // over the default season selection.
            val effectiveSeason = it.nextToWatch?.nextSeason
                ?.takeIf { s -> s in seasons }
                ?: selectedSeason
            val effectiveEpisodes = if (effectiveSeason != selectedSeason) {
                getEpisodesForSeason(meta, effectiveSeason)
            } else {
                episodesForSeason
            }
            it.copy(
                isLoading = false,
                meta = meta,
                seasons = seasons,
                selectedSeason = effectiveSeason,
                episodesForSeason = effectiveEpisodes,
                error = null
            )
        }

    }

    private fun applyMeta(meta: Meta) {
        publishMetaToUi(meta)
        // Calculate next to watch after meta is loaded
        reevaluateSeriesWatchedBadge()
        calculateNextToWatch()

        // Start fetching trailer after meta is loaded
        trailerPlaybackRetriedAtMs = null
        refreshTrailerForMeta(meta)

        if (supportsComments(meta)) loadComments(meta)
    }

    /** Metadata timing instrument (grep anchor: MetaTiming). Set in loadMeta. */
    @Volatile
    private var metaLoadStartMs: Long = 0L

    private suspend fun applyMetaWithEnrichment(meta: Meta) {
        // Addon text is published first; TMDB hero artwork is published separately
        // before supplementary enrichment. META_APPLY records the final enriched state.
        android.util.Log.i(
            "MetaTiming",
            "META_FETCH ms=${android.os.SystemClock.elapsedRealtime() - metaLoadStartMs} id=${meta.id}"
        )
        publishMetaToUi(meta)
        // Queue now, but the job waits for hero readiness (or explicit Down navigation).
        if (!isServerItem) loadMoreLikeThisAsync(meta)
        awaitHeroPresentation()
        // Stabilize the local season/episode target before revealing the existing row.
        // Remote progress refinement still runs after enrichment.
        refreshNextToWatchFromSnapshot(meta, "meta")
        loadServerEpisodeStates(meta)
        loadParentalGuide(meta)
        fetchTrailerUrl()
        // Existing episodes/cast can appear with the hero; remote enrichment must not hold them back.
        secondaryContentReady.value = true
        // Retain the early best-source head start, after the first hero frame.
        launchEarlyStreamPrefetch(meta)
        val enrichT0 = android.os.SystemClock.elapsedRealtime()
        val enriched = if (isServerItem) meta else enrichMeta(meta)
        secondaryContentReady.value = true
        android.util.Log.i(
            "MetaTiming",
            "META_ENRICH ms=${android.os.SystemClock.elapsedRealtime() - enrichT0} " +
                "thread=${Thread.currentThread().name}"
        )

        // Pre-compute nextToWatch before applyMeta so the PlayButton text is stable
        // from the first composition. This prevents focus invalidation from late recomposition.
        refreshNextToWatchFromSnapshot(enriched, "enriched")

        android.util.Log.i(
            "MetaTiming",
            "META_APPLY total_ms=${android.os.SystemClock.elapsedRealtime() - metaLoadStartMs}"
        )
        viewModelScope.launch {
            healthStore.record(
                AddonHealthStore.METADATA_KEY,
                HealthOutcome.SUCCESS,
                android.os.SystemClock.elapsedRealtime() - metaLoadStartMs
            )
        }
        applyMeta(enriched)
        // Remote-progress correctness: the local read above can
        // land before the remote provider (Simkl/Trakt) has finished its initial
        // sync, seeding an empty progress map and a wrong "Play S1E1" instead of
        // "Resume". First paint stays fast (above); once remote signals loaded we
        // refine from the observed state. updateNextToWatch no-ops when the value is
        // unchanged, so this is free on the common local-only path.
        viewModelScope.launch {
            watchProgressRepository.observeRemoteProgressLoaded().first { it }
            withTimeoutOrNull(150L) {
                _uiState.first { it.episodeProgressMap.isNotEmpty() || it.watchedEpisodes.isNotEmpty() }
            }
            refreshNextToWatchFromSnapshot(enriched, "remote_refine")
        }
        loadParentalGuide(enriched)
        if (isServerItem) return
        viewModelScope.launch { loadMDBListRatings(enriched) }
    }

    private fun loadComments(meta: Meta) {
        if (!supportsComments(meta) || !tmdbSettingsDataStore.settings.value.showComments || tmdbService.apiKey().isBlank()) return
        if (_uiState.value.comments.isNotEmpty() || commentsJob?.isActive == true) return

        commentsJob?.cancel()
        commentsLoadMoreJob?.cancel()
        commentsJob = viewModelScope.launch {
            secondaryContentReady.first { it }
            presentationGate.awaitQuietPeriod(300L)
            try {
                val page = fetchPortugueseComments(meta, page = 1)

                _uiState.update { state ->
                    if (state.meta == null || state.meta.id != meta.id) {
                        state
                    } else {
                        state.copy(
                            comments = page.items,
                            commentsCurrentPage = page.currentPage,
                            commentsPageCount = page.pageCount,
                            isCommentsLoadingMore = false,
                            shouldShowCommentsSection = page.items.isNotEmpty(),
                            selectedComment = state.selectedComment?.let { selected ->
                                page.items.firstOrNull { it.id == selected.id }
                            }
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Failed to load TMDB reviews for ${meta.id}: ${error.message}")
                _uiState.update { state ->
                    if (state.meta == null || state.meta.id != meta.id) {
                        state
                    } else {
                        state.copy(
                            comments = emptyList(),
                            commentsCurrentPage = 0,
                            commentsPageCount = 0,
                            isCommentsLoadingMore = false,
                            shouldShowCommentsSection = false
                        )
                    }
                }
            }
        }
    }

    private data class PortugueseCommentsPage(
        val items: List<TmdbReview> = emptyList(),
        val currentPage: Int = 0,
        val pageCount: Int = 0
    )

    private suspend fun fetchPortugueseComments(meta: Meta, page: Int): PortugueseCommentsPage {
        val mediaType = if (meta.type == ContentType.MOVIE || meta.apiType == "movie") "movie" else "tv"
        val tmdbId = (tmdbService.ensureTmdbId(meta.id, mediaType, fallbackImdbId = meta.imdbId)
            ?: tmdbService.ensureTmdbId(itemId, mediaType, fallbackImdbId = meta.imdbId))
            ?.toIntOrNull()?.takeIf { it > 0 } ?: return PortugueseCommentsPage()
        val response = tmdbService.getPortugueseReviews(tmdbId, mediaType, page)
            ?: return PortugueseCommentsPage()
        val items = response.results.mapNotNull { review ->
            if (review.id.isBlank() || review.author.isBlank() || review.content.isBlank()) {
                return@mapNotNull null
            }
            TmdbReview(
                id = review.id,
                authorDisplayName = review.author.trim(),
                authorUsername = review.authorDetails?.username?.trim()?.takeUnless { it == review.author.trim() },
                comment = review.content.trim(),
                rating = review.authorDetails?.rating?.takeIf { it in 1.0..10.0 }
                    ?.toString()?.removeSuffix(".0"),
                createdAt = review.createdAt,
                updatedAt = review.updatedAt
            )
        }.distinctBy { it.id }
        return PortugueseCommentsPage(items, response.page, response.totalPages)
    }

    private fun supportsComments(meta: Meta?): Boolean {
        if (meta == null || isServerItem) return false
        return when (meta.type) {
            ContentType.MOVIE -> true
            ContentType.SERIES, ContentType.TV -> true
            else -> meta.apiType in listOf("movie", "series", "tv", "show")
        }
    }

    private fun loadMoreComments(selectNextAfterLoad: Boolean = false) {
        val state = _uiState.value
        val meta = state.meta ?: return
        if (!supportsComments(meta) || !tmdbSettingsDataStore.settings.value.showComments || !state.shouldShowCommentsSection) return
        if (state.isCommentsLoadingMore || state.commentsCurrentPage == 0) return
        if (state.commentsPageCount > 0 && state.commentsCurrentPage >= state.commentsPageCount) return

        val nextPage = state.commentsCurrentPage + 1
        val currentLastCommentId = state.comments.lastOrNull()?.id
        val selectedCommentId = state.selectedComment?.id

        commentsLoadMoreJob?.cancel()
        commentsLoadMoreJob = viewModelScope.launch {
            _uiState.update { current ->
                if (current.meta?.id != meta.id) current else current.copy(isCommentsLoadingMore = true)
            }

            try {
                val page = fetchPortugueseComments(meta, page = nextPage)

                _uiState.update { current ->
                    if (current.meta?.id != meta.id) {
                        current
                    } else {
                        val appended = page.items.filterNot { fetched ->
                            current.comments.any { existing -> existing.id == fetched.id }
                        }
                        val updatedComments = current.comments + appended
                        val shouldAdvanceSelection =
                            selectNextAfterLoad &&
                                current.selectedComment?.id == selectedCommentId &&
                                current.selectedComment?.id == currentLastCommentId &&
                                appended.isNotEmpty()

                        current.copy(
                            comments = updatedComments,
                            commentsCurrentPage = maxOf(current.commentsCurrentPage, page.currentPage),
                            commentsPageCount = page.pageCount,
                            isCommentsLoadingMore = false,
                            selectedComment = if (shouldAdvanceSelection) appended.first() else current.selectedComment
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Failed to load more TMDB reviews for ${meta.id}: ${error.message}")
                _uiState.update { current ->
                    if (current.meta?.id != meta.id) current else current.copy(isCommentsLoadingMore = false)
                }
            }
        }
    }

    private fun openCommentOverlay(review: TmdbReview) {
        _uiState.update { state ->
            state.copy(selectedComment = review)
        }
    }

    private fun advanceCommentOverlay(direction: Int) {
        if (direction == 0) return
        val state = _uiState.value
        val selected = state.selectedComment ?: return
        val selectedIndex = state.comments.indexOfFirst { it.id == selected.id }
        if (selectedIndex < 0) return

        val targetIndex = selectedIndex + direction
        if (targetIndex in state.comments.indices) {
            _uiState.update { current ->
                if (current.selectedComment?.id != selected.id) {
                    current
                } else {
                    current.copy(selectedComment = current.comments.getOrNull(targetIndex) ?: current.selectedComment)
                }
            }
            return
        }

        if (direction > 0) {
            loadMoreComments(selectNextAfterLoad = true)
        }
    }

    private fun dismissCommentOverlay() {
        _uiState.update { state ->
            state.copy(selectedComment = null)
        }
    }

    private fun cancelCommentsRequests() {
        commentsJob?.cancel()
        commentsLoadMoreJob?.cancel()
    }

    private fun loadMoreLikeThisAsync(meta: Meta) {
        moreLikeThisJob?.cancel()
        moreLikeThisJob = viewModelScope.launch {
            secondaryContentReady.first { it }
            presentationGate.awaitQuietPeriod(150L)
            val source = when {
                shouldLoadSimklMoreLikeThis() -> MoreLikeThisSource.SIMKL
                moreLikeThisSourcePreference == com.nuvio.tv.data.local.MoreLikeThisSourcePreference.WETRAKR &&
                    weTrakrRelatedService.isAvailable -> MoreLikeThisSource.WETRAKR
                shouldLoadTraktMoreLikeThis(meta) -> MoreLikeThisSource.TRAKT
                else -> {
                    val settings = tmdbSettingsDataStore.settings.first()
                    if (!shouldLoadMoreLikeThis(settings)) {
                        _uiState.update { it.copy(moreLikeThis = emptyList(), moreLikeThisSource = null) }
                        return@launch
                    }
                    MoreLikeThisSource.TMDB
                }
            }

            val rawRecommendations = when (source) {
                MoreLikeThisSource.TRAKT -> {
                    runCatching {
                        traktRelatedService.getRelated(
                            meta = meta,
                            fallbackItemId = itemId,
                            fallbackItemType = itemType
                        )
                    }.getOrElse {
                        Log.w(TAG, "Failed to load Trakt related titles for ${meta.id}: ${it.message}")
                        emptyList()
                    }
                }

                MoreLikeThisSource.WETRAKR -> {
                    runCatching {
                        weTrakrRelatedService.getRelated(meta, fallbackItemId = itemId)
                    }.getOrElse {
                        Log.w(TAG, "Failed to load WeTrakr related titles for ${meta.id}: ${it.message}")
                        emptyList()
                    }
                }

                MoreLikeThisSource.SIMKL -> {
                    runCatching {
                        simklRelatedService.getRelated(
                            meta = meta,
                            fallbackItemId = itemId,
                            fallbackItemType = itemType
                        )
                    }.getOrElse {
                        Log.w(TAG, "Failed to load Simkl related titles for ${meta.id}: ${it.message}")
                        emptyList()
                    }
                }

                MoreLikeThisSource.TMDB -> {
                    val settings = tmdbSettingsDataStore.settings.first()
                    val tmdbContentType = resolveTmdbContentType(meta)
                    val tmdbLookupType = tmdbContentType.toApiString()
                    val tmdbId = tmdbService.ensureTmdbId(meta.id, tmdbLookupType, fallbackImdbId = meta.imdbId)
                        ?: tmdbService.ensureTmdbId(itemId, itemType, fallbackImdbId = meta.imdbId)
                    if (tmdbId.isNullOrBlank()) {
                        _uiState.update { it.copy(moreLikeThis = emptyList(), moreLikeThisSource = null) }
                        return@launch
                    }

                    runCatching {
                        tmdbMetadataService.fetchMoreLikeThis(
                            tmdbId = tmdbId,
                            contentType = tmdbContentType,
                            language = settings.language
                        )
                    }.getOrElse {
                        Log.w(TAG, "Failed to load More like this for ${meta.id}: ${it.message}")
                        emptyList()
                    }
                }
            }

            val pattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
            val enabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
            val recommendations = if (hideUnreleasedContent) {
                val today = LocalDate.now()
                rawRecommendations.filterNot { it.isUnreleased(today) }
            } else {
                rawRecommendations
            }.withCustomPosterUrls(
                com.nuvio.tv.core.poster.patternForScreen(pattern, com.nuvio.tv.core.poster.CustomPosterScreen.DETAILS, enabledScreens)
            )

            _uiState.update { state ->
                if (state.meta == null || state.meta.id == meta.id) {
                    state.copy(
                        moreLikeThis = recommendations,
                        moreLikeThisSource = source.takeIf { recommendations.isNotEmpty() }
                    )
                } else {
                    state
                }
            }
        }
    }

    private fun shouldLoadMoreLikeThis(settings: TmdbSettings): Boolean {
        return settings.enabled && settings.useMoreLikeThis
    }

    private fun shouldLoadTraktMoreLikeThis(meta: Meta): Boolean {
        if (!traktAuthenticated) return false
        if (moreLikeThisSourcePreference != com.nuvio.tv.data.local.MoreLikeThisSourcePreference.TRAKT) return false
        return when (meta.type) {
            ContentType.MOVIE -> true
            ContentType.SERIES, ContentType.TV -> true
            else -> meta.apiType in listOf("movie", "series", "tv", "show")
        }
    }

    private fun shouldLoadSimklMoreLikeThis(): Boolean {
        if (moreLikeThisSourcePreference != com.nuvio.tv.data.local.MoreLikeThisSourcePreference.SIMKL) return false
        return simklAuthRepository.state.value.isAuthenticated
    }

    private fun loadCollectionAsync(collectionId: Int, collectionName: String?, settings: TmdbSettings) {
        collectionJob?.cancel()
        collectionJob = viewModelScope.launch {
            if (!settings.enabled || !settings.useCollections) {
                _uiState.update { it.copy(collection = emptyList(), collectionName = null) }
                return@launch
            }

            val collection = runCatching {
                tmdbMetadataService.fetchMovieCollection(
                    collectionId = collectionId,
                    language = settings.language
                )
            }.getOrElse {
                Log.w(TAG, "Failed to load collection $collectionId: ${it.message}")
                TmdbMovieCollection(name = null, items = emptyList())
            }

            val collectionPattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
            val collectionEnabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
            val filteredItems = if (hideUnreleasedContent) {
                val today = LocalDate.now()
                collection.items.filterNot { it.isUnreleased(today) }
            } else {
                collection.items
            }.withCustomPosterUrls(
                com.nuvio.tv.core.poster.patternForScreen(collectionPattern, com.nuvio.tv.core.poster.CustomPosterScreen.DETAILS, collectionEnabledScreens)
            )

            _uiState.update { state ->
                state.copy(
                    collection = filteredItems,
                    collectionName = collection.name ?: collectionName
                )
            }
        }
    }

    private suspend fun loadMDBListRatings(meta: Meta) {
        val settings = mdbListSettingsDataStore.settings.first()
        val isMdbListActive = mdbListRepository.isAvailable(settings)
        val ratingsResult = runCatching {
            mdbListRepository.getRatingsForMeta(
                meta = meta,
                fallbackItemId = itemId,
                fallbackItemType = itemType
            )
        }.getOrNull()

        _uiState.update { state ->
            state.copy(
                mdbListRatings = ratingsResult?.ratings,
                mdbListRatingOrder = settings.enabledRatingOrder(),
                isMdbListRatingsActive = isMdbListActive
            )
        }
    }

    private suspend fun loadParentalGuide(meta: Meta) {
        val imdbId = meta.id.split(":").firstOrNull()?.takeIf { it.startsWith("tt") }
            ?: meta.imdbId?.takeIf { it.startsWith("tt") }
        if (imdbId != null && imdbId == parentalGuideImdbId) return
        parentalGuideJob?.cancel()
        parentalGuideImdbId = imdbId
        val enabled = imdbId != null && playerSettingsDataStore.playerSettings.first().parentalGuideEnabled
        _uiState.update { it.copy(parentalGuide = emptyList(), parentalGuidePending = enabled) }
        if (!enabled) return
        parentalGuideJob = viewModelScope.launch {
            val entries = parentalGuideRepository.getParentalGuide(imdbId!!)?.rankedEntries().orEmpty()
            _uiState.update { it.copy(parentalGuide = entries, parentalGuidePending = false) }
        }
    }

    internal suspend fun loadEpisodeRatingsSeason(season: Int) {
        val state = _uiState.value
        val meta = state.meta ?: return
        if (season <= 0 || state.episodeRatingsBySeason[season]?.failed == false ||
            meta.videos.none { it.season == season && (it.episode ?: 0) > 0 }) return

        val supplied = episodeRatingsIdentity(meta.id, meta.imdbId, itemId)
        val isSeries = resolveTmdbContentType(meta) in listOf(ContentType.SERIES, ContentType.TV)
        val publicResult = if (!isServerItem && isSeries) try {
            val hasTmdbKey = tmdbService.apiKey().isNotBlank()
            val tmdb = supplied.tmdb ?: supplied.imdb?.takeIf { hasTmdbKey }?.let { tmdbService.imdbToTmdb(it, "tv") }
            val imdb = if (supplied.tmdb != null && hasTmdbKey &&
                supplied.imdb != null) {
                canonicalRatingsImdbId(tmdbService.tmdbToImdb(supplied.tmdb, "tv")) ?: supplied.imdb
            } else supplied.imdb
            if (imdb != null && supplied.imdb != null && imdb != supplied.imdb) EpisodeRatingsResult()
            else {
                val candidates = episodeRatingsCandidates(meta.videos, season, EpisodeRatingsIdentity(imdb, tmdb))
                imdbEpisodeRatingsRepository.getSeasonRatings(tmdb, season, candidates.keys)
            }
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            // A different screen can cancel a shared TMDB ID lookup while this screen is still visible.
            EpisodeRatingsResult(failed = true)
        } else EpisodeRatingsResult()
        currentCoroutineContext().ensureActive()
        val addon = addonEpisodeRatings(episodeRatingsCandidates(meta.videos, season, supplied), season)
        val result = publicResult.copy(ratings = addon + publicResult.ratings)
        _uiState.update { current ->
            if (current.meta?.id != meta.id || current.meta?.apiType != meta.apiType) current
            else current.copy(episodeRatingsBySeason = current.episodeRatingsBySeason + (season to result))
        }
    }

    private suspend fun enrichMeta(meta: Meta): Meta {
        val settings = tmdbSettingsDataStore.settings.first()
        if (!settings.enabled) return meta

        val tmdbContentType = resolveTmdbContentType(meta)
        val tmdbLookupType = tmdbContentType.toApiString()
        val tmdbId = tmdbService.ensureTmdbId(meta.id, tmdbLookupType, fallbackImdbId = meta.imdbId)
            ?: tmdbService.ensureTmdbId(itemId, itemType, fallbackImdbId = meta.imdbId)
            ?: return meta

        val isSeries = meta.apiType in listOf("series", "tv")
        val needsEpisodes = settings.useEpisodes && isSeries

        // Fetch the main TMDB enrichment on the render path; episode enrichment
        // is deferred to the background (see below).
        val tmdbT0 = android.os.SystemClock.elapsedRealtime()
        val enrichment = withContext(Dispatchers.IO) {
            tmdbMetadataService.fetchEnrichment(
                tmdbId = tmdbId,
                contentType = tmdbContentType,
                language = settings.language,
                onHeroReady = { hero ->
                    withContext(Dispatchers.Main.immediate) {
                        _uiState.update { state ->
                            val current = state.meta ?: meta
                            state.copy(
                                meta = current.copy(
                                    background = if (settings.useArtwork) hero.backdrop ?: current.background else current.background,
                                    logo = if (settings.useArtwork) hero.logo ?: current.logo else current.logo,
                                    description = if (settings.useBasicInfo) hero.description ?: current.description else current.description,
                                    genres = if (settings.useBasicInfo && hero.genres.isNotEmpty()) hero.genres else current.genres,
                                    runtime = if (settings.useDetails) hero.runtimeMinutes?.toString() ?: current.runtime else current.runtime
                                ),
                                tmdbRating = if (settings.useBasicInfo) hero.rating?.toFloat() ?: state.tmdbRating else state.tmdbRating
                            )
                        }
                        // The initial hero has already been presented. Do not block credits
                        // behind another image-presentation wait when enriched artwork arrives.
                    }
                }
            )
        }
        // Only the main enrichment (synopsis/cast/backdrop/logo/genres/...)
        // gates the render. Episode enrichment - the slow, series-only part,
        // up to ~7 s - is fetched in the background and merged into the
        // already-published meta, so the details text does not wait on it.
        // The merge changes only per-episode fields on the SAME video list,
        // and nextToWatch does not depend on it, so the hero button and focus
        // are unaffected.
        android.util.Log.i(
            "MetaTiming",
            "META_TMDB main_ms=${android.os.SystemClock.elapsedRealtime() - tmdbT0} " +
                "episodes=$needsEpisodes"
        )
        if (needsEpisodes) {
            launchEpisodeEnrichmentMerge(tmdbId, settings, meta.videos)
        }

        var updated = meta

        if (enrichment != null && settings.useArtwork) {
            updated = updated.copy(
                background = enrichment.backdrop ?: updated.background,
                logo = enrichment.logo ?: updated.logo
            )
        }

        if (enrichment != null && settings.useBasicInfo) {
            updated = updated.copy(
                name = enrichment.localizedTitle ?: updated.name,
                description = enrichment.description ?: updated.description
            )
            if (enrichment.genres.isNotEmpty()) {
                updated = updated.copy(genres = enrichment.genres)
            }
        }

        if (settings.useArtwork && !enrichment?.seasonPosters.isNullOrEmpty()) {
            updated = updated.copy(seasonPosters = enrichment?.seasonPosters.orEmpty())
        }

        // Store TMDB rating separately so it can be shown with its own icon on the details screen.
        if (enrichment?.rating != null && settings.useBasicInfo) {
            _uiState.update { it.copy(tmdbRating = enrichment.rating.toFloat()) }
        }

        if (enrichment != null && settings.useDetails) {
            updated = updated.copy(
                runtime = enrichment.runtimeMinutes?.toString() ?: updated.runtime,
                status = enrichment.status ?: updated.status,
                ageRating = enrichment.ageRating ?: updated.ageRating,
                country = enrichment.countries?.joinToString(", ") ?: updated.country,
                language = enrichment.language ?: updated.language
            )
        }

        if (enrichment != null && settings.useCredits) {
            val peopleCredits = buildList {
                addAll(enrichment.directorMembers)
                addAll(enrichment.writerMembers)
                addAll(enrichment.castMembers)
            }
                .filter { it.name.isNotBlank() }
                .distinctBy { it.tmdbId ?: (it.name.lowercase() + "|" + (it.character ?: "")) }

            if (peopleCredits.isNotEmpty()) {
                updated = updated.copy(
                    castMembers = peopleCredits,
                    cast = enrichment.castMembers.takeIf { it.isNotEmpty() }?.map { it.name } ?: updated.cast
                )
            }
            updated = updated.copy(
                director = if (enrichment.director.isNotEmpty()) enrichment.director else updated.director,
                writer = if (enrichment.writer.isNotEmpty()) enrichment.writer else updated.writer
            )
        }

        if (enrichment != null && settings.useProductions && enrichment.productionCompanies.isNotEmpty()) {
            updated = updated.copy(productionCompanies = enrichment.productionCompanies)
        }

        if (enrichment != null && settings.useNetworks && enrichment.networks.isNotEmpty()) {
            updated = updated.copy(networks = enrichment.networks)
        }

        if (enrichment != null && settings.useTrailers && enrichment.trailers.isNotEmpty()) {
            val mergedTrailers = mergeTrailers(
                existing = updated.trailers.filter { it.lang.equals("pt-BR", true) },
                incoming = enrichment.trailers.filter { it.lang.equals("pt-BR", true) }
            )
            if (mergedTrailers.isNotEmpty()) {
                updated = updated.copy(
                    trailers = mergedTrailers,
                    trailerYtIds = mergedTrailers.mapNotNull { it.ytId }.distinct()
                )
            }
        }

        if (enrichment?.collectionId != null) {
            loadCollectionAsync(enrichment.collectionId, enrichment.collectionName, settings)
        }

        return updated
    }

    /**
     * Episode enrichment (TMDB per-episode titles/overviews/air-dates/
     * stills/runtimes) is the slow, series-only part of TMDB enrichment - up to
     * ~7 s, against under 2 s for the main enrichment. It does not change the
     * episode SET, and neither the synopsis, cast, nor nextToWatch depend on it,
     * so it is fetched off the initial render path and merged into the
     * already-published meta when it lands. Details text and the hero button
     * render at main-enrichment speed; per-episode titles and stills fill in shortly after.
     */
    private fun launchEpisodeEnrichmentMerge(
        tmdbId: String,
        settings: TmdbSettings,
        baseVideos: List<Video>
    ) {
        viewModelScope.launch {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val episodeMap = try {
                withContext(Dispatchers.IO) {
                    tmdbMetadataService.fetchEpisodeEnrichment(
                        tmdbId = tmdbId,
                        seasonNumbers = baseVideos.mapNotNull { it.season }.distinct(),
                        language = settings.language
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyMap()
            }
            android.util.Log.i(
                "MetaTiming",
                "META_EPISODES ms=${android.os.SystemClock.elapsedRealtime() - t0} count=${episodeMap.size}"
            )
            if (episodeMap.isEmpty()) return@launch
            _uiState.update { state ->
                // applyMeta publishes meta microseconds after enrichMeta returns,
                // seconds before this fetch completes, so meta is set here. If it
                // somehow is not, skip rather than resurrect a stale meta.
                val current = state.meta ?: return@update state
                val enrichedMeta = current.copy(videos = enrichVideosWithEpisodes(current.videos, episodeMap, settings))
                state.copy(
                    meta = enrichedMeta,
                    episodesForSeason = getEpisodesForSeason(enrichedMeta, state.selectedSeason)
                )
            }
        }
    }

    private fun enrichVideosWithEpisodes(
        videos: List<Video>,
        episodeMap: Map<Pair<Int, Int>, com.nuvio.tv.core.tmdb.TmdbEpisodeEnrichment>,
        settings: TmdbSettings
    ): List<Video> = videos.map { video ->
        val key = if (video.season != null && video.episode != null) video.season to video.episode else null
        val ep = key?.let { episodeMap[it] }
        video.copy(
            title = if (settings.useEpisodes) ep?.title ?: video.title else video.title,
            overview = if (settings.useEpisodes) ep?.overview ?: video.overview else video.overview,
            released = selectEpisodeReleaseValue(
                addonReleased = video.released,
                tmdbAirDate = ep?.airDate,
                useTmdbReleaseDates = false
            ),
            thumbnail = if (settings.useEpisodes) ep?.thumbnail ?: video.thumbnail else video.thumbnail,
            runtime = if (settings.useEpisodes) ep?.runtimeMinutes ?: video.runtime else video.runtime
        )
    }

    private fun resolveTmdbContentType(meta: Meta): ContentType {
        val fromRoute = parseApiTypeToContentType(itemType)
        if (fromRoute != null) return fromRoute

        val fromMetaApi = parseApiTypeToContentType(meta.apiType)
        if (fromMetaApi != null) return fromMetaApi

        return when (meta.type) {
            ContentType.SERIES, ContentType.TV -> ContentType.SERIES
            ContentType.MOVIE -> ContentType.MOVIE
            else -> ContentType.MOVIE
        }
    }

    private fun parseApiTypeToContentType(apiType: String?): ContentType? {
        val normalized = apiType?.trim()?.lowercase().orEmpty()
        return when (normalized) {
            "movie", "film" -> ContentType.MOVIE
            "series", "tv", "show", "tvshow" -> ContentType.SERIES
            else -> null
        }
    }

    private fun selectSeason(season: Int) {
        val meta = _uiState.value.meta ?: return
        suppressSeasonAutoSwitch = true
        val episodes = getEpisodesForSeason(meta, season)
        _uiState.update {
            it.copy(
                selectedSeason = season,
                episodesForSeason = episodes
            )
        }
    }

    private fun getEpisodesForSeason(meta: Meta, season: Int): List<Video> {
        val videos = meta.videos
        if (meta.apiType.equals("tv", ignoreCase = true)) {
            // Match Mobile's groupedEpisodesForDisplay: ignore unnumbered EPG
            // rows and group videos without a season under specials (season 0).
            return videos
                .filter { it.season != null || it.episode != null }
                .filter { (it.season ?: 0) == season }
                .map { if (it.season == null) it.copy(season = 0) else it }
                .sortedBy { it.episode }
        }
        val filtered = videos.filter { it.season == season }
        if (filtered.isNotEmpty()) return filtered.sortedBy { it.episode }
        // Fallback: if no videos match the season (e.g. "other" type with
        // null seasons), return all videos with synthetic season/episode
        // numbers so the episode UI can track watched state.
        if (videos.isNotEmpty() && videos.all { it.season == null }) {
            return videos.mapIndexed { index, video ->
                video.copy(season = 1, episode = index + 1)
            }
        }
        return emptyList()
    }

    private fun reevaluateSeriesWatchedBadge() {
        val contentId = _effectiveContentId.value
        val meta = _uiState.value.meta ?: return
        val isSeries = meta.apiType.equals("series", ignoreCase = true) ||
            meta.apiType.equals("tv", ignoreCase = true)
        if (!isSeries) return

        val episodes = meta.watchableEpisodes()
        if (episodes.isEmpty()) return

        val watchedEpisodes = _uiState.value.watchedEpisodes
        val progressMap = _uiState.value.episodeProgressMap

        val allWatched = episodes.all { video ->
            val key = video.season!! to video.episode!!
            key in watchedEpisodes || progressMap[key]?.isCompleted() == true
        }

        val current = watchedSeriesStateHolder.fullyWatchedSeriesIds.value
        val allIds = buildSet {
            add(contentId)
            meta.id.takeIf { it.isNotBlank() && it != contentId }?.let { add(it) }
            itemId.takeIf { it.isNotBlank() && it != contentId }?.let { add(it) }
        }
        val updated = if (allWatched) current + allIds else current - allIds
        if (updated != current) {
            watchedSeriesStateHolder.updateWithValidation(updated, allIds)
        }
    }

    private fun calculateNextToWatch(source: String = "observer") {
        val meta = _uiState.value.meta ?: return
        val progressMap = _uiState.value.episodeProgressMap
        val watchedEpisodes = _uiState.value.watchedEpisodes
        val isSeries = meta.apiType.equals("series", ignoreCase = true) ||
            meta.apiType.equals("tv", ignoreCase = true)
        // Movie resume always follows its own progress; for series, a recompute from empty progress
        // must not clobber a good nextToWatch that the applyMetaWithEnrichment refine already set.
        val fromData = !isSeries || hasNextToWatchData(progressMap, watchedEpisodes, serverStates.size)
        if (!fromData && _uiState.value.nextToWatch != null) {
            return
        }
        nextToWatchJob?.cancel()

        nextToWatchJob = viewModelScope.launch {
            val nextToWatch = computeNextToWatch(meta, progressMap, watchedEpisodes)
            updateNextToWatch(nextToWatch, source, fromData)
        }
    }

    private suspend fun nextToWatchSnapshotInputs(): Pair<Map<Pair<Int, Int>, WatchProgress>, Set<Pair<Int, Int>>> {
        val cid = _effectiveContentId.value
        val state = _uiState.value
        return pickNextToWatchInputs(
            observedProgress = state.episodeProgressMap,
            observedWatched = state.watchedEpisodes,
            readProgress = { watchProgressRepository.getAllEpisodeProgress(cid).first() },
            readWatched = { watchedItemsPreferences.getWatchedEpisodesForContent(cid).first() }
        )
    }

    private suspend fun refreshNextToWatchFromSnapshot(meta: Meta, source: String) {
        val (progressMap, watchedEpisodes) = nextToWatchSnapshotInputs()
        updateNextToWatch(
            computeNextToWatch(meta, progressMap, watchedEpisodes),
            source,
            hasNextToWatchData(progressMap, watchedEpisodes, serverStates.size)
        )
    }

    private fun onWatchedEpisodesChangedForServer() {
        val now = System.currentTimeMillis()
        _optimisticUnmarks.forEach { serverUnmarks.putIfAbsent(it, now) }
        _optimisticMarks.forEach { serverUnmarks.remove(it) }
        if (serverStates.isEmpty()) return
        _uiState.value.meta?.let { loadServerEpisodeStates(it, reload = true) }
    }

    private fun loadServerEpisodeStates(meta: Meta, reload: Boolean = false) {
        if (meta.apiType !in listOf("series", "tv") || (!reload && serverStates.isNotEmpty())) return
        serverStatesJob?.cancel()
        serverStatesJob = viewModelScope.launch {
            val contentId = _effectiveContentId.value
            val states = withTimeoutOrNull(SERVER_STATES_TIMEOUT_MS) {
                serverEpisodeStates.load(meta.apiType, if (isServerItem) itemId else contentId)
            }.orEmpty()
            if (states.isEmpty()) return@launch
            serverStates = states
            calculateNextToWatch("server_states")
        }
    }

    private suspend fun computeNextToWatch(
        meta: Meta,
        localProgressMap: Map<Pair<Int, Int>, WatchProgress> = emptyMap(),
        localWatchedEpisodes: Set<Pair<Int, Int>> = emptySet()
    ): NextToWatch {
        val isSeries = meta.apiType in listOf("series", "tv")

        if (!isSeries) {
            val progress = watchProgressRepository.getProgress(_effectiveContentId.value).first()
            return if (progress != null && shouldResumeProgress(progress)) {
                NextToWatch(
                    watchProgress = progress,
                    isResume = true,
                    nextVideoId = meta.id,
                    nextSeason = null,
                    nextEpisode = null,
                    displayText = localizedContext.getString(R.string.detail_btn_resume)
                )
            } else {
                NextToWatch(
                    watchProgress = null,
                    isResume = false,
                    nextVideoId = meta.id,
                    nextSeason = null,
                    nextEpisode = null,
                    displayText = localizedContext.getString(R.string.detail_btn_play)
                )
            }
        }

        val allEpisodes = meta.videos
            .filter { it.season != null && it.episode != null }
            .filter { it.available != false }
            .sortedWith(compareBy({ it.season }, { it.episode }))

        if (allEpisodes.isEmpty()) {
            return NextToWatch(
                watchProgress = null,
                isResume = false,
                nextVideoId = meta.id,
                nextSeason = null,
                nextEpisode = null,
                displayText = localizedContext.getString(R.string.detail_btn_play)
            )
        }

        val nonSpecialEpisodes = allEpisodes.filter { (it.season ?: 0) > 0 }
        val episodePool = if (nonSpecialEpisodes.isNotEmpty()) nonSpecialEpisodes else allEpisodes
        val (progressMap, watchedEpisodes) = com.nuvio.tv.data.mediaserver.mergeServerEpisodeStates(
            serverStates.withoutUnmarked(serverUnmarks.toMap()), localProgressMap, localWatchedEpisodes,
            _effectiveContentId.value, episodePool
        )
        val useFurthestEpisode = layoutPreferenceDataStore.nextUpFromFurthestEpisode.first()
        val latestSeriesProgress = if (useFurthestEpisode) {
            // When using furthest episode mode, consider both progressMap entries
            // AND watchedEpisodes (batch marks) to find the furthest watched episode.
            val furthestFromProgress = progressMap.values
                .filter { it.isCompleted() || shouldResumeProgress(it) }
                .maxWithOrNull(
                    compareBy<WatchProgress> { it.season ?: 0 }
                        .thenBy { it.episode ?: 0 }
                )
            val furthestFromWatched = watchedEpisodes
                .maxWithOrNull(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })
                ?.let { (s, e) ->
                    // Only use watchedEpisodes entry if it's further than progressMap
                    val progressFurthest = furthestFromProgress?.let { (it.season ?: 0) to (it.episode ?: 0) }
                    if (progressFurthest == null || s > progressFurthest.first || (s == progressFurthest.first && e > progressFurthest.second)) {
                        episodePool.firstOrNull { it.season == s && it.episode == e }?.let { video ->
                            WatchProgress(
                                contentId = _effectiveContentId.value,
                                contentType = "series",
                                name = "",
                                poster = null, backdrop = null, logo = null,
                                videoId = video.id,
                                season = video.season,
                                episode = video.episode,
                                episodeTitle = video.title,
                                position = 1L, duration = 1L,
                                lastWatched = System.currentTimeMillis(),
                                progressPercent = 100f
                            )
                        }
                    } else null
                }
            furthestFromWatched ?: furthestFromProgress
        } else {
            progressMap.values
                .sortedWith(
                    compareByDescending<WatchProgress> { it.lastWatched }
                        .thenByDescending { it.season ?: 0 }
                        .thenByDescending { it.episode ?: 0 }
                )
                .firstOrNull()
        }
        val effectiveLatestProgress = latestSeriesProgress ?: run {
            if (watchedEpisodes.isEmpty()) null
            else {
                val watchedWithTimestamps = watchedItemsPreferences
                    .getWatchedEpisodesWithTimestamps(_effectiveContentId.value)
                    .first()
                val highest = watchedWithTimestamps.entries
                    .maxWithOrNull(compareBy<Map.Entry<Pair<Int, Int>, Long>> { it.value }
                        .thenBy { it.key.first }
                        .thenBy { it.key.second })
                highest?.let { (key, watchedAt) ->
                    val (s, e) = key
                    episodePool.firstOrNull { it.season == s && it.episode == e }?.let { video ->
                        WatchProgress(
                            contentId = _effectiveContentId.value,
                            contentType = "series",
                            name = "",
                            poster = null, backdrop = null, logo = null,
                            videoId = video.id,
                            season = video.season,
                            episode = video.episode,
                            episodeTitle = video.title,
                            position = 1L, duration = 1L,
                            lastWatched = watchedAt,
                            progressPercent = 100f
                        )
                    }
                }
            }
        }
        val defaultEpisode = findPreferredDefaultEpisode(meta)?.takeIf { preferred ->
            episodePool.any { it.id == preferred.id }
        }

        return buildNextToWatchFromLatestProgress(
            latestProgress = effectiveLatestProgress,
            episodes = episodePool,
            fallbackProgressMap = progressMap,
            watchedEpisodes = watchedEpisodes,
            metaId = meta.id,
            defaultEpisode = defaultEpisode,
            isRewatchMode = !useFurthestEpisode
        )
    }

    private fun buildNextToWatchFromLatestProgress(
        latestProgress: WatchProgress?,
        episodes: List<Video>,
        fallbackProgressMap: Map<Pair<Int, Int>, WatchProgress>,
        watchedEpisodes: Set<Pair<Int, Int>> = emptySet(),
        metaId: String,
        defaultEpisode: Video? = null,
        isRewatchMode: Boolean = false
    ): NextToWatch {
        if (episodes.isEmpty()) {
            return NextToWatch(
                watchProgress = null,
                isResume = false,
                nextVideoId = metaId,
                nextSeason = null,
                nextEpisode = null,
                displayText = localizedContext.getString(R.string.detail_btn_play)
            )
        }

        val anchoredProgress = resolveNextToWatchLatestProgress(
            latestProgress = latestProgress,
            progressEntries = fallbackProgressMap.values,
            isResumable = ::shouldResumeProgress
        )

        if (anchoredProgress?.season != null && anchoredProgress.episode != null) {
            val season = anchoredProgress.season
            val episode = anchoredProgress.episode
            val matchedIndex = episodes.indexOfFirst { it.season == season && it.episode == episode }

            if (shouldResumeProgress(anchoredProgress)) {
                val matchedEpisode = if (matchedIndex >= 0) episodes[matchedIndex] else null
                return NextToWatch(
                    watchProgress = anchoredProgress,
                    isResume = true,
                    nextVideoId = matchedEpisode?.id ?: anchoredProgress.videoId,
                    nextSeason = season,
                    nextEpisode = episode,
                    displayText = localizedContext.getString(R.string.detail_btn_resume_episode, season, episode)
                )
            }

            if (anchoredProgress.isCompleted() && matchedIndex >= 0) {
                if (isRewatchMode) {
                    // In rewatch mode, simply take the next episode regardless of watched state
                    val next = episodes.getOrNull(matchedIndex + 1)
                    if (next != null) {
                        return NextToWatch(
                            watchProgress = null,
                            isResume = false,
                            nextVideoId = next.id,
                            nextSeason = next.season,
                            nextEpisode = next.episode,
                            displayText = localizedContext.getString(R.string.detail_btn_next_episode, next.season, next.episode)
                        )
                    }
                } else {
                    // Normal mode: skip already watched episodes
                    val nextUnwatched = episodes.subList(matchedIndex + 1, episodes.size)
                        .firstOrNull { candidate ->
                            val s = candidate.season ?: return@firstOrNull true
                            val e = candidate.episode ?: return@firstOrNull true
                            val progress = fallbackProgressMap[s to e]
                            val isWatched = progress?.isCompleted() == true || (s to e) in watchedEpisodes
                            !isWatched
                        }
                    if (nextUnwatched != null) {
                        return NextToWatch(
                            watchProgress = null,
                            isResume = false,
                            nextVideoId = nextUnwatched.id,
                            nextSeason = nextUnwatched.season,
                            nextEpisode = nextUnwatched.episode,
                            displayText = localizedContext.getString(R.string.detail_btn_next_episode, nextUnwatched.season, nextUnwatched.episode)
                        )
                    }
                }
            }
        }

        var resumeEpisode: Video? = null
        var resumeProgress: WatchProgress? = null
        var nextUnwatchedEpisode: Video? = null

        for (episode in episodes) {
            val season = episode.season ?: continue
            val ep = episode.episode ?: continue
            val progress = fallbackProgressMap[season to ep]

            if (progress != null) {
                if (shouldResumeProgress(progress)) {
                    resumeEpisode = episode
                    resumeProgress = progress
                    break
                } else if (progress.isCompleted()) {
                    continue
                }
            }
            // Check watchedEpisodes — covers both batch marks and episodes
            // that haven't propagated to episodeProgressMap yet.
            if (progress == null && (season to ep) in watchedEpisodes) {
                continue
            }
            if (progress == null) {
                if (nextUnwatchedEpisode == null) {
                    nextUnwatchedEpisode = episode
                }
                if (resumeEpisode == null) {
                    break
                }
            }
        }

        return when {
            resumeEpisode != null && resumeProgress != null -> {
                NextToWatch(
                    watchProgress = resumeProgress,
                    isResume = true,
                    nextVideoId = resumeEpisode.id,
                    nextSeason = resumeEpisode.season,
                    nextEpisode = resumeEpisode.episode,
                    displayText = localizedContext.getString(R.string.detail_btn_resume_episode, resumeEpisode.season, resumeEpisode.episode)
                )
            }
            nextUnwatchedEpisode != null -> {
                val hasWatchedSomething = fallbackProgressMap.isNotEmpty()
                val preferredEpisode = if (hasWatchedSomething) nextUnwatchedEpisode else (defaultEpisode ?: nextUnwatchedEpisode)
                val s = preferredEpisode.season
                val e = preferredEpisode.episode
                NextToWatch(
                    watchProgress = null,
                    isResume = false,
                    nextVideoId = preferredEpisode.id,
                    nextSeason = s,
                    nextEpisode = e,
                    displayText = if (hasWatchedSomething) {
                        localizedContext.getString(R.string.detail_btn_next_episode, s, e)
                    } else {
                        localizedContext.getString(R.string.detail_btn_play_episode, s, e)
                    }
                )
            }
            else -> {
                // Fork: this branch is reached only when every
                // available episode is watched and none is resumable - e.g.
                // the newest aired episode of an ongoing series was just
                // finished and the next is unreleased. Target the LAST episode
                // (an honest replay, not S1E1) and flag
                // the state so the hero source line suppresses itself.
                val lastEpisode = episodes.lastOrNull()
                NextToWatch(
                    watchProgress = null,
                    isResume = false,
                    nextVideoId = lastEpisode?.id ?: metaId,
                    nextSeason = lastEpisode?.season,
                    nextEpisode = lastEpisode?.episode,
                    displayText = if (lastEpisode != null) {
                        localizedContext.getString(R.string.detail_btn_play_episode, lastEpisode.season, lastEpisode.episode)
                    } else {
                        localizedContext.getString(R.string.detail_btn_play)
                    },
                    isCaughtUp = true
                )
            }
        }
    }

    private fun findPreferredDefaultEpisode(meta: Meta): Video? {
        val defaultVideoId = meta.behaviorHints?.defaultVideoId ?: return null
        return meta.videos.firstOrNull { it.id == defaultVideoId && it.available != false }
    }

    // Same rule the player uses to resume, so Resume never restarts from 0
    private fun shouldResumeProgress(progress: WatchProgress): Boolean = progress.isInProgress()

    private fun toggleLibrary() {
        if (
            _uiState.value.defaultLibraryTogglePending ||
            _uiState.value.removalConfirmations.isNotEmpty()
        ) {
            return
        }
        val meta = _uiState.value.meta ?: return
        viewModelScope.launch {
            val input = meta.toLibraryEntryInput()
            val wasInWatchlist = _uiState.value.isInWatchlist
            val wasInLibrary = _uiState.value.isInLibrary
            _uiState.update { it.copy(defaultLibraryTogglePending = true) }
            runCatching {
                toggleDefaultWithTimeout(input)
            }.onSuccess { result ->
                if (result.requiresRemovalConfirmation) {
                    pendingDefaultLibraryToggle = input
                    _uiState.update {
                        it.copy(
                            defaultLibraryTogglePending = false,
                            removalConfirmations = result.requiredRemovalConfirmations
                        )
                    }
                    return@onSuccess
                }
                pendingDefaultLibraryToggle = null
                _uiState.update { it.copy(defaultLibraryTogglePending = false) }
                val message = if (result.added ?: !(wasInLibrary || wasInWatchlist)) {
                    localizedContext.getString(R.string.detail_added_to_library)
                } else {
                    localizedContext.getString(R.string.detail_removed_from_library)
                }
                showMessage(message)
            }.onFailure { error ->
                pendingDefaultLibraryToggle = null
                _uiState.update { it.copy(defaultLibraryTogglePending = false) }
                showMessage(
                    message = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_library_failed),
                    isError = true
                )
            }
        }
    }

    private suspend fun toggleDefaultWithTimeout(
        input: LibraryEntryInput,
        confirmedRemovalProviders: Set<TrackingProviderId> = emptySet()
    ): TrackingMembershipApplyResult =
        withLibraryToggleTimeout({ context.getString(com.nuvio.tv.R.string.detail_error_update_library_failed) }) {
            libraryRepository.toggleDefault(input, confirmedRemovalProviders)
        }

    private fun openListPicker() {
        val meta = _uiState.value.meta ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(pickerPending = true, pickerError = null) }
            runCatching {
                val snapshot = libraryRepository.getMembershipSnapshot(meta.toLibraryEntryInput())
                _uiState.update {
                    it.copy(
                        showListPicker = true,
                        pickerMembership = snapshot.listMembership,
                        pickerPending = false,
                        pickerError = null
                    )
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        pickerPending = false,
                        pickerError = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_load_lists_failed),
                        showListPicker = false
                    )
                }
                showMessage(error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_load_lists_failed), isError = true)
            }
        }
    }

    private fun togglePickerMembership(listKey: String) {
        _uiState.update { current ->
            val updatedMembership = toggleTrackingMembershipSelection(
                tabs = current.libraryListTabs,
                membership = current.pickerMembership,
                listKey = listKey,
                contentType = current.meta?.apiType
            ) ?: return@update current
            current.copy(
                pickerMembership = updatedMembership,
                pickerError = null
            )
        }
    }

    private fun savePickerMembership() {
        if (_uiState.value.pickerPending) return
        val meta = _uiState.value.meta ?: return

        viewModelScope.launch {
            _uiState.update { it.copy(pickerPending = true, pickerError = null) }
            runCatching {
                libraryRepository.applyMembershipChanges(
                    item = meta.toLibraryEntryInput(),
                    changes = ListMembershipChanges(
                        desiredMembership = _uiState.value.pickerMembership
                    )
                )
            }.onSuccess { result ->
                if (result.requiresRemovalConfirmation) {
                    pendingDefaultLibraryToggle = null
                    _uiState.update {
                        it.copy(
                            pickerPending = false,
                            removalConfirmations = result.requiredRemovalConfirmations
                        )
                    }
                } else {
                    completePickerSave()
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        pickerPending = false,
                        pickerError = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_lists_failed)
                    )
                }
                showMessage(error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_lists_failed), isError = true)
            }
        }
    }

    private fun dismissListPicker() {
        pendingDefaultLibraryToggle = null
        _uiState.update {
            it.copy(
                showListPicker = false,
                pickerPending = false,
                pickerError = null,
                defaultLibraryTogglePending = false,
                removalConfirmations = emptyList()
            )
        }
    }

    private fun confirmPickerRemoval() {
        if (_uiState.value.pickerPending || _uiState.value.defaultLibraryTogglePending) return
        val meta = _uiState.value.meta ?: return
        val confirmations = _uiState.value.removalConfirmations
        if (confirmations.isEmpty()) return
        val defaultToggle = pendingDefaultLibraryToggle
        if (defaultToggle != null) {
            confirmDefaultLibraryRemoval(defaultToggle, confirmations)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(pickerPending = true) }
            runCatching {
                libraryRepository.applyMembershipChanges(
                    item = meta.toLibraryEntryInput(),
                    changes = ListMembershipChanges(_uiState.value.pickerMembership),
                    confirmedRemovalProviders = confirmations.mapTo(linkedSetOf(), TrackingMembershipRemovalConfirmation::providerId)
                )
            }.onSuccess { result ->
                if (result.requiresRemovalConfirmation) {
                    _uiState.update {
                        it.copy(
                            pickerPending = false,
                            removalConfirmations = result.requiredRemovalConfirmations
                        )
                    }
                } else {
                    completePickerSave()
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        pickerPending = false,
                        removalConfirmations = emptyList(),
                        pickerError = error.message
                            ?: context.getString(com.nuvio.tv.R.string.detail_error_update_lists_failed)
                    )
                }
            }
        }
    }

    private fun confirmDefaultLibraryRemoval(
        input: LibraryEntryInput,
        confirmations: List<TrackingMembershipRemovalConfirmation>
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(defaultLibraryTogglePending = true) }
            runCatching {
                toggleDefaultWithTimeout(
                    input = input,
                    confirmedRemovalProviders = confirmations.mapTo(
                        linkedSetOf(),
                        TrackingMembershipRemovalConfirmation::providerId
                    )
                )
            }.onSuccess { result ->
                if (result.requiresRemovalConfirmation) {
                    _uiState.update {
                        it.copy(
                            defaultLibraryTogglePending = false,
                            removalConfirmations = result.requiredRemovalConfirmations
                        )
                    }
                } else {
                    pendingDefaultLibraryToggle = null
                    _uiState.update {
                        it.copy(
                            defaultLibraryTogglePending = false,
                            removalConfirmations = emptyList()
                        )
                    }
                    showMessage(
                        localizedContext.getString(
                            if (result.added == true) R.string.detail_added_to_library else R.string.detail_removed_from_library
                        )
                    )
                }
            }.onFailure { error ->
                pendingDefaultLibraryToggle = null
                _uiState.update {
                    it.copy(
                        defaultLibraryTogglePending = false,
                        removalConfirmations = emptyList()
                    )
                }
                showMessage(
                    message = error.message
                        ?: context.getString(com.nuvio.tv.R.string.detail_error_update_library_failed),
                    isError = true
                )
            }
        }
    }

    private fun cancelPickerRemoval() {
        pendingDefaultLibraryToggle = null
        _uiState.update {
            it.copy(
                defaultLibraryTogglePending = false,
                removalConfirmations = emptyList()
            )
        }
    }

    private fun completePickerSave() {
        pendingDefaultLibraryToggle = null
        _uiState.update {
            it.copy(
                pickerPending = false,
                showListPicker = false,
                pickerError = null,
                defaultLibraryTogglePending = false,
                removalConfirmations = emptyList()
            )
        }
        showMessage(localizedContext.getString(R.string.detail_lists_updated))
    }

    private fun toggleMovieWatched() {
        val meta = _uiState.value.meta ?: return
        if (meta.apiType != "movie") return
        if (_uiState.value.isMovieWatchedPending) return

        viewModelScope.launch {
            _uiState.update { it.copy(isMovieWatchedPending = true) }
            runCatching {
                if (_uiState.value.isMovieWatched) {
                    watchProgressRepository.removeFromHistory(_effectiveContentId.value, videoId = resolveFallbackVideoId())
                    showMessage(localizedContext.getString(R.string.detail_movie_marked_unwatched))
                } else {
                    watchProgressRepository.markAsCompleted(buildCompletedMovieProgress(meta))
                    showMessage(localizedContext.getString(R.string.detail_movie_marked_watched))
                }
            }.onFailure { error ->
                showMessage(
                    message = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_watched_failed),
                    isError = true
                )
            }
            _uiState.update { it.copy(isMovieWatchedPending = false) }
        }
    }

    private fun toggleEpisodeWatched(video: Video) {
        val meta = _uiState.value.meta ?: return
        val season = video.season ?: return
        val episode = video.episode ?: return
        val pendingKey = episodePendingKey(video)
        if (_uiState.value.episodeWatchedPendingKeys.contains(pendingKey)) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys + pendingKey)
            }

            val isWatched = _uiState.value.episodeProgressMap[season to episode]?.isCompleted() == true
                || _uiState.value.watchedEpisodes.contains(season to episode)
            runCatching {
                if (isWatched) {
                    _optimisticMarks -= season to episode
                    _optimisticUnmarks += season to episode
                    watchProgressRepository.removeFromHistory(_effectiveContentId.value, videoId = video.id, season = season, episode = episode)
                    showMessage(localizedContext.getString(R.string.detail_episode_marked_unwatched))
                } else {
                    _optimisticUnmarks -= season to episode
                    _optimisticMarks += season to episode
                    watchProgressRepository.markAsCompleted(buildCompletedEpisodeProgress(meta, video))
                    showMessage(localizedContext.getString(R.string.detail_episode_marked_watched))
                }
            }.onFailure { error ->
                showMessage(
                    message = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_episode_watched_failed),
                    isError = true
                )
            }

            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys - pendingKey)
            }
        }
    }

    fun isSeasonFullyWatched(season: Int): Boolean {
        val state = _uiState.value
        val meta = state.meta ?: return false
        // For "other" type, use episodesForSeason which has synthetic season/episode.
        // For regular series, use meta.videos to support checking any season.
        val episodes = if (meta.apiType.equals("other", ignoreCase = true)) {
            state.episodesForSeason.filter { it.season == season && it.episode != null }
        } else {
            meta.videos.filter { it.season == season && it.episode != null }
        }
        if (episodes.isEmpty()) return false
        return episodes.all { video ->
            val s = video.season ?: return@all false
            val e = video.episode ?: return@all false
            state.episodeProgressMap[s to e]?.isCompleted() == true
                || state.watchedEpisodes.contains(s to e)
        }
    }

    private fun markSeasonWatched(season: Int) {
        val meta = _uiState.value.meta ?: return
        suppressSeasonAutoSwitch = true
        val ownerProfileId = profileManager.activeProfileId.value
        viewModelScope.launch {
            val episodes = if (meta.apiType.equals("other", ignoreCase = true)) {
                _uiState.value.episodesForSeason.filter { it.season == season && it.episode != null }
            } else {
                meta.videos.filter { it.season == season && it.episode != null }
            }
            val unwatched = episodes.filter { video ->
                val s = video.season!!
                val e = video.episode!!
                val isWatched = _uiState.value.episodeProgressMap[s to e]?.isCompleted() == true
                    || _uiState.value.watchedEpisodes.contains(s to e)
                !isWatched
            }
            if (unwatched.isEmpty()) {
                showMessage(localizedContext.getString(R.string.detail_all_episodes_watched))
                return@launch
            }

            commitEpisodeWatchedBatch(meta, unwatched, ownerProfileId, watched = true, messageId = R.string.detail_marked_episodes_watched)
        }
    }

    private fun markSeasonUnwatched(season: Int) {
        val meta = _uiState.value.meta ?: return
        suppressSeasonAutoSwitch = true
        val ownerProfileId = profileManager.activeProfileId.value
        viewModelScope.launch {
            val episodes = if (meta.apiType.equals("other", ignoreCase = true)) {
                _uiState.value.episodesForSeason.filter { it.season == season && it.episode != null }
            } else {
                meta.videos.filter { it.season == season && it.episode != null }
            }
            val watched = episodes.filter { video ->
                val s = video.season!!
                val e = video.episode!!
                _uiState.value.episodeProgressMap[s to e]?.isCompleted() == true
                    || _uiState.value.watchedEpisodes.contains(s to e)
            }
            if (watched.isEmpty()) {
                showMessage(localizedContext.getString(R.string.detail_no_watched_episodes))
                return@launch
            }

            commitEpisodeWatchedBatch(meta, watched, ownerProfileId, watched = false, messageId = R.string.detail_marked_episodes_unwatched)
        }
    }

    private fun markPreviousEpisodesWatched(video: Video) {
        val meta = _uiState.value.meta ?: return
        val targetSeason = video.season ?: return
        val targetEpisode = video.episode ?: return

        val ownerProfileId = profileManager.activeProfileId.value
        viewModelScope.launch {
            val previous = if (meta.apiType.equals("other", ignoreCase = true)) {
                _uiState.value.episodesForSeason.filter { v ->
                    v.season == targetSeason && v.episode != null && v.episode < targetEpisode
                }
            } else {
                meta.videos.filter { v ->
                    v.season == targetSeason && v.episode != null && v.episode < targetEpisode
                }
            }
            val unwatched = previous.filter { v ->
                val s = v.season!!
                val e = v.episode!!
                val isWatched = _uiState.value.episodeProgressMap[s to e]?.isCompleted() == true
                    || _uiState.value.watchedEpisodes.contains(s to e)
                !isWatched
            }
            if (unwatched.isEmpty()) {
                showMessage(localizedContext.getString(R.string.detail_all_previous_watched))
                return@launch
            }

            commitEpisodeWatchedBatch(meta, unwatched, ownerProfileId, watched = true, messageId = R.string.detail_marked_previous_watched)
        }
    }

    private fun markPreviousSeasonsWatched(targetSeason: Int) {
        val meta = _uiState.value.meta ?: return
        suppressSeasonAutoSwitch = true
        val ownerProfileId = profileManager.activeProfileId.value
        viewModelScope.launch {
            val episodes = if (meta.apiType.equals("other", ignoreCase = true)) {
                _uiState.value.episodesForSeason.filter { it.season != null && it.season < targetSeason && it.season > 0 && it.episode != null }
            } else {
                meta.videos.filter { it.season != null && it.season < targetSeason && it.season > 0 && it.episode != null }
            }
            val unwatched = episodes.filter { video ->
                val s = video.season!!
                val e = video.episode!!
                val isWatched = _uiState.value.episodeProgressMap[s to e]?.isCompleted() == true
                    || _uiState.value.watchedEpisodes.contains(s to e)
                !isWatched
            }
            if (unwatched.isEmpty()) {
                showMessage(localizedContext.getString(R.string.detail_all_previous_seasons_watched))
                return@launch
            }

            commitEpisodeWatchedBatch(meta, unwatched, ownerProfileId, watched = true, messageId = R.string.detail_marked_episodes_watched)
        }
    }

    private suspend fun commitEpisodeWatchedBatch(
        meta: Meta,
        episodes: List<Video>,
        ownerProfileId: Int,
        watched: Boolean,
        messageId: Int
    ) {
        val contentId = _effectiveContentId.value
        fun isCurrent() = profileManager.activeProfileId.value == ownerProfileId &&
            _effectiveContentId.value == contentId && _uiState.value.meta?.id == meta.id

        if (!isCurrent()) return
        val unique = episodes.distinctBy { it.season to it.episode }
        val pending = unique.map(::episodePendingKey).toSet()
        if (pending.any { it in _uiState.value.episodeWatchedPendingKeys }) return
        val keys = unique.map { it.season!! to it.episode!! }.toSet()
        _uiState.update { it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys + pending) }
        try {
            if (watched) {
                watchProgressRepository.markAsCompletedBatch(unique.map { buildCompletedEpisodeProgress(meta, it) })
            } else {
                watchProgressRepository.removeFromHistoryBatch(
                    contentId = contentId,
                    videoId = resolveFallbackVideoId(),
                    episodes = unique.map { Triple(it.season!!, it.episode!!, it.id) }
                )
            }
            if (!isCurrent()) return
            if (watched) {
                _optimisticUnmarks -= keys
                _optimisticMarks += keys
            } else {
                _optimisticMarks -= keys
                _optimisticUnmarks += keys
            }
            reevaluateSeriesWatchedBadge()
            showMessage(localizedContext.getString(messageId, unique.size))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Batch watched update failed: ${error.javaClass.simpleName}")
            if (isCurrent()) showMessage(localizedContext.getString(R.string.detail_error_update_episode_watched_failed))
        } finally {
            if (isCurrent()) _uiState.update { it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys - pending) }
        }
    }

    private fun resolveFallbackVideoId(): String? {
        val meta = _uiState.value.meta ?: return null
        return meta.imdbId?.takeIf { it != itemId && it.isNotBlank() }
    }

    private fun buildCompletedMovieProgress(meta: Meta): WatchProgress {
        return WatchProgress(
            contentId = _effectiveContentId.value,
            contentType = meta.apiType,
            name = meta.name,
            poster = meta.poster,
            backdrop = meta.backdropUrl,
            logo = meta.logo,
            videoId = meta.id,
            season = null,
            episode = null,
            episodeTitle = null,
            position = 1L,
            duration = 1L,
            lastWatched = System.currentTimeMillis(),
            progressPercent = 100f
        )
    }

    private fun buildCompletedEpisodeProgress(meta: Meta, video: Video): WatchProgress {
        val runtimeMs = video.runtime?.toLong()?.times(60_000L) ?: 1L
        return WatchProgress(
            contentId = _effectiveContentId.value,
            contentType = meta.apiType,
            name = meta.name,
            poster = meta.poster,
            backdrop = video.thumbnail ?: meta.backdropUrl,
            logo = meta.logo,
            videoId = video.id,
            season = video.season,
            episode = video.episode,
            episodeTitle = video.title,
            position = runtimeMs,
            duration = runtimeMs,
            lastWatched = System.currentTimeMillis(),
            progressPercent = 100f
        )
    }

    private fun episodePendingKey(video: Video): String {
        return "${video.id}:${video.season ?: -1}:${video.episode ?: -1}"
    }

    private fun showMessage(message: String, isError: Boolean = false) {
        _uiState.update { state ->
            if (state.userMessage == message && state.userMessageIsError == isError) {
                state
            } else {
                state.copy(
                    userMessage = message,
                    userMessageIsError = isError
                )
            }
        }
    }

    private fun clearMessage() {
        _uiState.update { state ->
            if (state.userMessage == null && !state.userMessageIsError) {
                state
            } else {
                state.copy(userMessage = null, userMessageIsError = false)
            }
        }
    }

    private fun extractImdbId(rawId: String?): String? {
        if (rawId.isNullOrBlank()) return null
        val normalized = rawId.trim()
        return if (normalized.startsWith("tt", ignoreCase = true)) {
            normalized.substringBefore(':')
        } else {
            null
        }
    }

    private fun Meta.toLibraryEntryInput(): LibraryEntryInput {
        val year = Regex("(\\d{4})").find(releaseInfo ?: "")
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
        val parsedIds = parseContentIds(id)
        return LibraryEntryInput(
            itemId = id,
            itemType = apiType,
            title = name,
            year = year,
            traktId = parsedIds.trakt,
            imdbId = parsedIds.imdb,
            tmdbId = parsedIds.tmdb,
            poster = poster,
            posterShape = posterShape,
            background = background,
            logo = logo,
            description = description,
            releaseInfo = releaseInfo,
            imdbRating = imdbRating,
            genres = genres,
            addonBaseUrl = preferredAddonBaseUrl
        )
    }

    fun getNextEpisodeInfo(): String? {
        val nextToWatch = _uiState.value.nextToWatch
        return nextToWatch?.displayText
    }

    // --- Trailer ---

    private val officialTrailerProfileSource: StateFlow<OfficialTrailerProfilePreferences?> =
        sourceProfile.flatMapLatest { profile ->
            if (profile == null) kotlinx.coroutines.flow.flowOf(null)
            else combine(tmdbSettingsDataStore.observeUseTrailers(profile.id),
                trailerSettingsDataStore.settingsForProfile(profile.id)) { enabled, settings ->
                OfficialTrailerProfilePreferences(profile.id, profile.revision, profile.generation,
                    enabled, settings.source == com.nuvio.tv.data.local.TrailerSource.YOUTUBE)
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    internal val officialTrailerAdmissionChanges = combine(
        sourceProfile, detailsResumed, sourceLimits.limits, tmdbSettingsDataStore.settings,
        officialTrailerProfileSource
    ) { _, _, _, _, _ -> officialTrailerScope() }.distinctUntilChanged()

    internal data class CinetabSnapshot(
        val profile: Pair<String, Long>, val itemId: String, val itemType: String,
        val items: List<MetaTrailer> = emptyList(), val loading: Boolean = true,
        val languages: List<String> = emptyList(), val retryable: Boolean = false,
        val completedAt: Long = 0L
    )
    private val _cinetabExtras = MutableStateFlow<CinetabSnapshot?>(null)
    internal val cinetabExtras = _cinetabExtras.asStateFlow()

    internal fun visibleCinetab(snapshot: CinetabSnapshot?, meta: Meta?): CinetabSnapshot? =
        snapshot?.takeIf { com.nuvio.tv.BuildConfig.SIGNATURE_LAB &&
            it.profile == officialTrailerScope() && it.itemId == meta?.id && it.itemType == meta?.apiType }

    internal fun loadCinetabExtras() {
        if (!com.nuvio.tv.BuildConfig.SIGNATURE_LAB) return
        val meta = _uiState.value.meta ?: return
        val kind = when (meta.apiType.lowercase(java.util.Locale.ROOT)) {
            "movie" -> "film"
            "series", "tv" -> "series"
            else -> return
        }
        val owner = officialTrailerScope() ?: return
        val prior = visibleCinetab(_cinetabExtras.value, meta)
        if (prior != null) {
            if (prior.loading || prior.items.isNotEmpty()) return
            if (!com.nuvio.tv.data.trailer.CinetabPublicReferences.canRetry(
                    prior.retryable, android.os.SystemClock.elapsedRealtime() - prior.completedAt)) {
                showMessage(localizedContext.getString(R.string.cinetab_unavailable))
                return
            }
        }
        val pending = CinetabSnapshot(owner, meta.id, meta.apiType)
        _cinetabExtras.value = pending
        fun current() = _cinetabExtras.value === pending &&
            officialTrailerScope() == owner && _uiState.value.meta?.id == meta.id &&
            _uiState.value.meta?.apiType == meta.apiType
        viewModelScope.launch {
            val result = try {
                val year = Regex("""\b(18|19|20|21)\d{2}\b""").find(meta.releaseInfo.orEmpty())
                    ?.value?.toIntOrNull()
                val id = if (current()) tmdbService.ensureTmdbId(
                    meta.id, meta.apiType, fallbackImdbId = meta.imdbId)?.toIntOrNull() else null
                currentCoroutineContext().ensureActive()
                if (id != null && current()) {
                    val catalog = try {
                        withContext(Dispatchers.IO) {
                            com.nuvio.tv.data.trailer.CinetabPublicReferences.load(
                                meta.name, year, id, kind, meta.rawPosterUrl ?: meta.poster,
                                java.io.File(localizedContext.noBackupFilesDir, "cinetab/catalogue.json")
                            ) { localizedContext.assets.open("cinetab_catalog_index.json").bufferedReader(Charsets.UTF_8).use { it.readText() } }
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { com.nuvio.tv.data.trailer.CinetabPublicReferences.Result() }
                    currentCoroutineContext().ensureActive()
                    if (catalog.items.isEmpty() && current()) {
                        val extras = try {
                            trailerService.officialTmdbExtras(id, meta.apiType, ::current)
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { emptyList() }
                        if (extras.isEmpty()) catalog else catalog.copy(items = extras, languages = emptyList())
                    } else catalog
                } else com.nuvio.tv.data.trailer.CinetabPublicReferences.Result()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { com.nuvio.tv.data.trailer.CinetabPublicReferences.Result() }
            currentCoroutineContext().ensureActive()
            if (current()) _cinetabExtras.value = pending.copy(items = result.items, loading = false, languages = result.languages,
                retryable = result.retryable, completedAt = android.os.SystemClock.elapsedRealtime())
            else if (_cinetabExtras.value === pending) _cinetabExtras.value = null
        }
    }

    internal fun officialTrailerScope(): Pair<String, Long>? {
        val profile = currentSourceProfile() ?: return null
        if (isServerItem || !detailsResumed.value || sourceLimits.limitFor(profile.id) != null ||
            !tmdbSettingsDataStore.settings.value.useTrailers ||
            officialTrailerProfileSource.value?.allows(profile.id, profile.revision, profile.generation) != true) return null
        return profile.id.toString() to profile.revision
    }

    internal fun ownsOfficialTrailer(owner: OfficialTrailerUiOwner): Boolean {
        val meta = _uiState.value.meta ?: return false
        return officialTrailerOwner == owner && officialTrailerScope() == (owner.profileId to owner.profileRevision) &&
            meta.id == owner.itemId && meta.apiType == owner.itemType
    }

    internal fun beginOfficialTrailer(owner: OfficialTrailerUiOwner): Boolean {
        if (officialTrailerOwner != null) return false
        officialTrailerOwner = owner
        if (!ownsOfficialTrailer(owner)) {
            officialTrailerOwner = null
            return false
        }
        idleTimerJob?.cancel()
        trailerFetchJob?.cancel()
        trailerLookupInterrupted = false
        isPlayButtonFocused = false
        trailerHasPlayed = true
        dismissSharedTrailerOverlay()
        setTrailerPlaybackState(isPlaying = false, showControls = false, hideLogo = false)
        _uiState.update { it.copy(isTrailerLoading = false) }
        return true
    }

    internal fun endOfficialTrailer(owner: OfficialTrailerUiOwner) {
        if (officialTrailerOwner == owner) officialTrailerOwner = null
    }

    /** Catalog lookup is metadata-only; never reserve or stop the playback surface. */
    internal fun officialTrailerCatalogWork(owner: OfficialTrailerUiOwner): OfficialTrailerDiscovery.Work? {
        val meta = _uiState.value.meta?.takeIf {
            officialTrailerScope() == (owner.profileId to owner.profileRevision) &&
                it.id == owner.itemId && it.apiType == owner.itemType
        } ?: return null
        val year = Regex("""\b(18|19|20|21)\d{2}\b""").find(meta.releaseInfo.orEmpty())?.value?.toIntOrNull()
        return OfficialTrailerDiscovery.Work(meta.name, year ?: 0)
    }

    internal suspend fun officialTrailerBrazilianFirst(
        owner: OfficialTrailerUiOwner,
        channels: Set<String>,
        authorized: () -> Boolean,
        reserve: suspend (OfficialTrailerDiscovery.Request) -> Boolean,
        execute: suspend (OfficialTrailerDiscovery.Request) -> String?,
        fallbackSearch: suspend () -> List<OfficialTrailerDiscovery.Candidate>?
    ): List<OfficialTrailerDiscovery.Candidate>? {
        val work = officialTrailerCatalogWork(owner) ?: return null
        val meta = _uiState.value.meta ?: return null
        fun live() = authorized() && officialTrailerCatalogWork(owner) == work
        if (!live()) return null
        val references = meta.trailers.filter {
            it.source.equals("TMDB", ignoreCase = true) &&
                it.type.equals("Trailer", ignoreCase = true) && it.lang.equals("pt-BR", ignoreCase = true)
        }.mapNotNull { trailer ->
            trailer.ytId?.let(::youTubeVideoIdOf)?.let { OfficialTrailerDiscovery.Reference(it, true) }
        }
        return com.nuvio.tv.data.trailer.brazilianFirstTrailerCatalog(
            work, { officialTrailerKnownReferences(trailerService, tmdbService, meta.id, meta.apiType,
                meta.imdbId, references, ::live) }, channels, ::live, reserve, execute, fallbackSearch
        )
    }

    internal suspend fun officialTmdbTrailerCatalog(
        owner: OfficialTrailerUiOwner,
        channels: Set<String>,
        authorized: () -> Boolean,
        reserve: suspend (OfficialTrailerDiscovery.Request) -> Boolean,
        execute: suspend (OfficialTrailerDiscovery.Request) -> String?
    ): List<Pair<OfficialTrailerDiscovery.Reference, OfficialTrailerDiscovery.Candidate>>? {
        val work = officialTrailerCatalogWork(owner) ?: return null
        val meta = _uiState.value.meta ?: return null
        fun live() = authorized() && officialTrailerCatalogWork(owner) == work
        if (!live()) return null
        return try {
            val tmdbId = tmdbService.ensureTmdbId(meta.id, meta.apiType, fallbackImdbId = meta.imdbId)
                ?.toIntOrNull() ?: return null
            if (!live()) return null
            val known = trailerService.officialTmdbReferences(tmdbId, meta.apiType, ::live, trailersOnly = true)
                ?: return null
            com.nuvio.tv.data.trailer.resolveTmdbCatalogReferences(work, known, channels, ::live, reserve, execute)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    internal fun officialTrailerWork(owner: OfficialTrailerUiOwner): OfficialTrailerDiscovery.Work? {
        val meta = _uiState.value.meta?.takeIf { ownsOfficialTrailer(owner) } ?: return null
        val year = Regex("""\b(18|19|20|21)\d{2}\b""").find(meta.releaseInfo.orEmpty())?.value?.toIntOrNull()
        return OfficialTrailerDiscovery.Work(meta.name, year ?: 0)
    }

    internal suspend fun resolveOfficialTrailer(
        owner: OfficialTrailerUiOwner,
        selected: MetaTrailer?,
        channels: Set<String>,
        allowTextSearch: Boolean,
        authorized: () -> Boolean,
        reserve: suspend (OfficialTrailerDiscovery.Request) -> Boolean,
        execute: suspend (OfficialTrailerDiscovery.Request) -> String?
    ): OfficialTrailerDiscovery.Candidate? {
        val meta = _uiState.value.meta?.takeIf { ownsOfficialTrailer(owner) } ?: return null
        val year = Regex("""\b(18|19|20|21)\d{2}\b""").find(meta.releaseInfo.orEmpty())?.value?.toIntOrNull()
        fun reference(trailer: MetaTrailer) = trailer.ytId?.let(::youTubeVideoIdOf)?.let {
            OfficialTrailerDiscovery.Reference(it, trailer.lang.equals("pt-BR", ignoreCase = true))
        }
        val known: suspend () -> OfficialTrailerKnownReferences = if (selected != null) {
            val exact = (meta.trailers.firstOrNull { it == selected }
                ?: visibleCinetab(_cinetabExtras.value, meta)?.items?.firstOrNull { it == selected })
                ?.let(::reference) ?: return null
            suspend { OfficialTrailerKnownReferences(listOf(exact), complete = false) }
        } else {
            val references = meta.trailers.mapNotNull(::reference) + meta.trailerYtIds.mapNotNull {
                youTubeVideoIdOf(it)?.let { id -> OfficialTrailerDiscovery.Reference(id) }
            }
            suspend { officialTrailerKnownReferences(trailerService, tmdbService, meta.id, meta.apiType,
                meta.imdbId, references, authorized) }
        }
        return lookupOfficialTrailerReference(
            OfficialTrailerDiscovery.Work(meta.name, year ?: 0), known, channels, authorized,
            reserve, execute, allowTextSearch && selected == null
        )
    }

    internal fun showOfficialTrailerUnavailable() {
        showMessage(localizedContext.getString(R.string.detail_trailer_error), isError = true)
    }

    internal fun currentLegacyTrailerAvailable(brazilianOnly: Boolean = false): Boolean {
        val source = currentTrailerSource ?: return false
        val state = _uiState.value
        val profile = currentSourceProfile() ?: return false
        return (!brazilianOnly || source.tmdbBrazilianMetadata) && officialTrailerScope() != null &&
            state.trailerButtonEnabled && state.trailerUrl == source.videoUrl && trailerCandidateProfile == profile &&
            state.meta?.let(::trailerLookupKey) == trailerLookupKey &&
            com.nuvio.tv.data.trailer.TrailerSourceExpiry.isUsable(source) &&
            !com.nuvio.tv.data.trailer.TrailerPlaybackFailures.hasFailed(source.videoUrl)
    }

    private fun trailerLookupKey(meta: Meta) = Triple(meta.id, meta.imdbId, meta.trailerYtIds)

    /** The lookup started with the hero stands; it runs again only if it found nothing and the enriched meta adds to it. */
    private fun refreshTrailerForMeta(meta: Meta) {
        if (isServerItem) return
        val key = trailerLookupKey(meta)
        if (key == trailerLookupKey) return
        val earlier = trailerFetchJob
        viewModelScope.launch {
            earlier?.join()
            if (_uiState.value.trailerUrl == null) fetchTrailerUrl()
        }
    }

    private fun fetchTrailerUrl(playOnSuccess: Boolean = false) {
        if (isServerItem || officialTrailerOwner != null) return
        val meta = _uiState.value.meta ?: return
        if (!detailsResumed.value) {
            trailerLookupInterrupted = true
            return
        }
        val requestedTrailerKey = trailerLookupKey(meta)
        trailerLookupKey = requestedTrailerKey
        val profileRevision = profileManager.profileSelectionRevision.value

        trailerFetchJob?.cancel()
        trailerFetchJob = viewModelScope.launch {
            _uiState.update { state ->
                if (state.isTrailerLoading) state else state.copy(isTrailerLoading = true)
            }

            val year = meta.releaseInfo?.let { info ->
                if (info.isBlank()) null
                else Regex("""\b(19|20)\d{2}\b""").find(info)?.value
            }

            var candidate = false
            val source = if (!tmdbSettingsDataStore.settings.first().useTrailers) {
                null
            } else if (AppFeaturePolicy.inAppTrailerPlaybackEnabled) {
                lookupTrailerPreview(
                    trailerService = trailerService,
                    tmdbService = tmdbService,
                    itemId = meta.id,
                    apiType = meta.apiType,
                    title = meta.name,
                    year = year,
                    imdbId = meta.imdbId,
                    ytIds = meta.trailerYtIds
                ).also { candidate = it.hasCandidate }.source
            } else if (AppFeaturePolicy.externalTrailerPlaybackEnabled) {
                val tmdbId = try {
                    tmdbService.ensureTmdbId(meta.id, meta.apiType, fallbackImdbId = meta.imdbId)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                trailerService.getExternalTrailerUrl(
                    tmdbId = tmdbId,
                    type = meta.apiType,
                    preferBrazilian = true
                )?.let { com.nuvio.tv.data.trailer.TrailerPlaybackSource(videoUrl = it) }
            } else null
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!detailsResumed.value || !profileManager.activeProfileReady.value ||
                profileManager.profileSelectionRevision.value != profileRevision ||
                _uiState.value.meta?.let(::trailerLookupKey) != requestedTrailerKey
            ) return@launch
            trailerCandidateProfile = currentSourceProfile().takeIf { candidate }
            currentTrailerSource = source
            val url = source?.videoUrl
            val audioUrl = source?.audioUrl

            _uiState.update { state ->
                if (state.trailerUrl == url &&
                    state.trailerAudioUrl == audioUrl && state.hasTrailerCandidate == candidate &&
                    !state.isTrailerLoading
                ) {
                    state
                } else {
                    state.copy(
                        trailerUrl = url,
                        trailerAudioUrl = audioUrl,
                        hasTrailerCandidate = candidate,
                        isTrailerLoading = false
                    )
                }
            }

            if (playOnSuccess && _uiState.value.trailerButtonEnabled && AppFeaturePolicy.inAppTrailerPlaybackEnabled) {
                if (url.isNullOrBlank()) showMessage(localizedContext.getString(R.string.detail_trailer_error), isError = true)
                else handleTrailerButtonClick()
            } else if (url != null && isPlayButtonFocused && AppFeaturePolicy.inAppTrailerPlaybackEnabled) {
                startIdleTimer()
            }
        }
    }

    private fun observeTrailerPlaybackFailures() {
        viewModelScope.launch {
            TrailerPlaybackFailures.events.collect { failedUrl ->
                val state = _uiState.value
                when (failedUrl) {
                    state.sharedTrailerUrl -> retryFailedSharedTrailer(state.selectedSharedTrailer)
                    state.trailerUrl -> retryFailedTrailer(failedUrl)
                }
            }
        }
    }

    private suspend fun retryFailedTrailer(failedUrl: String) {
        val now = System.currentTimeMillis()
        if (shouldRetryTrailerPreviewAfterFailure(trailerPlaybackRetriedAtMs, now)) {
            trailerPlaybackRetriedAtMs = now
            fetchTrailerUrl()
            trailerFetchJob?.join()
            val retriedUrl = _uiState.value.trailerUrl
            if (retriedUrl != null && retriedUrl != failedUrl) return
        }
        val state = _uiState.value
        if (state.isTrailerPlaying || state.isBackgroundTrailerPlaying) handleTrailerEnded()
    }

    private fun retryFailedSharedTrailer(trailer: MetaTrailer?) {
        trailer ?: return
        if (sharedTrailerRetriedYtId != trailer.ytId) {
            sharedTrailerRetriedYtId = trailer.ytId
            handleSharedTrailerSelected(trailer)
            return
        }
        _uiState.update { state ->
            state.copy(
                isSharedTrailerLoading = false,
                sharedTrailerUrl = null,
                sharedTrailerAudioUrl = null,
                sharedTrailerErrorMessage = localizedContext.getString(R.string.detail_trailer_error)
            )
        }
    }

    private fun startIdleTimer() {
        idleTimerJob?.cancel()
        if (officialTrailerOwner != null) return
        if (!AppFeaturePolicy.inAppTrailerPlaybackEnabled) return

        val state = _uiState.value
        if (state.trailerUrl == null || state.isTrailerPlaying || state.isBackgroundTrailerPlaying) return
        if (!trailerAutoplayEnabled) return
        if (trailerHasPlayed) return
        if (!isPlayButtonFocused) return

        idleTimerJob = viewModelScope.launch {
            delay(trailerDelayMs)
            setTrailerPlaybackState(
                isPlaying = !trailerPlayInBackground,
                showControls = false,
                hideLogo = false,
                isBackgroundPlaying = trailerPlayInBackground
            )
        }
    }

    private fun handlePlayButtonFocused() {
        if (isPlayButtonFocused) return
        isPlayButtonFocused = true
        startIdleTimer()
    }

    private fun handleUserInteraction() {
        val state = _uiState.value
        val shouldStopAutoTrailer = state.isTrailerPlaying && !state.showTrailerControls
        val hasActiveIdleTimer = idleTimerJob?.isActive == true
        if (!isPlayButtonFocused && !hasActiveIdleTimer && !shouldStopAutoTrailer) {
            return
        }

        idleTimerJob?.cancel()
        isPlayButtonFocused = false

        if (shouldStopAutoTrailer) {
            trailerHasPlayed = true
            setTrailerPlaybackState(
                isPlaying = false,
                showControls = false,
                hideLogo = false
            )
        }
    }

    private fun handleLifecyclePause() {
        detailsResumed.value = false
        if (trailerFetchJob?.isActive == true) {
            trailerLookupInterrupted = true
            trailerFetchJob?.cancel()
            _uiState.update { it.copy(isTrailerLoading = false) }
        }
        heroSourceStore.clear()
        idleTimerJob?.cancel()
        isPlayButtonFocused = false
        dismissSharedTrailerOverlay()
        val state = _uiState.value
        if ((state.isTrailerPlaying && !state.showTrailerControls) || state.isBackgroundTrailerPlaying) {
            trailerHasPlayed = true
            setTrailerPlaybackState(isPlaying = false, showControls = false, hideLogo = false)
        }
    }

    /**
     * Returning to this page from the player is an in-app navigation, so the
     * app never went through MainActivity.onResume and the connected tracking
     * providers were never asked to re-pull. Under a remote Watch Progress
     * source getAllEpisodeProgress is provider-projected, so an episode just
     * completed in the player does not surface until the next provider refresh
     * - leaving nextToWatch (and the hero source-line prefetch keyed off it)
     * stale on the episode just watched. Mirror MainActivity.onResume's refresh
     * here so the completion is pulled and the existing
     * observeWatchProgress -> calculateNextToWatch -> stream-prefetch cascade
     * re-runs for the new target. A no-op under a local source (no
     * authenticated providers to refresh).
     */
    private fun handleLifecycleResume() {
        detailsResumed.value = true
        if (trailerLookupInterrupted) {
            trailerLookupInterrupted = false
            fetchTrailerUrl()
        }
        viewModelScope.launch {
            trackingProgressRefreshCoordinator.refreshConnected(TrackingRefreshIntent.INVALIDATED)
        }
    }

    private fun handleTrailerButtonClick() {
        if (officialTrailerOwner != null) return
        val state = _uiState.value
        if (state.trailerUrl.isNullOrBlank()) {
            if (!state.trailerButtonEnabled || !state.hasTrailerCandidate || !detailsResumed.value ||
                !AppFeaturePolicy.inAppTrailerPlaybackEnabled || !profileManager.activeProfileReady.value ||
                trailerCandidateProfile != currentSourceProfile() ||
                state.meta?.let(::trailerLookupKey) != trailerLookupKey || trailerFetchJob?.isActive == true) return
            val now = System.currentTimeMillis()
            if (shouldRetryTrailerPreviewAfterFailure(trailerPlaybackRetriedAtMs, now) &&
                !trailerService.isYouTubeResting() && !trailerService.isRateLimited()) {
                trailerPlaybackRetriedAtMs = now
                fetchTrailerUrl(playOnSuccess = true)
            } else showMessage(localizedContext.getString(R.string.detail_trailer_error), isError = true)
            return
        }
        if (!AppFeaturePolicy.inAppTrailerPlaybackEnabled) {
            openExternalTrailer(state.trailerUrl)
            return
        }
        idleTimerJob?.cancel()
        isPlayButtonFocused = false
        setTrailerPlaybackState(
            isPlaying = true,
            showControls = true,
            hideLogo = true
        )
    }

    private fun handleTrailerEnded() {
        trailerHasPlayed = true
        isPlayButtonFocused = false
        setTrailerPlaybackState(
            isPlaying = false,
            showControls = false,
            hideLogo = false
        )
    }

    private fun handleTrailerBackPress() {
        val continueInBackground = shouldContinueTrailerInBackgroundOnBack(
            isTrailerPlaying = _uiState.value.isTrailerPlaying,
            autoplayEnabled = trailerAutoplayEnabled,
            playInBackground = trailerPlayInBackground
        )
        if (!continueInBackground) {
            handleTrailerEnded()
            return
        }
        // Hand the running trailer back to the detail page without restarting it.
        trailerHasPlayed = true
        isPlayButtonFocused = false
        idleTimerJob?.cancel()
        setTrailerPlaybackState(
            isPlaying = false,
            showControls = false,
            hideLogo = false,
            isBackgroundPlaying = true
        )
    }

    private fun handleSharedTrailerSelected(trailer: MetaTrailer) {
        if (officialTrailerOwner != null) return
        sharedTrailerJob?.cancel()
        val ytId = trailer.ytId?.trim().orEmpty()
        if (ytId.isBlank()) {
            _uiState.update { state ->
                state.copy(
                    isSharedTrailerOverlayVisible = true,
                    isSharedTrailerLoading = false,
                    sharedTrailerUrl = null,
                    sharedTrailerAudioUrl = null,
                    sharedTrailerErrorMessage = localizedContext.getString(R.string.detail_trailer_error),
                    selectedSharedTrailer = trailer
                )
            }
            return
        }

        if (!AppFeaturePolicy.inAppTrailerPlaybackEnabled && AppFeaturePolicy.externalTrailerPlaybackEnabled) {
            openExternalTrailer("https://www.youtube.com/watch?v=$ytId")
            return
        }

        idleTimerJob?.cancel()
        isPlayButtonFocused = false
        if (_uiState.value.isTrailerPlaying || _uiState.value.isBackgroundTrailerPlaying) {
            setTrailerPlaybackState(
                isPlaying = false,
                showControls = false,
                hideLogo = false
            )
        }

        _uiState.update { state ->
            state.copy(
                isSharedTrailerOverlayVisible = true,
                isSharedTrailerLoading = true,
                sharedTrailerUrl = null,
                sharedTrailerAudioUrl = null,
                sharedTrailerErrorMessage = null,
                selectedSharedTrailer = trailer
            )
        }

        sharedTrailerJob = viewModelScope.launch {
            val meta = _uiState.value.meta
            val year = meta?.releaseInfo?.let { info ->
                if (info.isBlank()) null else Regex("""\b(19|20)\d{2}\b""").find(info)?.value
            }
            val lookup = trailerService.lookupYouTubeTrailer(
                youtubeUrl = "https://www.youtube.com/watch?v=$ytId",
                title = meta?.name,
                year = year
            )
            val source = lookup.source
            kotlinx.coroutines.currentCoroutineContext().ensureActive()

            _uiState.update { state ->
                if (state.selectedSharedTrailer?.ytId != trailer.ytId) {
                    state
                } else {
                    state.copy(
                        isSharedTrailerOverlayVisible = true,
                        isSharedTrailerLoading = false,
                        sharedTrailerUrl = source?.videoUrl,
                        sharedTrailerAudioUrl = source?.audioUrl,
                        sharedTrailerErrorMessage = if (source == null) {
                            localizedContext.getString(sharedTrailerErrorRes(lookup.unplayable))
                        } else {
                            null
                        }
                    )
                }
            }
        }
    }

    private fun sharedTrailerErrorRes(reason: YouTubeUnplayableReason?): Int = when (reason) {
        YouTubeUnplayableReason.AGE_RESTRICTED -> R.string.detail_trailer_error_age_restricted
        YouTubeUnplayableReason.UNAVAILABLE -> R.string.detail_trailer_error_unavailable
        YouTubeUnplayableReason.SIGN_IN_REQUIRED -> R.string.detail_trailer_error_sign_in
        null -> R.string.detail_trailer_error
    }

    private fun openExternalTrailer(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private fun retrySharedTrailer() {
        _uiState.value.selectedSharedTrailer?.let(::handleSharedTrailerSelected)
    }

    private fun dismissSharedTrailerOverlay() {
        sharedTrailerJob?.cancel()
        sharedTrailerJob = null
        _uiState.update { state ->
            state.copy(
                isSharedTrailerOverlayVisible = false,
                isSharedTrailerLoading = false,
                sharedTrailerUrl = null,
                sharedTrailerAudioUrl = null,
                sharedTrailerErrorMessage = null
            )
        }
    }

    private fun mergeTrailers(existing: List<MetaTrailer>, incoming: List<MetaTrailer>): List<MetaTrailer> {
        if (existing.isEmpty()) return incoming.distinctBy { it.ytId ?: it.name ?: it.type ?: "" }
        if (incoming.isEmpty()) return existing

        val merged = LinkedHashMap<String, MetaTrailer>()

        fun keyOf(trailer: MetaTrailer): String {
            val yt = trailer.ytId?.trim().orEmpty()
            if (yt.isNotBlank()) return "yt:$yt"
            val fallback = listOf(trailer.name, trailer.type, trailer.lang)
                .joinToString("|") { it?.trim()?.lowercase().orEmpty() }
            return "meta:$fallback"
        }

        existing.forEach { trailer -> merged.putIfAbsent(keyOf(trailer), trailer) }
        incoming.forEach { trailer -> merged.putIfAbsent(keyOf(trailer), trailer) }
        return merged.values.toList()
    }

    override fun onCleared() {
        super.onCleared()
        idleTimerJob?.cancel()
        trailerFetchJob?.cancel()
        sharedTrailerJob?.cancel()
        nextToWatchJob?.cancel()
    }
}

internal fun heroSourceLineOn(preSearch: Boolean, autoPlayMode: com.nuvio.tv.data.local.StreamAutoPlayMode): Boolean =
    preSearch && autoPlayMode != com.nuvio.tv.data.local.StreamAutoPlayMode.MANUAL
