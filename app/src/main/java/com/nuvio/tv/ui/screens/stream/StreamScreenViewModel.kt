package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.core.player.FILM_CUT_CHOOSER_ENABLED
import com.nuvio.tv.core.player.FilmCut
import com.nuvio.tv.core.player.FilmCutPlaybackGrant
import com.nuvio.tv.core.player.FilmCutSessionOwner
import com.nuvio.tv.core.player.FilmCutSessionSelection
import com.nuvio.tv.core.player.filmCutHandoff
import com.nuvio.tv.core.player.filmCutDirectUrl
import kotlinx.coroutines.CompletableDeferred
import java.util.UUID
import com.nuvio.tv.core.player.PlaybackLanguageChoice
import com.nuvio.tv.core.player.StreamListOrder
import com.nuvio.tv.data.local.StreamListSort
import com.nuvio.tv.core.util.TtffTrace
import android.content.Context
import android.util.Log
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DebridStreamPresentation
import com.nuvio.tv.core.debrid.DirectDebridResolveResult
import com.nuvio.tv.ui.screens.player.SourceFailoverSelection
import com.nuvio.tv.core.debrid.DirectDebridResolver
import com.nuvio.tv.core.debrid.DirectDebridStreamPreparer
import com.nuvio.tv.core.party.PartyPlayerRule
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.plugin.pluginSearchKey
import com.nuvio.tv.core.plugin.PluginSearchSummary
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.torrent.TorrentSettings
import com.nuvio.tv.core.torrent.TorrentService
import com.nuvio.tv.core.torrent.TorrentState
import com.nuvio.tv.core.player.AutoPlaySelection
import com.nuvio.tv.core.player.FilmCutFallbackPolicy
import com.nuvio.tv.core.player.filmCutEvidence
import com.nuvio.tv.core.player.FilenameEpisodeMatcher
import com.nuvio.tv.core.player.StreamQualityRank
import com.nuvio.tv.core.player.PrefetchedSelectionGate
import com.nuvio.tv.core.player.SelectionOutcome
import com.nuvio.tv.core.player.SelectionSnapshot
import com.nuvio.tv.core.player.StreamAutoPlayPolicy
import com.nuvio.tv.core.player.StreamAutoPlaySelector
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleCoordinator
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import com.nuvio.tv.core.tracking.buildTrackingMediaReference
import com.nuvio.tv.core.util.parseRuntimeMinutes
import com.nuvio.tv.core.stream.StreamListHandOver
import com.nuvio.tv.core.streams.StreamBadgePresentation
import com.nuvio.tv.core.streams.YouTubeStreamResolver
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.local.StreamLinkCacheDataStore
import com.nuvio.tv.data.local.BingeGroupCacheDataStore
import com.nuvio.tv.data.mediaserver.ServerPlayback
import com.nuvio.tv.data.mediaserver.ServerPlaybackTarget
import com.nuvio.tv.data.mediaserver.ServerStreams
import com.nuvio.tv.data.mediaserver.serverPlaybackMessageRes
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.StreamRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.screens.player.StreamSidecarSubtitles
import com.nuvio.tv.ui.util.localizedGenreLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

private const val TAG = "StreamScreenViewModel"
private const val MAX_NOT_CACHED_FALLBACKS = 8
private const val DIRECT_AUTOPLAY_HARD_TIMEOUT_MS = 60_000L
private const val STREAM_FILTER_PAGE_SIZE = 100
private const val BADGE_PUBLISH_INTERVAL_NS = 300_000_000L

@HiltViewModel
class StreamScreenViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val streamRepository: StreamRepository,
    private val addonRepository: AddonRepository,
    private val pluginManager: PluginManager,
    private val metaRepository: MetaRepository,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val streamLinkCacheDataStore: StreamLinkCacheDataStore,
    private val streamBadgePresentation: StreamBadgePresentation,
    streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    private val bingeGroupCacheDataStore: BingeGroupCacheDataStore,
    private val torrentSettings: TorrentSettings,
    private val watchProgressRepository: WatchProgressRepository,
    private val trackingScrobbleCoordinator: TrackingScrobbleCoordinator,
    private val directDebridResolver: DirectDebridResolver,
    private val directDebridStreamPreparer: DirectDebridStreamPreparer,
    private val debridStreamPresentation: DebridStreamPresentation,
    private val debridSettingsDataStore: com.nuvio.tv.data.local.DebridSettingsDataStore,
    private val youTubeStreamResolver: YouTubeStreamResolver,
    private val externalPlaybackTracker: com.nuvio.tv.core.player.ExternalPlaybackTracker,
    private val subtitleRepository: com.nuvio.tv.domain.repository.SubtitleRepository,
    private val subtitleFileCache: com.nuvio.tv.core.player.SubtitleFileCache,
    private val torrentService: TorrentService,
    private val serverStreams: ServerStreams,
    private val serverPlayback: ServerPlayback,
    thumbnailCopyDebrid: com.nuvio.tv.core.debrid.ThumbnailCopyDebrid,
    private val partyRuntime: com.nuvio.tv.core.party.PartyRuntime,
    private val profileManager: com.nuvio.tv.core.profile.ProfileManager,
    private val scoutMixSession: com.nuvio.tv.core.player.ScoutMixSession,
    private val savedStateHandle: SavedStateHandle,
    private val ratingLimits: com.nuvio.tv.core.ratinglimit.RatingLimitGate,
    private val profileSync: com.nuvio.tv.core.sync.ProfileSyncService,
    private val profileLocks: com.nuvio.tv.data.local.ProfileLockStateDataStore,
    private val cinemaSettingsStore: com.nuvio.tv.data.local.CinemaSettingsStore,
    private val deviceLocalPlayerPreferences: com.nuvio.tv.data.local.DeviceLocalPlayerPreferences
) : ViewModel() {

    private val _mixHasNoSources = MutableStateFlow(false)
    /** A mix episode picking its own source found none: the page closes and the mix tries another. */
    val mixHasNoSources: StateFlow<Boolean> = _mixHasNoSources.asStateFlow()

    data class RatingPinRequest(
        val owner: com.nuvio.tv.domain.model.UserProfile,
        val ownerHasPin: Boolean,
        val profileName: String,
        val certification: String?,
        val limit: com.nuvio.tv.core.ratinglimit.RatingLimit
    )

    private val _ratingPin = MutableStateFlow<RatingPinRequest?>(null)
    val ratingPin: StateFlow<RatingPinRequest?> = _ratingPin.asStateFlow()
    private val _ratingPinError = MutableStateFlow<String?>(null)
    val ratingPinError: StateFlow<String?> = _ratingPinError.asStateFlow()
    private val _ratingPinWorking = MutableStateFlow(false)
    val ratingPinWorking: StateFlow<Boolean> = _ratingPinWorking.asStateFlow()

    private fun ratingTitleId(): String = contentId ?: videoId

    private fun startWhenRatingFits() {
        viewModelScope.launch {
            val check = ratingLimits.check(playbackProfileId, ratingTitleId(), contentType)
            ensureActive()
            if (!profileManager.activeProfileReady.value || !languageScopeCurrent()) {
                _playbackScopeExpired.value = true
                return@launch
            }
            if (check !is com.nuvio.tv.core.ratinglimit.RatingCheck.NeedsPin) {
                startLanguageSelection()
                return@launch
            }
            val profiles = profileManager.profiles.value
            val owner = ratingLimits.pinOwner(playbackProfileId, profileRevision)
            if (owner == null) {
                _playbackScopeExpired.value = true
                return@launch
            }
            val request = RatingPinRequest(
                owner = owner,
                ownerHasPin = profileLocks.pinEnabled.first()[owner.id] == true,
                profileName = profiles.firstOrNull { it.id == playbackProfileId }?.name.orEmpty(),
                certification = check.certification,
                limit = check.limit
            )
            if (ratingLimits.pinOwner(playbackProfileId, profileRevision) != owner) {
                _playbackScopeExpired.value = true
                return@launch
            }
            if (partyHostMedia != null) {
                runCatching { partyRuntime.party.leaveParty() }
                _partyBlocked.value = request
            } else {
                _ratingPin.value = request
            }
        }
    }

    private val _partyBlocked = MutableStateFlow<RatingPinRequest?>(null)
    val partyBlocked: StateFlow<RatingPinRequest?> = _partyBlocked.asStateFlow()

    fun clearRatingPinError() {
        _ratingPinError.value = null
    }

    fun submitRatingPin(pin: String) {
        val request = _ratingPin.value ?: return
        if (!request.ownerHasPin || _ratingPinWorking.value) return
        _ratingPinWorking.value = true
        viewModelScope.launch {
            fun validRequest() = !_playbackScopeExpired.value && _ratingPin.value === request &&
                ratingLimits.pinOwner(playbackProfileId, profileRevision) == request.owner
            if (!validRequest()) {
                _ratingPinWorking.value = false
                _playbackScopeExpired.value = true
                return@launch
            }
            val answer = try {
                profileSync.verifyProfilePin(request.owner.id, pin)
            } finally {
                _ratingPinWorking.value = false
            }
            ensureActive()
            if (!validRequest()) {
                _playbackScopeExpired.value = true
                return@launch
            }
            answer.onSuccess { verify ->
                if (verify.unlocked) {
                    if (!ratingLimits.unlock(playbackProfileId, ratingTitleId(), contentType, profileRevision)) {
                        _playbackScopeExpired.value = true
                        return@launch
                    }
                    _ratingPinError.value = null
                    _ratingPin.value = null
                    startLanguageSelection()
                } else {
                    _ratingPinError.value = if (verify.retryAfterSeconds > 0) {
                        context.getString(R.string.profile_pin_locked, verify.retryAfterSeconds)
                    } else {
                        context.getString(R.string.profile_pin_incorrect)
                    }
                }
            }.onFailure {
                _ratingPinError.value = context.getString(R.string.profile_pin_verify_error)
            }
        }
    }

    /** Latest debrid stream preferences for TRaSH-aligned auto-pick ranking. */
    @Volatile
    private var latestDebridStreamPreferences: com.nuvio.tv.domain.model.DebridStreamPreferences? = null

    init {
        viewModelScope.launch {
            debridSettingsDataStore.settings.collect { settings ->
                if (latestDebridStreamPreferences != settings.streamPreferences) listOrder = null
                latestDebridStreamPreferences = settings.streamPreferences
            }
        }
    }
    private var autoPlayHandledForSession = false
    private var ttffSourcesReadyMarked = false
    private var directAutoPlayModeInitializedForSession = false
    private var directAutoPlayFlowEnabledForSession = false
    private var isTorrentStreamStarted = false
    private var streamLoadJob: Job? = null
    private var streamLoadScope: kotlinx.coroutines.CoroutineScope? = null
    private var streamLoadCompleted = false
    private var sourceChipErrorDismissJob: Job? = null
    private var sessionFillJob: Job? = null
    private var pendingCacheSaveJob: Job? = null
    private var playedFallbackSource: Stream? = null
    private var streamBadgePresentationJob: Job? = null
    private var streamFilterExpandJob: Job? = null
    private var streamFilterFullList: List<Stream> = emptyList()
    @Volatile
    private var listSortBestFirst = false
    @Volatile
    private var listOrder: StreamListOrder? = null
    private val listOrderLock = Any()
    private var listOrderJob: Job? = null
    private var streamBadgePresentationRequestId = 0L
    private val computedBadges = ConcurrentHashMap<String, List<StreamBadge>>()
    private val badgeCheckedKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var playbackMetaVideos: List<Video>? = null

    private val embeddedStreamGroupName: String by lazy {
        context.getString(R.string.stream_embedded_group)
    }
    private val embeddedStreamFallbackName: String by lazy {
        context.getString(R.string.stream_embedded_fallback_name)
    }

    private val videoId: String = savedStateHandle["videoId"] ?: ""
    private val contentType: String = savedStateHandle["contentType"] ?: ""
    private val title: String = savedStateHandle["title"] ?: ""
    private val poster: String? = savedStateHandle.getOptionalString("poster")
    private val backdrop: String? = savedStateHandle.getOptionalString("backdrop")
    private val logo: String? = savedStateHandle.getOptionalString("logo")
    private val season: Int? = savedStateHandle.get<String>("season")?.toIntOrNull()
    private val episode: Int? = savedStateHandle.get<String>("episode")?.toIntOrNull()

    val pluginSearchSummary: StateFlow<PluginSearchSummary?> = pluginManager
        .searchSummary(pluginSearchKey(contentType, videoId, season, episode))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val pluginNames: StateFlow<Map<String, String>> = pluginManager.scrapers
        .map { list -> list.associate { it.id to it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    private val episodeName: String? = savedStateHandle.getOptionalString("episodeName")
    private val runtime: Int? = savedStateHandle.get<String>("runtime")?.toIntOrNull()
    private val genres: String? = savedStateHandle.getOptionalString("genres")
    private val year: String? = savedStateHandle.getOptionalString("year")
    private val contentId: String? = savedStateHandle.getOptionalString("contentId")
    private val contentName: String? = savedStateHandle.getOptionalString("contentName")
    private val contentLanguage: String? = savedStateHandle.getOptionalString("contentLanguage")
    private val playbackProfileId: Int = savedStateHandle.get<String>("profileId")?.toIntOrNull()
        ?: profileManager.activeProfileId.value
    private val manualSelection: Boolean = savedStateHandle.get<String>("manualSelection")
        ?.toBooleanStrictOrNull()
        ?: false
    private val pickForMe: Boolean = !manualSelection &&
        savedStateHandle.get<String>("pickForMe")?.toBooleanStrictOrNull() == true
    private val streamCacheKey: String = "${contentType.lowercase()}|$videoId"
    private val partyHostMedia: com.nuvio.tv.core.party.PartyMedia? =
        partyRuntime.guestMediaFor(videoId, season, episode)
    private val profileRevision = profileManager.profileSelectionRevision.value
    private val _languagePicker = MutableStateFlow(false)
    val languagePicker = _languagePicker.asStateFlow()
    private val _playbackScopeExpired = MutableStateFlow(false)
    val playbackScopeExpired = _playbackScopeExpired.asStateFlow()
    private var playbackEntryReady = false
    private var cinemaSession: com.nuvio.tv.core.player.CinemaPreferences? = null
    private var cinemaInputs: AutoPlaySelection.Inputs? = null
    private var cinemaLoadGeneration = 0L
    private var cinemaFallbackAnswer: AutoPlaySelection.CinemaFallbackAnswer? = null
    private val _cinemaFallbackOffer = MutableStateFlow<AutoPlaySelection.CinemaFallbackOffer?>(null)
    internal val cinemaFallbackOffer = _cinemaFallbackOffer.asStateFlow()
    internal fun respondCinemaFallback(offer: AutoPlaySelection.CinemaFallbackOffer, accepted: Boolean) {
        val answer = cinemaFallbackAnswer ?: return
        if (answer.respond(offer, accepted)) _cinemaFallbackOffer.value = null
    }
    private fun cancelCinemaFallbackQuestion() {
        cinemaFallbackAnswer?.cancel()
        cinemaFallbackAnswer = null
        _cinemaFallbackOffer.value = null
    }
    private var cinemaDebridPreferences: com.nuvio.tv.domain.model.DebridStreamPreferences? = null
    private var verifySubtitleSource = false
    private var chosenLanguage = PlaybackLanguageChoice.fromRoute(savedStateHandle.get<String>("languageChoice"))
    internal val languageChoice: PlaybackLanguageChoice
        get() = chosenLanguage ?: PlaybackLanguageChoice.DEFAULT

    private val returningFromRestrictedPlayer = savedStateHandle.get<Boolean>("filmCutHandoffStarted") == true
    private var filmCutOwner = if (FILM_CUT_CHOOSER_ENABLED && profileManager.activeProfileReady.value &&
        !returningFromRestrictedPlayer && !manualSelection && !pickForMe &&
        partyHostMedia == null && season == null && episode == null && contentType.equals("movie", ignoreCase = true)
    ) FilmCutSessionOwner(playbackProfileId, profileRevision, contentId ?: videoId.substringBefore(":"),
        videoId, UUID.randomUUID().toString()) else null
    private val _filmCutOptions = MutableStateFlow<List<FilmCut>>(emptyList())
    internal val filmCutOptions = _filmCutOptions.asStateFlow()
    private var filmCutAnswer: CompletableDeferred<FilmCut?>? = null
    private var filmCutRequestCancelled = false
    private var restrictedFilmCut: FilmCutSessionSelection? = null
    private var restrictedFilmCutInputs: AutoPlaySelection.Inputs? = null

    internal fun chooseFilmCut(cut: FilmCut?) {
        if (filmCutOwner == null || !languageScopeCurrent() || _filmCutOptions.value.isEmpty()) return
        if (cut == null || cut in _filmCutOptions.value) filmCutAnswer?.complete(cut)
    }

    internal fun cancelFilmCutRequest() {
        filmCutOwner?.let {
            filmCutRequestCancelled = true
            filmCutHandoff.revoke(it.requestId)
            onEvent(StreamScreenEvent.OnAutoPlayConsumed)
        }
        filmCutOwner = null
        filmCutAnswer?.cancel()
        filmCutAnswer = null
        restrictedFilmCut = null
        restrictedFilmCutInputs = null
        _filmCutOptions.value = emptyList()
    }

    internal fun canHandOffPlayback(automatic: Boolean = false): Boolean =
        (!automatic || !filmCutRequestCancelled) && (!languageChoice.usesSessionTracks || languageScopeCurrent())

    internal suspend fun canHandOffFilmCut(playbackInfo: StreamPlaybackInfo): Boolean {
        val requestId = playbackInfo.filmCutRequestId ?: return false
        val owner = filmCutOwner ?: return false
        if (!languageScopeCurrent() || owner.requestId != requestId || partyState.value.isActive) return false
        val settings = playerSettingsDataStore.playerSettingsForProfile(owner.profileId).first()
        return settings.playerPreference == PlayerPreference.INTERNAL &&
            settings.internalPlayerEngine == InternalPlayerEngine.EXOPLAYER && owner == filmCutOwner && languageScopeCurrent() &&
            !partyState.value.isActive
    }
    private val languageContentName: String?
        get() = (contentName ?: title).takeIf { languageChoice.usesSessionTracks }

    private fun languageScopeCurrent(): Boolean =
        playbackProfileId == profileManager.activeProfileId.value &&
            profileRevision == profileManager.profileSelectionRevision.value

    private suspend fun startLanguageSelection() {
        if (_playbackScopeExpired.value) return
        if (!manualSelection && partyHostMedia == null && !pickForMe) {
            val cinema = if (com.nuvio.tv.core.player.CINEMA_AUTOMATIC_HOMOLOGATED && !returningFromRestrictedPlayer && filmCutOwner == null) {
                if (!profileManager.activeProfileReady.value || !languageScopeCurrent()) {
                    _playbackScopeExpired.value = true
                    return
                }
                val preferences = cinemaSettingsStore.automaticEntryPreferences(playbackProfileId)
                if (!profileManager.activeProfileReady.value || !languageScopeCurrent()) {
                    _playbackScopeExpired.value = true
                    return
                }
                preferences
            } else null
            cinemaSession = cinema
            val explicit = savedStateHandle.get<String>("requestLanguage") == "true"
            val oneShotLocal = com.nuvio.tv.data.local.DeviceLocalPlayerPreferences.consumeOneShotLanguageOverride()
            if (chosenLanguage == null && oneShotLocal != null && filmCutOwner == null && !returningFromRestrictedPlayer) {
                chosenLanguage = when (oneShotLocal) {
                    com.nuvio.tv.data.local.DeviceLocalPlayerPreferences.PERMANENT_LANGUAGE_DUBBED -> PlaybackLanguageChoice.DUBBED
                    com.nuvio.tv.data.local.DeviceLocalPlayerPreferences.PERMANENT_LANGUAGE_SUBTITLED -> PlaybackLanguageChoice.SUBTITLED
                    else -> null
                }
            }
            if (chosenLanguage == null && !explicit && filmCutOwner == null && !returningFromRestrictedPlayer) {
                val experienceMode = runCatching {
                    dagger.hilt.android.EntryPointAccessors.fromApplication(
                        context.applicationContext,
                        com.nuvio.tv.core.scout.ask.DanPlusAiEntryPoint::class.java
                    ).experienceModeDataStore().mode.first()
                }.getOrNull()
                if (experienceMode == com.nuvio.tv.domain.model.ExperienceMode.KIDS) {
                    chosenLanguage = PlaybackLanguageChoice.DUBBED
                }
            }
            if (chosenLanguage == null && !explicit && filmCutOwner == null && !returningFromRestrictedPlayer) {
                val localPermanent = deviceLocalPlayerPreferences.permanentPlaybackLanguage.first()
                when (localPermanent) {
                    com.nuvio.tv.data.local.DeviceLocalPlayerPreferences.PERMANENT_LANGUAGE_DUBBED ->
                        chosenLanguage = PlaybackLanguageChoice.DUBBED
                    com.nuvio.tv.data.local.DeviceLocalPlayerPreferences.PERMANENT_LANGUAGE_SUBTITLED ->
                        chosenLanguage = PlaybackLanguageChoice.SUBTITLED
                }
            }
            val settings = if (chosenLanguage == null && !explicit)
                playerSettingsDataStore.playerSettingsForProfile(playbackProfileId).first() else null
            val fixed = settings?.preferredSessionLanguage?.takeIf { it.usesSessionTracks }
            if (settings != null && fixed != null && filmCutOwner == null && !returningFromRestrictedPlayer) {
                if (!profileManager.activeProfileReady.value || !languageScopeCurrent()) {
                    _playbackScopeExpired.value = true
                    return
                }
                if (ratingLimits.limitFor(playbackProfileId) == null) {
                    chosenLanguage = fixed
                    // Reuse the ranked source from DanPlus Signature for both dubbed and subtitled;
                    // manual verification is only forced when the user explicitly selected MANUAL mode.
                    verifySubtitleSource = cinema == null && settings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL
                }
            }
            val ask = chosenLanguage == null && (cinema != null || explicit || settings?.askPlaybackLanguage == true || fixed != null)
            if (ask) {
                if (languageScopeCurrent()) _languagePicker.value = true
                else _playbackScopeExpired.value = true
                return
            }
        }
        playbackEntryReady = true
        loadStreams()
    }

    fun choosePlaybackLanguage(choice: PlaybackLanguageChoice) {
        if (!_languagePicker.value || !languageScopeCurrent()) return
        chosenLanguage = choice
        savedStateHandle["languageChoice"] = choice.name
        _languagePicker.value = false
        playbackEntryReady = true
        loadStreams()
    }

    fun switchLanguageAndRetry(choice: PlaybackLanguageChoice) {
        if (!languageScopeCurrent()) return
        chosenLanguage = choice
        savedStateHandle["languageChoice"] = choice.name
        _languagePicker.value = false
        autoPlayHandledForSession = false
        directAutoPlayFlowEnabledForSession = true
        playbackEntryReady = true
        updateUiStateIfChanged {
            it.copy(
                playbackErrorMessage = null,
                error = null,
                directAutoPlayMessage = null
            )
        }
        loadStreams(forceRefresh = false)
    }

    private val autoSelectionOff: Boolean get() = verifySubtitleSource || manualSelection || partyHostMedia != null || returningFromRestrictedPlayer
    private var partyPickDone = false
    private val copyPrePick = StreamCopyPrePick(
        context, thumbnailCopyDebrid, serverPlayback, directDebridResolver, debridSettingsDataStore.settings,
        identity = videoId,
        title = if (season != null && episode != null) "$contentType|$videoId|$season|$episode"
            else "${contentType.ifBlank { "movie" }}|${contentId ?: videoId}|-1|-1",
        season = season,
        episode = episode,
    )

    /** Set while this picker is choosing a source for a watch party: rows show how they compare with the host's file. */
    val partyFingerprint: com.nuvio.tv.core.party.PartyFingerprint? = partyHostMedia?.fingerprint

    private val _uiState = MutableStateFlow(
        StreamScreenUiState(
            videoId = videoId,
            contentType = contentType,
            title = title,
            poster = poster,
            backdrop = backdrop,
            logo = logo,
            season = season,
            episode = episode,
            episodeName = episodeName,
            runtime = runtime,
            genres = genres,
            year = year
        )
    )
    val uiState: StateFlow<StreamScreenUiState> = _uiState.asStateFlow()
    val watchProgress = run {
        val id = contentId ?: videoId.substringBefore(":")
        if (season != null && episode != null) {
            watchProgressRepository.getEpisodeProgress(id, season, episode, playbackProfileId)
        } else {
            watchProgressRepository.getProgress(id, playbackProfileId)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val streamBadgeSettings = streamBadgeSettingsDataStore.settings

    private val partyState = partyRuntime.state

    val playerPreference = combine(
        playerSettingsDataStore.playerSettings.map { it.playerPreference },
        partyState.map { it.isActive }
    ) { saved, partyActive -> PartyPlayerRule.preferenceFor(saved, partyActive) }
        .distinctUntilChanged()

    val p2pEnabled = torrentSettings.settings
        .map { it.p2pEnabled }
        .distinctUntilChanged()

    fun enableP2p() = torrentSettings.setP2pEnabled(true)

    private inline fun updateUiStateIfChanged(
        transform: (StreamScreenUiState) -> StreamScreenUiState
    ) {
        _uiState.update { state ->
            val next = transform(state)
            if (next == state) state else next
        }
    }

    private fun publishStreamBadges() {
        if (computedBadges.isEmpty()) return
        updateUiStateIfChanged { state ->
            val updatedAddonStreams = withComputedBadges(state.addonStreams, computedBadges) { it.badgeMergeKey() }
            if (updatedAddonStreams === state.addonStreams) return@updateUiStateIfChanged state
            val updatedAllStreams = updatedAddonStreams.flatMap { it.streams }
            val fullFiltered = viewOf(updatedAllStreams, state.selectedAddonFilter)
            streamFilterFullList = fullFiltered
            val pageEnd = state.filteredStreams.size
                .coerceAtLeast(STREAM_FILTER_PAGE_SIZE.coerceAtMost(fullFiltered.size))
                .coerceAtMost(fullFiltered.size)
            state.copy(
                addonStreams = updatedAddonStreams,
                allStreams = updatedAllStreams,
                filteredStreams = if (pageEnd >= fullFiltered.size) fullFiltered
                    else fullFiltered.subList(0, pageEnd)
            )
        }
    }

    private fun scheduleStreamBadgePresentation() {
        // A running job picks up whatever has arrived when it finishes its current pass.
        if (streamBadgePresentationJob?.isActive == true) return

        streamBadgePresentationJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            // Nothing can match without active filters, so skip rebuilding the
            // stream lists for every chunk.
            if (!streamBadgePresentation.hasActiveFilters()) return@launch
            while (true) {
                val pending = _uiState.value.addonStreams
                    .flatMap { it.streams }
                    .filter { it.badgeMergeKey() !in badgeCheckedKeys }
                if (pending.isEmpty()) break
                var unpublished = false
                var lastPublishNs = System.nanoTime()
                for (chunk in pending.chunked(5)) {
                    ensureActive()
                    val chunkGroup = AddonStreams(addonName = "", addonLogo = null, streams = chunk)
                    val badgedChunk = streamBadgePresentation.apply(listOf(chunkGroup))
                        .firstOrNull()?.streams ?: chunk
                    badgedChunk.forEachIndexed { index, badged ->
                        val original = chunk.getOrNull(index) ?: return@forEachIndexed
                        val key = original.badgeMergeKey()
                        if (badged !== original) {
                            computedBadges[key] = badged.badges
                            unpublished = true
                        }
                        badgeCheckedKeys.add(key)
                    }
                    if (unpublished && System.nanoTime() - lastPublishNs >= BADGE_PUBLISH_INTERVAL_NS) {
                        ensureActive()
                        publishStreamBadges()
                        unpublished = false
                        lastPublishNs = System.nanoTime()
                    }
                }
                ensureActive()
                if (unpublished) publishStreamBadges()
            }
        }
    }

    init {
        viewModelScope.launch {
            profileManager.profileSelectionRevision.collect {
                if (!languageScopeCurrent()) {
                    cancelFilmCutRequest()
                    cancelStreamsLoad()
                    _languagePicker.value = false
                    _playbackScopeExpired.value = true
                }
            }
        }
        viewModelScope.launch {
            _uiState
                .map { state -> state.directAutoPlayMessage to state.directAutoPlayProgress }
                .distinctUntilChanged()
                .collectLatest { (message, progress) ->
                    externalPlaybackTracker.updateAutoNextOverlayStatus(message, progress)
                }
        }
        if (autoSelectionOff) {
            // Returning from a playback error: keep the user on stream selection.
            autoPlayHandledForSession = true
            directAutoPlayModeInitializedForSession = true
            directAutoPlayFlowEnabledForSession = false
            _uiState.update {
                it.copy(
                    isDirectAutoPlayFlow = false,
                    showDirectAutoPlayOverlay = false,
                    autoPlayDecided = true,
                    autoPlayStream = null,
                    autoPlayPlaybackInfo = null,
                    directAutoPlayMessage = null
                )
            }
        }
        loadMissingMetaDetailsIfNeeded()
        startWhenRatingFits()
    }

    private fun SavedStateHandle.getOptionalString(key: String): String? {
        return get<String>(key)?.takeIf { it.isNotBlank() }
    }

    fun onEvent(event: StreamScreenEvent) {
        when (event) {
            is StreamScreenEvent.OnAddonFilterSelected -> filterByAddon(event.addonName)
            is StreamScreenEvent.OnStreamSelected -> {
                cancelStreamsLoad()
            }
            StreamScreenEvent.OnAutoPlayConsumed -> {
                cancelCinemaFallbackQuestion()
                if (autoPlayHandledForSession &&
                    _uiState.value.autoPlayStream == null &&
                    _uiState.value.autoPlayPlaybackInfo == null
                ) {
                    return
                }
                autoPlayHandledForSession = true
                directAutoPlayFlowEnabledForSession = false
                // Don't dismiss overlay if external player is active - it should
                // stay visible until user returns from external player.
                val keepOverlay = externalPlaybackTracker.isTracking
                updateUiStateIfChanged {
                    it.copy(
                        autoPlayStream = null,
                        autoPlayPlaybackInfo = null,
                        isDirectAutoPlayFlow = false,
                        showDirectAutoPlayOverlay = if (keepOverlay) true else false,
                        directAutoPlayMessage = null,
                        selectedSourceLine = null
                    )
                }
            }
            StreamScreenEvent.OnRefresh -> {
                updateUiStateIfChanged {
                    it.copy(
                        isLoading = true,
                        error = null,
                        selectedAddonFilter = null,
                        filteredStreams = emptyList()
                    )
                }
                loadStreams(forceRefresh = true)
            }
            StreamScreenEvent.OnRetry -> loadStreams()
            StreamScreenEvent.OnBackPress -> { /* Handle in screen */ }
            StreamScreenEvent.OnResume -> {
                hostInForeground.value = true
                if (!externalPlaybackTracker.isTracking) {
                    streamRepository.setLocalPluginSearchPaused(false)
                }
                // Reattach to the repository-owned session if playback stopped
                // this screen's collector before every source finished.
                if (!streamLoadCompleted && streamLoadJob == null) {
                    loadStreams()
                } else {
                    scheduleStreamBadgePresentation()
                }
            }
        }
    }

    private fun cancelListOrder() {
        synchronized(listOrderLock) {
            listOrderJob?.cancel()
            listOrderJob = null
            listOrder = null
        }
    }

    fun cancelStreamsLoad() {
        cancelListOrder()
        cinemaLoadGeneration++
        cancelCinemaFallbackQuestion()
        streamLoadScope?.cancel()
        streamLoadScope = null
        streamLoadJob = null
        streamBadgePresentationJob?.cancel()
        streamBadgePresentationRequestId += 1
        updateUiStateIfChanged { it.copy(isLoading = false) }
    }

    private fun shouldUseDirectAutoPlayFlow(
        playerPreference: PlayerPreference,
        streamAutoPlayMode: StreamAutoPlayMode
    ): Boolean {
        return streamAutoPlayMode != StreamAutoPlayMode.MANUAL
    }

    private fun loadStreams(forceRefresh: Boolean = false) {
        cinemaLoadGeneration++
        cancelCinemaFallbackQuestion()
        if (!playbackEntryReady || _languagePicker.value || _playbackScopeExpired.value) return
        if (!profileManager.activeProfileReady.value || !languageScopeCurrent()) {
            cancelFilmCutRequest()
            _playbackScopeExpired.value = true
            return
        }
        cancelListOrder()
        streamRepository.setLocalPluginSearchPaused(false)
        TtffTrace.begin("streams_load_start")
        ttffSourcesReadyMarked = false
        streamLoadScope?.cancel()
        filmCutAnswer?.cancel()
        filmCutAnswer = null
        _filmCutOptions.value = emptyList()
        streamLoadScope = null
        streamLoadJob = null
        streamBadgePresentationJob?.cancel()
        streamBadgePresentationRequestId += 1
        if (forceRefresh || _uiState.value.addonStreams.isEmpty()) {
            computedBadges.clear()
            badgeCheckedKeys.clear()
        }
        sourceChipErrorDismissJob?.cancel()
        sessionFillJob?.cancel()
        val newScope = kotlinx.coroutines.CoroutineScope(viewModelScope.coroutineContext + kotlinx.coroutines.SupervisorJob())
        streamLoadScope = newScope
        directDebridResolver.warmUp()
        streamLoadJob = newScope.launch {
            streamLoadCompleted = false
            // LOAD_SPLIT: on a StreamPrefetchCache hit the addon scrape is already
            // done, yet sources_ready can still take about a second. These
            // marks attribute that residual: three sequential DataStore reads run
            // before the scrape is even built, and applySuccess does ordering,
            // badge-merge and chip-merge work on Main afterwards. Logging only.
            val loadSplitT0 = SystemClock.elapsedRealtime()
            val cinema = cinemaSession
            if (cinema != null && !languageScopeCurrent()) { _playbackScopeExpired.value = true; return@launch }
            val basePlayerSettings = (if (languageChoice.usesSessionTracks || filmCutOwner != null || cinema != null) {
                playerSettingsDataStore.playerSettingsForProfile(playbackProfileId).first()
            } else playerSettingsDataStore.playerSettings.first()).forMixPick(pickForMe)
            val playerSettings = if (cinema != null) basePlayerSettings.copy(streamAutoPlayMode = StreamAutoPlayMode.QUALITY_RANK) else basePlayerSettings
            val cinemaPreferences = if (cinema != null) debridSettingsDataStore.settingsForProfile(playbackProfileId).first().streamPreferences else null
            if (cinema != null && !languageScopeCurrent()) { _playbackScopeExpired.value = true; return@launch }
            cinemaDebridPreferences = cinemaPreferences
            listSortBestFirst = playerSettings.streamListSort == StreamListSort.BEST_QUALITY_FIRST
            android.util.Log.i(TAG, "LOAD_SPLIT playerSettings=${SystemClock.elapsedRealtime() - loadSplitT0}ms")
            if (latestDebridStreamPreferences == null) {
                val preferences = if (languageChoice.usesSessionTracks || filmCutOwner != null) {
                    debridSettingsDataStore.settingsForProfile(playbackProfileId)
                } else debridSettingsDataStore.settings
                latestDebridStreamPreferences = preferences.first().streamPreferences
            }
            if (autoSelectionOff) {
                if (verifySubtitleSource) _uiState.update { it.copy(isDirectAutoPlayFlow = false,
                    showDirectAutoPlayOverlay = false, autoPlayDecided = true, autoPlayStream = null,
                    autoPlayPlaybackInfo = null, directAutoPlayMessage = null) }
                directAutoPlayModeInitializedForSession = true
                directAutoPlayFlowEnabledForSession = false
                autoPlayHandledForSession = true
            } else if (!directAutoPlayModeInitializedForSession) {
                directAutoPlayFlowEnabledForSession = shouldUseDirectAutoPlayFlow(
                    playerPreference = playerSettings.playerPreference,
                    streamAutoPlayMode = playerSettings.streamAutoPlayMode
                )
                // In MANUAL mode, still enable direct auto-play if a persisted
                // binge group exists - same behavior as playNextEpisode in the player.
                if (!directAutoPlayFlowEnabledForSession &&
                    playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode &&
                    playerSettings.streamAutoPlayReuseBingeGroup
                ) {
                    val bingeSplitT0 = SystemClock.elapsedRealtime()
                    val hasBingeGroup = contentId?.let { bingeGroupCacheDataStore.get(it) } != null
                    android.util.Log.i(TAG, "LOAD_SPLIT bingeGroup=${SystemClock.elapsedRealtime() - bingeSplitT0}ms")
                    if (hasBingeGroup) {
                        directAutoPlayFlowEnabledForSession = true
                    }
                }
                directAutoPlayModeInitializedForSession = true
            }

            if (
                playerSettings.streamAutoPlayMode == StreamAutoPlayMode.REGEX_MATCH &&
                !StreamAutoPlayPolicy.isRegexSelectionConfigured(playerSettings.streamAutoPlayRegex)
            ) {
                directAutoPlayFlowEnabledForSession = false
                autoPlayHandledForSession = true
            }

            val directFlowActive = directAutoPlayFlowEnabledForSession
            val reviewOwner = filmCutOwner?.takeIf { directFlowActive && !autoPlayHandledForSession &&
                playerSettings.playerPreference == PlayerPreference.INTERNAL &&
                playerSettings.internalPlayerEngine == InternalPlayerEngine.EXOPLAYER && !partyState.value.isActive &&
                playerSettings.streamAutoPlayMode != StreamAutoPlayMode.MANUAL }
            var cutReviewInFlight = false
            var cutReviewComplete = reviewOwner == null
            var filmCutStreamSnapshot: List<Stream> = emptyList()
            var resolvedAutoPlayTarget = false

            if (directFlowActive) {
                val hasPrefetchedSource = com.nuvio.tv.core.stream.StreamPrefetchCache.selectionFor(
                    type = contentType,
                    videoId = videoId,
                    season = season,
                    episode = episode
                ) != null
                updateUiStateIfChanged {
                    it.copy(
                        isDirectAutoPlayFlow = true,
                        showDirectAutoPlayOverlay = true,
                        autoPlayDecided = true,
                        selectedSourceLine = null,
                        directAutoPlayMessage = if (playerSettings.showPlayerLoadingStatus) {
                            context.getString(
                                if (hasPrefetchedSource) R.string.player_loading_preparing
                                else R.string.stream_finding_source
                            )
                        } else {
                            null
                        }
                    )
                }
            } else {
                updateUiStateIfChanged {
                    it.copy(autoPlayDecided = true)
                }
            }

            // Last-link records do not retain the evidence needed for a language choice.
            if (cinema == null && reviewOwner == null && !autoPlayHandledForSession && !languageChoice.usesSessionTracks &&
                playerSettings.streamReuseLastLinkEnabled) {
                val cached = streamLinkCacheDataStore.getValid(
                    contentKey = streamCacheKey,
                    maxAgeMs = playerSettings.streamReuseLastLinkCacheHours * 60L * 60L * 1000L
                )
                if (cached != null) {
                    autoPlayHandledForSession = true
                    resolvedAutoPlayTarget = true
                    val isCachedTorrent = cached.infoHash != null && cached.url.isNullOrBlank()
                    if (!isCachedTorrent) streamLinkCacheDataStore.markReplayed(streamCacheKey, cached)
                    val showOverlay = PartyPlayerRule.preferenceFor(
                        playerSettings.playerPreference,
                        partyState.value.isActive
                    ) == PlayerPreference.EXTERNAL
                    updateUiStateIfChanged {
                        it.copy(
                            autoPlayPlaybackInfo = StreamPlaybackInfo(
                                url = cached.url.takeIf { u -> u.isNotBlank() },
                                title = title,
                                streamName = cached.streamName,
                                year = cached.year ?: year,
                                isExternal = false,
                                isTorrent = isCachedTorrent,
                                infoHash = cached.infoHash,
                                ytId = null,
                                headers = cached.headers,
                                contentId = contentId ?: videoId.substringBefore(":"),
                                contentType = contentType,
                                contentName = contentName ?: title,
                                poster = poster,
                                backdrop = backdrop,
                                logo = logo,
                                videoId = videoId,
                                season = season,
                                episode = episode,
                                episodeTitle = episodeName,
                                bingeGroup = cached.bingeGroup,
                                profileId = playbackProfileId,
                                filename = cached.filename,
                                videoHash = cached.videoHash,
                                videoSize = cached.videoSize,
                                fileIdx = cached.fileIdx,
                                sources = cached.sources,
                                contentLanguage = cached.contentLanguage ?: contentLanguage,
                                audioDelayMs = cached.audioDelayMs,
                                audioDelayLanguage = cached.audioDelayLanguage,
                                addonName = cached.addonName,
                                addonLogo = cached.addonLogo,
                                streamDescription = cached.streamDescription
                            ),
                            showDirectAutoPlayOverlay = showOverlay || it.showDirectAutoPlayOverlay,
                            isDirectAutoPlayFlow = showOverlay || it.isDirectAutoPlayFlow
                        )
                    }
                }
            }

            updateUiStateIfChanged {
                it.copy(
                    isLoading = forceRefresh || it.allStreams.isEmpty(),
                    error = null,
                    showDirectAutoPlayOverlay = if (directFlowActive) true else it.showDirectAutoPlayOverlay
                )
            }

            val isNativeServerRequest = serverStreams.isNativeRequest(videoId)
            val serverSourceNames = serverStreams.sources(contentType, videoId, season, episode).map { it.name }
            val preferredServerNames = serverStreams.preferredSourceNames(contentType, videoId)
            val serverFirstNames = if (cinema == null && playerSettings.streamAutoPlayMode != StreamAutoPlayMode.MANUAL) {
                serverStreams.autoPlayFirstNames(contentType, videoId)
            } else emptySet()
            val addonsSplitT0 = SystemClock.elapsedRealtime()
            val installedAddons = if (isNativeServerRequest) {
                emptyList()
            } else {
                addonRepository.getInstalledAddons().first().enabledAddons()
            }
            android.util.Log.i(
                TAG,
                "LOAD_SPLIT installedAddons=${SystemClock.elapsedRealtime() - addonsSplitT0}ms " +
                    "preScrapeTotal=${SystemClock.elapsedRealtime() - loadSplitT0}ms"
            )
            val installedAddonOrder = installedAddons.map { it.displayName }
            val directDebridSourceNames = emptyList<String>()
            val directDebridAvailable = false
            val persistedBingeGroup = if (cinema == null && reviewOwner == null && playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode &&
                playerSettings.streamAutoPlayReuseBingeGroup) {
                contentId?.let { bingeGroupCacheDataStore.get(it) }
            } else null
            val persistedFilename = if (persistedBingeGroup != null) {
                contentId?.let { bingeGroupCacheDataStore.getFilename(it) }
            } else null
            val persistedInfoHash = if (persistedBingeGroup != null) {
                contentId?.let { bingeGroupCacheDataStore.getInfoHash(it) }
            } else null
            // The file the last episode played from, moved on to this episode's number, so the
            // same release is preferred inside the binge group.
            val bingeGroupNextFilename = persistedFilename?.let { bingeGroupNextFilename(it) }

            // Extracted so both selection call sites below, and future callers
            // that must predict the same winner (ranking during the prefetch,
            // pre-resolve), share one argument assembly. Every field here is
            // already a snapshot: playerSettings from one .first(),
            // installedAddonOrder from one getInstalledAddons().first(),
            // persistedBingeGroup from one cache read.
            var autoPlayInputs = AutoPlaySelection.Inputs(
                mode = playerSettings.streamAutoPlayMode,
                regexPattern = playerSettings.streamAutoPlayRegex,
                source = playerSettings.streamAutoPlaySource,
                installedAddonNames = installedAddonOrder.toSet(),
                selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
                preferredBingeGroup = persistedBingeGroup,
                languageChoice = languageChoice,
                contentName = if (reviewOwner != null) contentName ?: title else languageContentName
            )

            cinemaInputs = autoPlayInputs.takeIf { cinema != null }

            suspend fun applySuccess(addonStreamGroups: List<AddonStreams>, isAllLoaded: Boolean) {
                val applyT0 = SystemClock.elapsedRealtime()
                val orderedAddonStreams = StreamAutoPlaySelector.orderAddonStreams(
                    addonStreamGroups,
                    installedAddonOrder,
                    preferredServerNames
                )
                val applyOrderMs = SystemClock.elapsedRealtime() - applyT0

                // Preserve badges already computed by prior badge jobs so they
                // don't vanish when repository emits fresh (badge-less) streams.
                val existingBadgedStreams = _uiState.value.allStreams
                    .filter { it.badges.isNotEmpty() }
                    .associateBy { it.badgeMergeKey() }

                val mergedAddonStreams = if (existingBadgedStreams.isEmpty()) {
                    orderedAddonStreams
                } else {
                    orderedAddonStreams.map { group ->
                        group.copy(
                            streams = group.streams.map { stream ->
                                val existing = existingBadgedStreams[stream.badgeMergeKey()]
                                if (existing != null && stream.badges.isEmpty()) {
                                    stream.copy(badges = existing.badges)
                                } else {
                                    stream
                                }
                            }
                        )
                    }
                }

                val allStreams = mergedAddonStreams.flatMap { it.streams }
                val applyBadgeMs = SystemClock.elapsedRealtime() - applyT0 - applyOrderMs
                val availableAddons = mergedAddonStreams.map { it.addonName }

                if (!cutReviewComplete) {
                    if (!isAllLoaded || cutReviewInFlight || reviewOwner != filmCutOwner || !languageScopeCurrent()) return
                    cutReviewInFlight = true
                    val preferences = latestDebridStreamPreferences
                    val reviewInputs = autoPlayInputs
                    val (supported, options) = withContext(Dispatchers.Default) {
                        val readyStreams = allStreams.filter { it.filmCutDirectUrl() != null &&
                            !directDebridResolver.shouldResolveToPlayableStream(it) }
                        readyStreams to AutoPlaySelection.availableFilmCuts(readyStreams, reviewInputs, preferences)
                    }
                    if (reviewOwner != filmCutOwner || !languageScopeCurrent() || autoPlayHandledForSession) return
                    if (options.isNotEmpty()) {
                        val answer = CompletableDeferred<FilmCut?>()
                        filmCutAnswer = answer
                        _filmCutOptions.value = options
                        val cut = answer.await()
                        _filmCutOptions.value = emptyList()
                        filmCutAnswer = null
                        if (reviewOwner != filmCutOwner || !languageScopeCurrent()) return
                        if (cut != null && reviewOwner != null) {
                            restrictedFilmCut = FilmCutSessionSelection(reviewOwner, cut, reviewInputs.languageChoice.name)
                            autoPlayInputs = reviewInputs.copy(selectedFilmCut = cut.name)
                            restrictedFilmCutInputs = autoPlayInputs
                            filmCutStreamSnapshot = supported
                        }
                    }
                    cutReviewComplete = true
                    cutReviewInFlight = false
                }

                // A server set to go first gets its answer in before a binge group match can win.
                val waitForServerFirst = directAutoPlayFlowEnabledForSession && serverFirstNames.isNotEmpty() && !isAllLoaded &&
                    allStreams.none { it.addonName in serverFirstNames }
                // Early binge group match: if we have a persisted binge group, try to
                // match it immediately on every emission without waiting for all addons.
                val earlyBingeGroupMatch = if (
                    !autoPlayHandledForSession && !resolvedAutoPlayTarget && persistedBingeGroup != null && !waitForServerFirst
                ) {
                    val debridPreferences = latestDebridStreamPreferences
                    withContext(Dispatchers.Default) {
                        bingeGroupFileMatch(
                            streams = allStreams,
                            bingeGroup = persistedBingeGroup,
                            nextFilename = bingeGroupNextFilename,
                            infoHash = persistedInfoHash,
                            debridPreferences = debridPreferences
                        ) ?: AutoPlaySelection.select(
                            streams = allStreams,
                            inputs = autoPlayInputs,
                            debridStreamPreferences = debridPreferences,
                            bingeGroupOnly = true
                        )
                    }.takeUnless { resolvedAutoPlayTarget || autoPlayHandledForSession }
                } else null

                // Auto-select only after all addons have responded or the
                // configured timeout has elapsed. This gives slower addons a
                // chance to return higher-quality streams before the selector
                // picks from whatever is available.
                val shouldAutoSelect = !autoPlayHandledForSession && !resolvedAutoPlayTarget && isAllLoaded
                // Ranking here, on Main.immediate, costs about 350-400 ms,
                // mostly inside DirectDebridStreamFilter.factsFor, so the
                // prefetch ranks seconds early instead. The gate below discards
                // the cached winner unless every setting that decided it still
                // holds, so a divergent pick is structurally excluded rather
                // than detected. src=live with a reason is the honest fallback
                // and must not be read as a win.
                val partyPick = partyHostMedia?.takeIf { !partyPickDone }?.let { host ->
                    com.nuvio.tv.core.party.PartyStreamMatcher
                        .pick(host.fingerprint, allStreams) { it.partyFingerprint() }
                        ?.let(allStreams::get)
                }
                if (partyPick != null) {
                    partyPickDone = true
                } else if (isAllLoaded && !partyPickDone && partyHostMedia?.sharedUrl != null) {
                    partyPickDone = true
                    updateUiStateIfChanged { it.copy(autoPlayPlaybackInfo = partySharedLinkPlayback(partyHostMedia)) }
                }
                // A server set to go first wins as soon as it answers with the title.
                val serverFirst = if (
                    autoPlayInputs.selectedFilmCut == null && directAutoPlayFlowEnabledForSession && serverFirstNames.isNotEmpty() &&
                    !autoPlayHandledForSession && !resolvedAutoPlayTarget
                ) {
                    val debridPreferences = latestDebridStreamPreferences
                    withContext(Dispatchers.Default) {
                        com.nuvio.tv.core.player.serverFirstPick(allStreams, serverFirstNames,
                            requireSelection = languageChoice.usesSessionTracks || autoPlayInputs.selectedFilmCut != null) { own ->
                            AutoPlaySelection.select(streams = own, inputs = autoPlayInputs, debridStreamPreferences = debridPreferences)
                        }
                    }.takeUnless { resolvedAutoPlayTarget || autoPlayHandledForSession }
                } else null
                val selectedAutoPlayStream = partyPick ?: serverFirst ?: earlyBingeGroupMatch ?: if (!shouldAutoSelect) {
                    null
                } else if (cinema != null) {
                    val inputs = autoPlayInputs
                    val preferences = cinemaPreferences
                    withContext(Dispatchers.Default) {
                        AutoPlaySelection.selectCinema(allStreams, inputs, preferences, cinema, season = season, episode = episode)
                    }
                        .takeIf { languageScopeCurrent() && !resolvedAutoPlayTarget && !autoPlayHandledForSession }
                } else if (autoPlayInputs.selectedFilmCut != null) {
                    val inputs = autoPlayInputs
                    val preferences = latestDebridStreamPreferences
                    val streams = filmCutStreamSnapshot
                    withContext(Dispatchers.Default) { AutoPlaySelection.select(streams, inputs, preferences) }
                        .takeIf { reviewOwner == filmCutOwner && languageScopeCurrent() &&
                            !resolvedAutoPlayTarget && !autoPlayHandledForSession }
                } else {
                    val gateT0 = SystemClock.elapsedRealtime()
                    val outcome = PrefetchedSelectionGate.resolve(
                        prefetched = com.nuvio.tv.core.stream.StreamPrefetchCache.selectionFor(
                            type = contentType,
                            videoId = videoId,
                            season = season,
                            episode = episode
                        ),
                        snapshot = SelectionSnapshot(
                            inputs = autoPlayInputs,
                            installedAddonOrder = installedAddonOrder,
                            preferences = latestDebridStreamPreferences,
                            preferredServerNames = preferredServerNames
                        ),
                        streams = allStreams,
                        identityOf = { it.badgeMergeKey() }
                    )
                    when (outcome) {
                        is SelectionOutcome.Hit -> {
                            android.util.Log.i(
                                TAG,
                                "R2_SELECT src=prefetch " +
                                    "ms=${SystemClock.elapsedRealtime() - gateT0}"
                            )
                            outcome.stream
                        }
                        is SelectionOutcome.Live -> {
                            val debridPreferences = latestDebridStreamPreferences
                            val eligibleStreams = allStreams.filterNot { candidate ->
                                RecentFailedSourceCooldown.isCoolingDown(candidate.infoHash ?: candidate.url ?: candidate.name)
                            }.ifEmpty { allStreams }
                            val ranked = withContext(Dispatchers.Default) {
                                AutoPlaySelection.select(
                                    streams = eligibleStreams,
                                    inputs = autoPlayInputs,
                                    debridStreamPreferences = debridPreferences
                                )
                            }
                            val live = ranked.takeUnless { resolvedAutoPlayTarget || autoPlayHandledForSession }
                            android.util.Log.i(
                                TAG,
                                "R2_SELECT src=live reason=${outcome.reason} " +
                                    "ms=${SystemClock.elapsedRealtime() - gateT0}"
                            )
                            live
                        }
                    }
                }
                // APPLY_SPLIT: a residual of up to ~900 ms sits between the
                // stream list arriving and the sources_ready mark below. Everything
                // timed here runs on Dispatchers.Main.immediate via viewModelScope,
                // and applySuccess runs twice -- once at isAllLoaded=false and again
                // on flow completion -- so order and badge work is paid twice while
                // the ranking is paid once. selectAutoPlayStream fans out to
                // StreamQualityRank.rank, which derives facts from every stream name.
                // Logging only.
                val applySelectMs = SystemClock.elapsedRealtime() - applyT0 - applyOrderMs - applyBadgeMs
                android.util.Log.i(
                    TAG,
                    "APPLY_SPLIT allLoaded=$isAllLoaded groups=${mergedAddonStreams.size} " +
                        "streams=${allStreams.size} order=${applyOrderMs}ms badge=${applyBadgeMs}ms " +
                        "select=${applySelectMs}ms ranked=$shouldAutoSelect " +
                        "total=${SystemClock.elapsedRealtime() - applyT0}ms"
                )
                if (shouldAutoSelect && !ttffSourcesReadyMarked) {
                    ttffSourcesReadyMarked = true
                    TtffTrace.mark("sources_ready")
                }
                if (shouldAutoSelect && !resolvedAutoPlayTarget && !autoPlayHandledForSession &&
                    autoPlayInputs.selectedFilmCut != null && selectedAutoPlayStream == null) {
                    showDirectDebridPlaybackError(context.getString(R.string.film_cut_source_unavailable), refreshStreams = false)
                    autoPlayHandledForSession = true
                }
                if (selectedAutoPlayStream != null) {
                    TtffTrace.mark("auto_selected")
                    resolvedAutoPlayTarget = true
                }

                val fullFiltered = viewOf(allStreams, _uiState.value.selectedAddonFilter)
                streamFilterFullList = fullFiltered
                val currentPageSize = _uiState.value.filteredStreams.size
                val isFirstLoad = currentPageSize == 0
                val paginatedStreams = if (isFirstLoad && fullFiltered.size > STREAM_FILTER_PAGE_SIZE) {
                    fullFiltered.subList(0, STREAM_FILTER_PAGE_SIZE)
                } else {
                    fullFiltered
                }

                updateUiStateIfChanged {
                    it.copy(
                        isLoading = false,
                        addonStreams = mergedAddonStreams,
                        allStreams = allStreams,
                        filteredStreams = paginatedStreams,
                        availableAddons = availableAddons,
                        sourceChips = mergeSourceChipStatuses(
                            existing = _uiState.value.sourceChips,
                            succeededNames = mergedAddonStreams.map { it.addonName }
                        ),
                        // Preserve an already-resolved stream: the post-collect
                        // "isAllLoaded=true" pass re-runs the selector with
                        // shouldAutoSelect=false once a target is resolved, and
                        // would otherwise clobber the real pick with null before
                        // Compose observes it.
                        autoPlayStream = selectedAutoPlayStream ?: it.autoPlayStream,
                        error = null,
                        playbackErrorMessage = if (isAllLoaded && it.playbackErrorMessage == context.getString(R.string.debrid_stale_stream)) null else it.playbackErrorMessage,
                        showDirectAutoPlayOverlay = if (directAutoPlayFlowEnabledForSession || it.autoPlayPlaybackInfo != null) {
                            true
                        } else {
                            false
                        }
                    )
                }
                publishStreamBadges()
                scheduleStreamBadgePresentation()
            }

            if (shouldAttemptEmbeddedMetaStreamLookup()) {
                getEmbeddedStreamsFromMeta()?.let { embeddedAddonStreams ->
                    Log.d(
                        TAG,
                        "Using embedded video streams for videoId=$videoId count=${embeddedAddonStreams.streams.size}"
                    )
                    applySuccess(listOf(embeddedAddonStreams), isAllLoaded = true)
                    updateSourceChipsForEmbedded(embeddedAddonStreams.addonName)
                    if (directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) {
                        directAutoPlayFlowEnabledForSession = false
                        updateUiStateIfChanged {
                            it.copy(
                                isDirectAutoPlayFlow = false,
                                showDirectAutoPlayOverlay = false,
                                directAutoPlayMessage = null
                            )
                        }
                    }
                    return@launch
                }
            }

            val alreadySucceededNames = if (forceRefresh) {
                emptySet()
            } else {
                _uiState.value.addonStreams.mapTo(linkedSetOf()) { it.addonName }
            }
            updateSourceChipsForFetchStart(
                installedAddons = installedAddons,
                directDebridSourceNames = directDebridSourceNames,
                serverSourceNames = serverSourceNames,
                includePlugins = !isNativeServerRequest,
                alreadySucceededNames = alreadySucceededNames
            )

            var lastSuccessData: List<AddonStreams>? = null
            var partialHandedOver = false
            var listFailed = false
            var autoSelectTriggered = false
            var timeoutElapsed = false
            var debridPreparationLaunched = false
            val isUnlimitedTimeout = playerSettings.streamAutoPlayTimeoutSeconds == PlayerSettings.STREAM_AUTOPLAY_TIMEOUT_UNLIMITED

            fun launchDirectDebridPreparationIfNeeded(streamGroups: List<AddonStreams>) {
                if (!cutReviewComplete || restrictedFilmCut != null || debridPreparationLaunched || streamGroups.none { group -> group.streams.any { it.isReadyForDebridPreparation() } }) {
                    return
                }
                debridPreparationLaunched = true
                // Off the main thread: each prepared link rewrites the whole stream list,
                // and the badge job can make that update retry many times.
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
                    directDebridStreamPreparer.prepare(
                        streams = _uiState.value.allStreams,
                        season = season,
                        episode = episode,
                        playerSettings = playerSettings,
                        installedAddonNames = installedAddonOrder.toSet(),
                        languageChoice = languageChoice,
                        contentName = languageContentName,
                        selectedFilmCut = autoPlayInputs.selectedFilmCut
                    ) { original, prepared ->
                        updateUiStateIfChanged { state ->
                            val updatedGroups = directDebridStreamPreparer.replacePreparedStream(
                                groups = state.addonStreams,
                                original = original,
                                prepared = prepared
                            )
                            if (updatedGroups == state.addonStreams) {
                                state
                            } else {
                                val updatedAllStreams = updatedGroups.flatMap { addonStreams ->
                                    addonStreams.streams
                                }
                                val fullFiltered = viewOf(updatedAllStreams, state.selectedAddonFilter)
                                streamFilterFullList = fullFiltered
                                val pageEnd = state.filteredStreams.size
                                    .coerceAtLeast(STREAM_FILTER_PAGE_SIZE.coerceAtMost(fullFiltered.size))
                                    .coerceAtMost(fullFiltered.size)
                                state.copy(
                                    addonStreams = updatedGroups,
                                    allStreams = updatedAllStreams,
                                    filteredStreams = if (pageEnd >= fullFiltered.size) fullFiltered
                                        else fullFiltered.subList(0, pageEnd)
                                )
                            }
                        }
                    }
                }
            }

            val streamLoadInner = launch {
                // A completed details-page prefetch is emitted here as one
                // Success followed by completion -- exactly the shape of a very
                // fast scrape -- so the collect below and the post-collect
                // isAllLoaded=true pass behave identically. A miss returns the
                // live repository flow unchanged.
                val sourceResults = if (reviewOwner != null) {
                    streamRepository.getStreamsFromAllAddons(contentType, videoId, season, episode, forceRefresh = forceRefresh)
                } else {
                    com.nuvio.tv.core.stream.StreamPrefetchCache.streamsFor(
                        repository = streamRepository,
                        type = contentType,
                        videoId = videoId,
                        season = season,
                        episode = episode,
                        forceRefresh = forceRefresh,
                        priorityBingeGroup = persistedBingeGroup
                    )
                }
                sourceResults
                    // Each emission carries the FULL accumulated
                    // list and applySuccess reprocesses all of it (ordering,
                    // badge merge, chip merge) on Main. conflate() drops
                    // intermediate emissions that arrive while a presentation
                    // pass is still running: zero added latency for a lone
                    // addon, and burst arrivals from many addons collapse to
                    // one pass over the latest accumulation. The final
                    // emission is always delivered.
                    .conflate()
                    .collect { result ->
                    when (result) {
                        is NetworkResult.Success -> {
                            lastSuccessData = result.data
                            applySuccess(result.data, isAllLoaded = false)
                            launchDirectDebridPreparationIfNeeded(result.data)

                            if (autoSelectTriggered || resolvedAutoPlayTarget || autoPlayHandledForSession) {
                                // Already resolved — nothing more to do.
                            } else if (timeoutElapsed) {
                                // Timeout elapsed: run full auto-select (binge
                                // group preferred, then fallback to mode).
                                applySuccess(result.data, isAllLoaded = true)
                                if (resolvedAutoPlayTarget) {
                                    autoSelectTriggered = true
                                } else if (cutReviewComplete && directAutoPlayFlowEnabledForSession && !isUnlimitedTimeout) {
                                    // Bounded/instant timeout: no match found.
                                    // If there are still torrents with a pending
                                    // debrid cache check, wait for the next emission
                                    // (which will carry the CACHED/NOT_CACHED result)
                                    // instead of showing the picker immediately.
                                    val hasCheckingTorrents = result.data.any { group ->
                                        group.streams.any { s ->
                                            s.isTorrent() && s.debridCacheStatus?.state == com.nuvio.tv.domain.model.StreamDebridCacheState.CHECKING
                                        }
                                    }
                                    if (!hasCheckingTorrents) {
                                        autoPlayHandledForSession = true
                                        directAutoPlayFlowEnabledForSession = false
                                        updateUiStateIfChanged {
                                            it.copy(
                                                isDirectAutoPlayFlow = false,
                                                showDirectAutoPlayOverlay = false,
                                                directAutoPlayMessage = null
                                            )
                                        }
                                    }
                                }
                            } else if (directFlowActive && persistedBingeGroup != null && serverFirstNames.isEmpty()) {
                                // Before timeout: eagerly check binge group only
                                // (no fallback to FIRST_STREAM/REGEX yet). If a
                                // match is found we can start playback immediately
                                // without waiting for the full timeout.
                                val orderedStreams = StreamAutoPlaySelector.orderAddonStreams(
                                    result.data, installedAddonOrder, preferredServerNames
                                )
                                val allStreams = orderedStreams.flatMap { it.streams }
                                val debridPreferences = latestDebridStreamPreferences
                                val earlyMatch = withContext(Dispatchers.Default) {
                                    bingeGroupFileMatch(
                                        streams = allStreams,
                                        bingeGroup = persistedBingeGroup,
                                        nextFilename = bingeGroupNextFilename,
                                        infoHash = persistedInfoHash,
                                        debridPreferences = debridPreferences
                                    ) ?: AutoPlaySelection.select(
                                        streams = allStreams,
                                        inputs = autoPlayInputs,
                                        debridStreamPreferences = debridPreferences,
                                        bingeGroupOnly = true
                                    )
                                }.takeUnless { resolvedAutoPlayTarget || autoPlayHandledForSession }
                                if (earlyMatch != null) {
                                    resolvedAutoPlayTarget = true
                                    autoSelectTriggered = true
                                    updateUiStateIfChanged {
                                        it.copy(
                                            autoPlayStream = earlyMatch,
                                            showDirectAutoPlayOverlay = true
                                        )
                                    }
                                }
                            }
                            if (resolvedAutoPlayTarget && !partialHandedOver) {
                                partialHandedOver = true
                                handOverToPlayer(result.data, partial = true)
                            }
                        }
                        is NetworkResult.Error -> {
                            listFailed = true
                            if (directAutoPlayFlowEnabledForSession) {
                                directAutoPlayFlowEnabledForSession = false
                            }
                            updateUiStateIfChanged {
                                it.copy(
                                    isLoading = false,
                                    error = result.message,
                                    isDirectAutoPlayFlow = false,
                                    showDirectAutoPlayOverlay = false,
                                    directAutoPlayMessage = null
                                )
                            }
                        }
                        NetworkResult.Loading -> {
                            updateUiStateIfChanged {
                                it.copy(
                                    isLoading = forceRefresh || it.allStreams.isEmpty(),
                                    showDirectAutoPlayOverlay = if (directAutoPlayFlowEnabledForSession) {
                                        true
                                    } else {
                                        it.showDirectAutoPlayOverlay
                                    }
                                )
                            }
                        }
                    }
                }
                // All addons finished — run auto-select if not yet triggered
                if (!autoSelectTriggered) {
                    autoSelectTriggered = true
                    lastSuccessData?.let { applySuccess(it, isAllLoaded = true) }
                }
                // If this collect's pool was cut short by the prefetch
                // completion cap (capHit) and chips are still loading, the missing
                // sources are alive in the session, not dead. Fill the manual list
                // from the session in the background WITHOUT gating auto-select
                // (already resolved above), then mark ERROR only for genuinely dead
                // addons. Non-capHit / fully-loaded collects mark immediately.
                // Detached on viewModelScope so it never defers
                // streamLoadCompleted; cancelled at the next loadStreams.
                val hasLoadingChips = _uiState.value.sourceChips.any {
                    it.status == SourceChipStatus.LOADING
                }
                val cutShort = reviewOwner == null && com.nuvio.tv.core.stream.StreamPrefetchCache.capHitFor(
                    contentType, videoId, season, episode
                )
                if (hasLoadingChips && cutShort) {
                    sessionFillJob?.cancel()
                    sessionFillJob = viewModelScope.launch {
                        var filled: List<AddonStreams>? = null
                        streamRepository.getStreamsFromAllAddons(
                            contentType, videoId, season, episode
                        ).collect { fillResult ->
                            if (fillResult is NetworkResult.Success) {
                                filled = fillResult.data
                                applySuccess(fillResult.data, isAllLoaded = false)
                            }
                        }
                        filled?.let { handOverToPlayer(it) }
                        markRemainingSourceChipsAsError()
                        copyListReady()
                    }
                } else {
                    if (!cutShort && !listFailed) lastSuccessData?.let { handOverToPlayer(it) }
                    markRemainingSourceChipsAsError()
                }
                if (pickForMe && !(hasLoadingChips && cutShort) && _uiState.value.allStreams.isEmpty() &&
                    scoutMixSession.noSources(contentId, videoId)
                ) {
                    _mixHasNoSources.value = true
                }
                if (cutReviewComplete && directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) {
                    directAutoPlayFlowEnabledForSession = false
                    // All addons finished with no instant stream to auto-play: drop the loader and
                    // reveal the manual picker now instead of holding until the hard timeout. Clear
                    // isLoading too, so an empty result set doesn't leave the screen stuck loading.
                    updateUiStateIfChanged {
                        it.copy(
                            isLoading = false,
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                            directAutoPlayMessage = null
                        )
                    }
                    externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
                }
                copyListReady()
            }

            // Timeout semantics:
            // - 0 (instant): timeoutElapsed immediately, first addon response
            //   triggers auto-select; if no match -> dismiss overlay at once.
            // - 1-30s (bounded): wait the configured delay, then auto-select
            //   from whatever streams arrived; if no match -> dismiss overlay.
            // - unlimited: check each addon response as it arrives; if a match
            //   is found use it immediately; otherwise keep waiting until all
            //   addons finish or the hard timeout (60s) forces a fallback.
            val timeoutMs = playerSettings.streamAutoPlayTimeoutSeconds * 1_000L
            if (reviewOwner != null) {
                delay(if (PlayerSettings.isBoundedTimeout(playerSettings.streamAutoPlayTimeoutSeconds)) timeoutMs else 5_000L)
            } else if (PlayerSettings.isBoundedTimeout(playerSettings.streamAutoPlayTimeoutSeconds)) {
                delay(timeoutMs)
            }
            timeoutElapsed = true
            val directDebridLoadedByTimeout = !directDebridAvailable ||
                lastSuccessData?.any { it.addonName in directDebridSourceNames } == true
            if (!autoSelectTriggered && lastSuccessData != null && directDebridLoadedByTimeout) {
                applySuccess(lastSuccessData, isAllLoaded = true)
                if (resolvedAutoPlayTarget) {
                    autoSelectTriggered = true
                }
            }

            // For instant/bounded timeout: if streams arrived but no auto-play
            // target was resolved, tear down the overlay immediately so the
            // user sees the stream picker.
            // For unlimited: keep the overlay — we continue checking as more
            // addons respond until the hard timeout below.
            if (cutReviewComplete && directFlowActive && !resolvedAutoPlayTarget && lastSuccessData != null && !isUnlimitedTimeout) {
                // If torrents are still pending cache check, the next emission
                // will carry the result — don't tear down yet.
                val hasCheckingTorrents = lastSuccessData?.any { group ->
                    group.streams.any { s ->
                        s.isTorrent() && s.debridCacheStatus?.state == com.nuvio.tv.domain.model.StreamDebridCacheState.CHECKING
                    }
                } == true
                if (!hasCheckingTorrents) {
                    autoPlayHandledForSession = true
                    directAutoPlayFlowEnabledForSession = false
                    updateUiStateIfChanged {
                        it.copy(
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                            directAutoPlayMessage = null
                        )
                    }
                }
            }

            // Hard wall-clock fallback: if the upstream stream flow never terminates
            // (e.g. a scraper hangs and keeps the plugin channelFlow open), the direct
            // autoplay overlay would otherwise stay visible indefinitely. Force a
            // teardown so the user lands in the manual stream list with whatever
            // results have already arrived.
            if (directFlowActive) {
                delay(DIRECT_AUTOPLAY_HARD_TIMEOUT_MS)
                // A resolved target that never actually started playback (e.g. a dead
                // Reuse Last Link) leaves the loader up, since every earlier teardown is
                // gated on !resolvedAutoPlayTarget. Only stuck if still foregrounded: a
                // healthy external launch backgrounds us and keeps the VM alive behind
                // the player for the whole episode.
                val hasResolvedOverlay = resolvedAutoPlayTarget &&
                    (_uiState.value.showDirectAutoPlayOverlay || _uiState.value.externalPlayerOverlayVisible)
                if (hasResolvedOverlay) {
                    DirectAutoPlayWatchdogPolicy.awaitForeground(hostInForeground)
                }
                val phantomStuck = DirectAutoPlayWatchdogPolicy.shouldTearDownResolvedTarget(
                    resolvedAutoPlayTarget = resolvedAutoPlayTarget,
                    hostInForeground = hostInForeground.value,
                    showDirectAutoPlayOverlay = _uiState.value.showDirectAutoPlayOverlay,
                    externalPlayerOverlayVisible = _uiState.value.externalPlayerOverlayVisible
                )
                if ((directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) || phantomStuck) {
                    Log.w(TAG, "Direct autoplay hard timeout reached; falling back to manual selection")
                    lastSuccessData?.let {
                        if (!autoSelectTriggered) {
                            autoSelectTriggered = true
                            applySuccess(it, isAllLoaded = true)
                        }
                    }
                    if ((!resolvedAutoPlayTarget && !cutReviewInFlight) || phantomStuck) {
                        directAutoPlayFlowEnabledForSession = false
                        updateUiStateIfChanged {
                            it.copy(
                                isLoading = false,
                                isDirectAutoPlayFlow = false,
                                showDirectAutoPlayOverlay = false,
                                externalPlayerOverlayVisible = false,
                                autoPlayPlaybackInfo = null,
                                directAutoPlayMessage = null
                            )
                        }
                        externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
                        streamLoadInner.cancel()
                        markRemainingSourceChipsAsError()
                    }
                }
            }
            // Wait for the inner collection to actually finish before
            // marking the load as completed.  Without this join the outer
            // coroutine races past the timeout/hard-timeout blocks and
            // sets streamLoadCompleted = true while addons are still
            // being fetched — which makes OnResume think there is nothing
            // left to do when the user returns from the player.
            streamLoadInner.join()
            // Only mark completed if the coroutine was NOT cancelled.
            // ensureActive() throws CancellationException if the scope
            // was cancelled (e.g. user selected a stream and navigated
            // to the player), preventing a false "completed" flag that
            // would block resumption on return.
            ensureActive()
            streamLoadCompleted = true
            copyListReady()
        }
    }

    /** The list in the order it is shown, so the stream taken as the one that plays is the top one on screen. */
    private fun copyListReady() {
        if (cinemaSession != null) return
        copyPrePick.listReady(viewModelScope, ::shownOrder, ::copyListShown) {
            playerSettingsDataStore.playerSettings.first()
        }
    }

    /** The finished list, or what came before an automatic pick, for the player opened from this screen ([StreamListHandOver]). */
    private fun handOverToPlayer(streams: List<AddonStreams>, partial: Boolean = false) {
        StreamListHandOver.shared.put(
            com.nuvio.tv.core.stream.StreamPrefetchCache.keyOf(contentType, videoId, season, episode),
            streams,
            SystemClock.elapsedRealtime(),
            partial
        )
    }

    private fun shownOrder(): List<Stream> {
        val all = _uiState.value.allStreams
        val order = listOrder?.takeIf { listSortBestFirst && it.covers(all) } ?: return all
        return order.apply(all)
    }

    /** The source list is up for the user to pick from: no automatic pick, no watch party pick, the app in front. */
    private fun copyListShown(): Boolean {
        val ui = _uiState.value
        return partyHostMedia == null && hostInForeground.value && !ui.isLoading && ui.allStreams.isNotEmpty() &&
            !ui.isDirectAutoPlayFlow && !ui.showDirectAutoPlayOverlay && !ui.externalPlayerOverlayVisible &&
            ui.autoPlayStream == null && ui.autoPlayPlaybackInfo == null
    }

    private fun shouldAttemptEmbeddedMetaStreamLookup(): Boolean {
        if (serverStreams.isNativeRequest(videoId)) return false
        val metaId = contentId?.takeIf { it.isNotBlank() } ?: return false
        if (contentType.isBlank()) return false
        if (metaRepository.getCachedMeta(contentType, metaId)?.videos?.any {
                it.id == videoId && it.streams.isNotEmpty()
            } == true) return true
        if (contentType.equals("other", ignoreCase = true)) return true

        val canonicalVideoMetaId = videoId.substringBefore(":")
        return !metaId.equals(canonicalVideoMetaId, ignoreCase = true)
    }

    private suspend fun updateSourceChipsForFetchStart(
        installedAddons: List<com.nuvio.tv.domain.model.Addon>,
        directDebridSourceNames: List<String>,
        serverSourceNames: List<String>,
        includePlugins: Boolean,
        alreadySucceededNames: Set<String> = emptySet()
    ) {
        val addonNames = installedAddons
            .filter { it.supportsStreamResourceForChip(contentType) }
            .map { it.displayName }

        val pluginNames = try {
            if (includePlugins && pluginManager.pluginsEnabled.first()) {
                val groupByRepository = pluginManager.groupStreamsByRepository.first()
                val scrapers = pluginManager.enabledScrapers.first()
                    .filter { it.supportsType(contentType) }
                if (groupByRepository) {
                    val repositoriesById = pluginManager.repositories.first().associateBy { it.id }
                    scrapers
                        .map { scraper ->
                            repositoriesById[scraper.repositoryId]?.name?.takeIf { it.isNotBlank() } ?: scraper.name
                        }
                        .distinct()
                } else {
                    scrapers
                        .map { it.name }
                        .distinct()
                }
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }

        val orderedNames = (serverSourceNames + directDebridSourceNames + addonNames + pluginNames).distinct()
        if (orderedNames.isEmpty()) {
            updateUiStateIfChanged { it.copy(sourceChips = emptyList()) }
            return
        }

        updateUiStateIfChanged { state ->
            state.copy(
                sourceChips = orderedNames.map { name ->
                    if (name in alreadySucceededNames) {
                        SourceChipItem(name = name, status = SourceChipStatus.SUCCESS)
                    } else {
                        SourceChipItem(name = name, status = SourceChipStatus.LOADING)
                    }
                }
            )
        }
    }

    private fun updateSourceChipsForEmbedded(name: String) {
        updateUiStateIfChanged { state ->
            val chips = if (state.sourceChips.any { it.name == name }) {
                state.sourceChips.map { chip ->
                    if (chip.name == name) chip.copy(status = SourceChipStatus.SUCCESS) else chip
                }
            } else {
                listOf(SourceChipItem(name = name, status = SourceChipStatus.SUCCESS))
            }
            state.copy(sourceChips = chips)
        }
    }

    private fun mergeSourceChipStatuses(
        existing: List<SourceChipItem>,
        succeededNames: List<String>
    ): List<SourceChipItem> {
        if (succeededNames.isEmpty()) return existing
        if (existing.isEmpty()) {
            return succeededNames.distinct().map { name ->
                SourceChipItem(name = name, status = SourceChipStatus.SUCCESS)
            }
        }

        val successSet = succeededNames.toSet()
        val updated = existing.map { chip ->
            if (chip.name in successSet) chip.copy(status = SourceChipStatus.SUCCESS) else chip
        }.toMutableList()

        val knownNames = updated.map { it.name }.toSet()
        succeededNames.forEach { name ->
            if (name !in knownNames) {
                updated += SourceChipItem(name = name, status = SourceChipStatus.SUCCESS)
            }
        }
        return updated
    }

    private fun markRemainingSourceChipsAsError() {
        var markedAnyError = false
        updateUiStateIfChanged { state ->
            val hasPending = state.sourceChips.any { it.status == SourceChipStatus.LOADING }
            if (!hasPending) return@updateUiStateIfChanged state
            markedAnyError = true
            state.copy(
                sourceChips = state.sourceChips.map { chip ->
                    if (chip.status == SourceChipStatus.LOADING) {
                        chip.copy(status = SourceChipStatus.ERROR)
                    } else {
                        chip
                    }
                }
            )
        }
        if (markedAnyError) {
            scheduleErrorChipRemoval()
        }
    }

    private fun scheduleErrorChipRemoval() {
        sourceChipErrorDismissJob?.cancel()
        sourceChipErrorDismissJob = viewModelScope.launch {
            delay(1600L)
            updateUiStateIfChanged { state ->
                val remaining = state.sourceChips.filterNot { it.status == SourceChipStatus.ERROR }
                if (remaining.size == state.sourceChips.size) state else state.copy(sourceChips = remaining)
            }
        }
    }

    private fun com.nuvio.tv.domain.model.Addon.supportsStreamResourceForChip(type: String): Boolean {
        return resources.any { resource ->
            resource.name == "stream" &&
                (resource.types.isEmpty() || resource.types.any { it.equals(type, ignoreCase = true) }) &&
                run {
                    val prefixes = resource.idPrefixes?.takeIf { it.isNotEmpty() }
                        ?: idPrefixes.takeIf { it.isNotEmpty() }
                    prefixes == null || prefixes.any { prefix -> videoId.startsWith(prefix) }
                }
        }
    }

    private suspend fun getEmbeddedStreamsFromMeta(): AddonStreams? {
        val metaId = contentId?.takeIf { it.isNotBlank() } ?: return null
        val cached = metaRepository.getCachedMeta(contentType, metaId)
            ?.takeIf { meta -> meta.videos.any { it.id == videoId && it.streams.isNotEmpty() } }
        val meta = cached ?: run {
            val result = metaRepository.getMetaFromAllAddons(type = contentType, id = metaId)
                .first { it !is NetworkResult.Loading }
            (result as? NetworkResult.Success)?.data
        } ?: return null
        val video = meta.videos.firstOrNull { it.id == videoId } ?: return null
        if (video.streams.isEmpty()) return null

        val streams = video.streams.map { stream ->
            stream.copy(
                name = stream.name ?: stream.title ?: stream.description ?: embeddedStreamFallbackName,
                addonName = embeddedStreamGroupName,
                addonLogo = null
            )
        }

        return AddonStreams(
            addonName = embeddedStreamGroupName,
            addonLogo = null,
            streams = streams
        )
    }

    private fun loadMissingMetaDetailsIfNeeded() {
        val requiresMetadataLookup = genres.isNullOrBlank() || year.isNullOrBlank() || runtime == null
        val metaId = contentId ?: videoId.substringBefore(":")
        if (metaId.isBlank() || contentType.isBlank()) return

        viewModelScope.launch {
            val result = metaRepository.getMetaFromAllAddons(type = contentType, id = metaId)
                .first { it !is NetworkResult.Loading }

            if (result !is NetworkResult.Success) return@launch

            val meta = result.data
            playbackMetaVideos = meta.videos
            if (!requiresMetadataLookup) return@launch
            val metaGenres = meta.genres.takeIf { it.isNotEmpty() }
                ?.joinToString(" • ") { localizedGenreLabel(context, it) }
            val metaYear = meta.releaseInfo
                ?.substringBefore("-")
                ?.takeIf { it.isNotBlank() }
            val metaRuntime = extractRuntimeMinutes(meta)

            _uiState.update { state ->
                val posterValue = state.poster ?: meta.poster
                val backdropValue = state.backdrop ?: meta.backdropUrl
                val logoValue = state.logo ?: meta.logo
                val genresValue = state.genres?.takeIf { it.isNotBlank() } ?: metaGenres
                val yearValue = state.year?.takeIf { it.isNotBlank() } ?: metaYear
                val runtimeValue = state.runtime ?: metaRuntime
                if (state.poster == posterValue &&
                    state.backdrop == backdropValue &&
                    state.logo == logoValue &&
                    state.genres == genresValue &&
                    state.year == yearValue &&
                    state.runtime == runtimeValue
                ) {
                    state
                } else {
                    state.copy(
                        poster = posterValue,
                        backdrop = backdropValue,
                        logo = logoValue,
                        genres = genresValue,
                        year = yearValue,
                        runtime = runtimeValue
                    )
                }
            }
        }
    }

    private fun extractRuntimeMinutes(meta: Meta): Int? {
        if (season != null && episode != null) {
            return meta.videos.firstOrNull { it.season == season && it.episode == episode }?.runtime
        }
        return parseRuntimeMinutes(meta.runtime)
    }

    private fun filterByAddon(addonName: String?) {
        streamFilterExpandJob?.cancel()
        updateUiStateIfChanged { state ->
            if (state.selectedAddonFilter == addonName) {
                return@updateUiStateIfChanged state
            }
            val fullFiltered = viewOf(state.allStreams, addonName)
            streamFilterFullList = fullFiltered
            val paginatedStreams = if (fullFiltered.size > STREAM_FILTER_PAGE_SIZE) {
                fullFiltered.subList(0, STREAM_FILTER_PAGE_SIZE)
            } else {
                fullFiltered
            }
            state.copy(
                selectedAddonFilter = addonName,
                filteredStreams = paginatedStreams
            )
        }
    }

    /**
     * The links of one view (All, or one source). With Best quality first they are ranked with the order worked out
     * for every link; links that arrived after it go last until the ranking, done off the main thread, catches up.
     */
    private fun viewOf(all: List<Stream>, addonName: String?): List<Stream> {
        val chosen = if (addonName == null) all else all.filter { it.addonName == addonName }
        if (!listSortBestFirst || all.isEmpty()) return groupStreamsByProvider(chosen)
        val order = listOrder
        if (order == null || !order.covers(all)) scheduleListOrder(all)
        return order?.apply(chosen) ?: chosen
    }

    private fun scheduleListOrder(all: List<Stream>) {
        synchronized(listOrderLock) {
            listOrderJob?.cancel()
            val requestedPreferences = latestDebridStreamPreferences
            val requestedStreams = all.toList()
            listOrderJob = viewModelScope.launch {
                val order = withContext(Dispatchers.Default) {
                    StreamListOrder.of(requestedStreams, requestedPreferences) { it.badgeMergeKey() }
                }
                ensureActive()
                updateUiStateIfChanged { state ->
                    if (!order.canPublish(requestedStreams, state.allStreams, requestedPreferences,
                            latestDebridStreamPreferences, listSortBestFirst)) return@updateUiStateIfChanged state
                    listOrder = order
                    val fullFiltered = order.apply(
                        state.selectedAddonFilter?.let { name -> state.allStreams.filter { it.addonName == name } }
                            ?: state.allStreams
                    )
                    streamFilterFullList = fullFiltered
                    val pageEnd = state.filteredStreams.size
                        .coerceAtLeast(STREAM_FILTER_PAGE_SIZE.coerceAtMost(fullFiltered.size))
                        .coerceAtMost(fullFiltered.size)
                    state.copy(
                        filteredStreams = if (pageEnd >= fullFiltered.size) fullFiltered
                            else fullFiltered.subList(0, pageEnd)
                    )
                }
            }
        }
    }

    fun expandFilteredStreamsIfNeeded() {
        val current = _uiState.value.filteredStreams
        val full = streamFilterFullList
        if (current.size >= full.size) return
        val nextEnd = (current.size + STREAM_FILTER_PAGE_SIZE).coerceAtMost(full.size)
        updateUiStateIfChanged {
            it.copy(filteredStreams = full.subList(0, nextEnd))
        }
    }

    suspend fun prewarmSelectedPlayback(playbackInfo: StreamPlaybackInfo) {
        if (playbackInfo.isServerStream || playbackInfo.filmCutRequestId != null) return
        com.nuvio.tv.ui.screens.player.SlowStartServer.noteStream(
            playbackInfo.url, playbackInfo.streamName, playbackInfo.streamDescription, playbackInfo.addonName
        )
        com.nuvio.tv.ui.screens.player.PlayerPlaybackNetworking.prewarmSelectedPlayback(
            playbackInfo.url, playbackInfo.headers
        )
    }

    suspend fun resolveStreamForPlayback(stream: Stream, automatic: Boolean = false): StreamPlaybackInfo? {
        if (!canHandOffPlayback(automatic)) return null
        val selection = restrictedFilmCut
        if (selection != null) {
            if (automatic) return resolveRestrictedFilmCut(stream, selection)
            // Selecting a row after a restricted miss is a new, explicit manual choice.
            onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            cancelFilmCutRequest()
        }
        if (automatic && !matchesSessionLanguage(stream)) return null
        val cinema = cinemaSession.takeIf { automatic }
        if (cinema != null) {
            val inputs = cinemaInputs ?: return null
            val preferences = cinemaDebridPreferences ?: return null
            val admitted = withContext(Dispatchers.Default) {
                AutoPlaySelection.selectCinema(listOf(stream), inputs, preferences, cinema, season = season, episode = episode) != null
            }
            if (!admitted || !languageScopeCurrent()) return null
        }
        playedFallbackSource = null
        val resolved = resolveStreamForPlayback(stream, triedKeys = emptySet(), strictCinema = cinema != null)?.takeIf {
            canHandOffPlayback(automatic) && (cinema == null || cinemaScopeCurrent())
        } ?: return null
        val fallback = playedFallbackSource
        val preferences = cinemaDebridPreferences
        if (cinema != null && fallback != null && preferences != null) {
            val downgrade = withContext(Dispatchers.Default) {
                AutoPlaySelection.cinemaResolutionDowngrade(stream, fallback, preferences)
            }
            if (!cinemaScopeCurrent() || cinemaSession != cinema || cinemaDebridPreferences != preferences) return null
            if (downgrade != null) withContext(Dispatchers.Main.immediate) {
                if (cinemaScopeCurrent() && cinemaSession == cinema && cinemaDebridPreferences == preferences) {
                    android.widget.Toast.makeText(context,
                        context.getString(R.string.cinema_resolution_downgrade, downgrade.second, downgrade.first),
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        if (!canHandOffPlayback(automatic) || (cinema != null && !cinemaScopeCurrent())) return null
        if (cinema == null) return resolved
        val address = resolved.url?.takeIf { SourceFailoverSelection.addressKey(it) != null } ?: return null
        val sessionInputs = cinemaInputs ?: return null
        val sessionPreferences = cinemaDebridPreferences ?: return null
        val intentLanguage = com.nuvio.tv.core.player.CinemaLanguage.entries.firstOrNull { it.name == languageChoice.name } ?: return null
        if (!cinemaScopeCurrent() || resolved.videoId.isNullOrBlank()) return null
        val grant = com.nuvio.tv.core.player.CinemaPlayerGrant(playbackProfileId,
            com.nuvio.tv.core.player.CinemaPlaybackIntent(intentLanguage, profileRevision),
            resolved.contentId, resolved.videoId, address, cinema, sessionInputs, sessionPreferences,
            (fallback ?: stream).takeIf { it.getStreamUrl() == address })
        return resolved.copy(cinemaRequestId = com.nuvio.tv.core.player.cinemaPlayerHandoff.offer(grant))
    }

    internal fun showFilmCutSourceUnavailable() {
        cancelFilmCutRequest()
        autoPlayHandledForSession = true
        showDirectDebridPlaybackError(context.getString(R.string.film_cut_source_unavailable), refreshStreams = false)
    }

    private suspend fun resolveRestrictedFilmCut(
        stream: Stream,
        selection: FilmCutSessionSelection
    ): StreamPlaybackInfo? {
        val inputs = restrictedFilmCutInputs ?: return null
        val expectedUrl = stream.filmCutDirectUrl()
        val preferences = latestDebridStreamPreferences
        val admitted = withContext(Dispatchers.Default) {
            expectedUrl != null && !directDebridResolver.shouldResolveToPlayableStream(stream) &&
                AutoPlaySelection.admitsExplicitFilmCut(stream, inputs, preferences)
        }
        val owner = filmCutOwner ?: return null
        if (selection != restrictedFilmCut || !languageScopeCurrent() ||
            !selection.owner.isCurrent(owner)
        ) return null
        if (!admitted || expectedUrl == null ||
            !selection.accepts(owner, languageChoice.name, stream.filmCutEvidence(inputs.contentName))
        ) {
            showFilmCutSourceUnavailable()
            return null
        }

        val playback = getStreamForPlayback(stream, saveLastLink = false, attachSidecar = false).copy(
            filmCutRequestId = owner.requestId,
            bingeGroup = null,
            audioDelayMs = null,
            audioDelayLanguage = null
        )
        if (playback.isExternal || playback.isTorrent || playback.url != expectedUrl ||
            playback.contentId != owner.contentId || playback.videoId != owner.videoId
        ) {
            showFilmCutSourceUnavailable()
            return null
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (!profileManager.activeProfileReady.value || !languageScopeCurrent() ||
            restrictedFilmCut != selection || filmCutOwner != owner || filmCutRequestCancelled) return null
        filmCutHandoff.offer(FilmCutPlaybackGrant(selection, expectedUrl, playback.headers.orEmpty().toMap()))
        return playback
    }

    private suspend fun resolveStreamForPlayback(stream: Stream, triedKeys: Set<String>, strictCinema: Boolean = false): StreamPlaybackInfo? {
        if (strictCinema && !cinemaScopeCurrent()) return null
        if (_uiState.value.isDirectAutoPlayFlow && languageChoice == PlaybackLanguageChoice.DUBBED) {
            val filter = com.nuvio.tv.core.debrid.DirectDebridStreamFilter
            val line = if (filter.portugueseAudioRank(stream, languageContentName) != Int.MAX_VALUE) {
                filter.advertisedQualityLabel(stream)?.let {
                    context.getString(R.string.playback_portuguese_source_quality, it)
                } ?: context.getString(R.string.playback_portuguese_source)
            } else null
            updateUiStateIfChanged { it.copy(selectedSourceLine = line) }
        }
        copyPrePick.picked(stream)
        stream.serverTarget?.let { target -> return prepareServerStream(stream, target) }
        TtffTrace.mark("resolve_start")
        if (stream.youTubeIdToResolve() != null) {
            return resolveYouTubeStreamForPlayback(stream)
        }
        val canResolve = directDebridResolver.shouldResolveToPlayableStream(stream)
        if (!canResolve && (!strictCinema || SourceFailoverSelection.addressKey(stream.getStreamUrl()) != null)) {
            Log.d(TAG, "resolveStreamForPlayback: no debrid resolve needed, using direct URL")
            TtffTrace.mark("resolve_skip_direct")
            return getStreamForPlayback(stream)
        }

        Log.d(TAG, "resolveStreamForPlayback: starting debrid resolve for stream=${stream.name} addon=${stream.addonName}")
        val resolveStartMs = System.currentTimeMillis()

        val showLoadingStatus = playerSettingsDataStore.playerSettings.first().showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(
                        if (triedKeys.isEmpty() && it.isDirectAutoPlayFlow) R.string.player_loading_preparing
                        else R.string.debrid_resolving_stream
                    )
                } else {
                    null
                },
                playbackErrorMessage = null
            )
        }

        val basePlaybackInfo = if (strictCinema) getStreamForPlayback(stream, saveLastLink = false,
            attachSidecar = false, finishStreamLoad = false) else getStreamForPlayback(stream)
        if (strictCinema && !cinemaScopeCurrent()) return null
        val result = if (canResolve) directDebridResolver.resolve(stream, season, episode,
            mayAddToAccount = !strictCinema) else DirectDebridResolveResult.NotCached
        if (strictCinema && !cinemaScopeCurrent()) return null
        val resolveMs = System.currentTimeMillis() - resolveStartMs
        Log.d(TAG, "resolveStreamForPlayback: debrid resolve completed in ${resolveMs}ms result=${result::class.simpleName}")

        return when (result) {
            is DirectDebridResolveResult.Success -> {
                RecentFailedSourceCooldown.clearFailure(stream.infoHash ?: stream.url ?: stream.name)
                if (!_uiState.value.isDirectAutoPlayFlow) {
                    updateUiStateIfChanged {
                        it.copy(
                            showDirectAutoPlayOverlay = false,
                            directAutoPlayMessage = null
                        )
                    }
                } else {
                    updateUiStateIfChanged {
                        it.copy(directAutoPlayMessage = null)
                    }
                }
                cancelStreamsLoad()
                val resolved = basePlaybackInfo.copy(
                    url = result.url,
                    isExternal = false,
                    isTorrent = false,
                    headers = null,
                    filename = result.filename ?: basePlaybackInfo.filename,
                    videoSize = result.videoSize ?: basePlaybackInfo.videoSize
                )
                StreamSidecarSubtitles.set(result.url, stream.subtitles)
                // Save resolved URL to cache for reuse last link
                if (!result.url.isNullOrBlank()) {
                    pendingCacheSaveJob = viewModelScope.launch {
                        streamLinkCacheDataStore.save(
                            contentKey = streamCacheKey,
                            url = result.url,
                            streamName = resolved.streamName,
                            headers = null,
                            filename = resolved.filename,
                            videoHash = resolved.videoHash,
                            videoSize = resolved.videoSize,
                            infoHash = resolved.infoHash,
                            fileIdx = resolved.fileIdx,
                            bingeGroup = resolved.bingeGroup,
                            contentLanguage = contentLanguage,
                            year = year,
                            addonName = resolved.addonName,
                            addonLogo = resolved.addonLogo,
                            streamDescription = resolved.streamDescription
                        )
                    }
                }
                TtffTrace.mark("resolve_done")
                resolved
            }
            DirectDebridResolveResult.MissingApiKey -> {
                showDirectDebridPlaybackError(context.getString(R.string.debrid_missing_api_key), refreshStreams = false)
                null
            }
            DirectDebridResolveResult.NotCached -> {
                RecentFailedSourceCooldown.recordFailure(stream.infoHash ?: stream.url ?: stream.name)
                tryNextAutoFailoverSource(
                    stream = stream,
                    triedKeys = triedKeys,
                    strictCinema = strictCinema,
                    logReason = "not cached",
                    exhaustedMessage = context.getString(R.string.debrid_not_cached)
                )
            }
            DirectDebridResolveResult.Stale -> {
                RecentFailedSourceCooldown.recordFailure(stream.infoHash ?: stream.url ?: stream.name)
                tryNextAutoFailoverSource(
                    stream = stream,
                    triedKeys = triedKeys,
                    strictCinema = strictCinema,
                    logReason = "stale source",
                    exhaustedMessage = context.getString(R.string.debrid_stale_stream)
                )
            }
            is DirectDebridResolveResult.Busy -> {
                showDirectDebridPlaybackError(context.getString(R.string.debrid_busy, result.httpStatus), refreshStreams = false)
                null
            }
            DirectDebridResolveResult.Error -> {
                RecentFailedSourceCooldown.recordFailure(stream.infoHash ?: stream.url ?: stream.name)
                tryNextAutoFailoverSource(
                    stream = stream,
                    triedKeys = triedKeys,
                    strictCinema = strictCinema,
                    logReason = "debrid resolution error",
                    exhaustedMessage = context.getString(R.string.debrid_resolution_failed)
                )
            }
        }
    }

    private suspend fun resolveYouTubeStreamForPlayback(stream: Stream): StreamPlaybackInfo? {
        Log.d(TAG, "resolveStreamForPlayback: resolving YouTube stream=${stream.name} addon=${stream.addonName}")
        val showLoadingStatus = playerSettingsDataStore.playerSettings.first().showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(R.string.youtube_resolving_stream)
                } else {
                    null
                },
                playbackErrorMessage = null
            )
        }

        val resolved = youTubeStreamResolver.resolve(stream)
        if (resolved == null) {
            showDirectDebridPlaybackError(context.getString(R.string.youtube_resolution_failed), refreshStreams = false)
            return null
        }
        if (!_uiState.value.isDirectAutoPlayFlow) {
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    directAutoPlayMessage = null
                )
            }
        } else {
            updateUiStateIfChanged {
                it.copy(directAutoPlayMessage = null)
            }
        }
        // The resolved URL stops working after a few hours, so it isn't kept for reusing the last link.
        return getStreamForPlayback(resolved, saveLastLink = false)
    }

    private suspend fun prepareServerStream(stream: Stream, target: ServerPlaybackTarget): StreamPlaybackInfo? {
        val showLoadingStatus = playerSettingsDataStore.playerSettings.first().showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                directAutoPlayMessage = if (showLoadingStatus) context.getString(R.string.player_loading_preparing) else null,
                playbackErrorMessage = null
            )
        }
        val session = try {
            serverPlayback.prepare(target)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    directAutoPlayMessage = null,
                    playbackErrorMessage = context.getString(error.serverPlaybackMessageRes())
                )
            }
            return null
        }
        updateUiStateIfChanged {
            if (it.isDirectAutoPlayFlow) it.copy(directAutoPlayMessage = null)
            else it.copy(showDirectAutoPlayOverlay = false, directAutoPlayMessage = null)
        }
        val playbackInfo = getStreamForPlayback(stream).copy(
            url = session.url,
            headers = session.headers.takeIf { it.isNotEmpty() },
            isServerStream = true
        )
        StreamSidecarSubtitles.set(session.url, session.subtitles + stream.subtitles)
        return playbackInfo
    }

    fun onPlaybackErrorShown() {
        updateUiStateIfChanged { it.copy(playbackErrorMessage = null) }
    }

    fun rememberPlayedPlugin(bingeGroup: String?) {
        pluginManager.recordPluginProviderPlay(bingeGroup)
    }

    fun onInternalPlayerLaunching(restricted: Boolean = false) {
        if (restricted) savedStateHandle["filmCutHandoffStarted"] = true
        streamRepository.setLocalPluginSearchPaused(true)
        updateUiStateIfChanged {
            it.copy(showDirectAutoPlayOverlay = false, directAutoPlayMessage = null)
        }
    }

    /**
     * Returns true if an external player is currently active (launched but not yet returned).
     * Used to keep the overlay visible while external player is on screen.
     */
    fun isExternalPlayerActive(): Boolean = externalPlaybackTracker.isTracking

    fun isExternalPlayerAutoLaunch(): Boolean = externalPlaybackTracker.isAutoLaunch

    /** True when this screen was reached by an auto-next that the user has since aborted, so its
     *  pending auto-launch should be skipped (fall back to the source list). */
    fun isAutoNextContinuationAborted(): Boolean = externalPlaybackTracker.isAutoNextContinuationAborted()

    fun consumeAbortedAutoNextContinuation() = externalPlaybackTracker.consumeAbortedAutoNextContinuation()

    /** Release the MainActivity auto-next loader once this Stream screen has settled. Hides the
     *  overlay only; it must not abort the chain, or a fast settle would suppress the next advance. */
    fun dismissExternalAutoNextOverlay(forceRelease: Boolean = false) {
        externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = forceRelease)
    }

    /** Set to true when external player is launched, reset on stop. */
    private var externalPlayerLaunched = false
    private var externalPlayerLaunchTimeMs = 0L

    // Foreground gate for the stuck-loader timeout; healthy external playback
    // backgrounds us (ON_STOP). True at init since the screen starts visible.
    private val hostInForeground = MutableStateFlow(true)

    fun onHostStopped() {
        hostInForeground.value = false
        cancelCinemaFallbackQuestion()
    }
    private var externalOverlayHideJob: kotlinx.coroutines.Job? = null

    fun stopExternalPlayerTracking() {
        if (!externalPlayerLaunched) return
        // Ignore if called during subtitle fetch (MAX_VALUE) or within 500ms of
        // actual player launch — this is a spurious ON_RESUME from DisposableEffect
        // registration, not a real return from external player.
        if (externalPlayerLaunchTimeMs == Long.MAX_VALUE) return
        if (System.currentTimeMillis() - externalPlayerLaunchTimeMs < 500L) return
        externalPlayerLaunched = false
        externalPlayerLaunchTimeMs = 0L
        if (isTorrentStreamStarted) {
            torrentService.stopStream()
            isTorrentStreamStarted = false
        }
        if (com.nuvio.tv.core.player.ZidooPlayerMonitor.isZidooDevice()) {
            externalPlaybackTracker.dismissOverlayOnly()
        } else {
            externalPlaybackTracker.stopTracking()
        }
        streamRepository.setLocalPluginSearchPaused(false)
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = false,
                directAutoPlayMessage = null,
                directAutoPlayProgress = null
            )
        }
        // Secondary cover. The primary flash fix is the tracker's auto-next loader (raised in
        // MainActivity.onStart on return); this just keeps the stream-screen loader up ~0.7s so
        // the episode list can't paint underneath during the handoff. On auto-next, navigation
        // replaces this screen first; on a plain exit the cover lingers ~0.7s then the list shows.
        externalOverlayHideJob?.cancel()
        externalOverlayHideJob = viewModelScope.launch {
            kotlinx.coroutines.delay(700L)
            updateUiStateIfChanged { it.copy(externalPlayerOverlayVisible = false) }
        }
    }

    private fun matchesSessionLanguage(stream: Stream): Boolean =
        StreamAutoPlaySelector.matchesLanguage(stream, languageChoice, latestDebridStreamPreferences, languageContentName)

    private fun cinemaScopeCurrent(): Boolean = profileManager.activeProfileReady.value &&
        languageScopeCurrent() && canHandOffPlayback(automatic = true) && cinemaSession != null

    private suspend fun nextStrictCinemaSource(stream: Stream, tried: Set<String>): Stream? {
        if (!cinemaScopeCurrent()) return null
        val cinema = cinemaSession ?: return null
        val inputs = cinemaInputs ?: return null
        val preferences = cinemaDebridPreferences ?: return null
        val pool = _uiState.value.allStreams.toList()
        if (cinema.fallback == com.nuvio.tv.core.player.CinemaFallback.ASK) {
            val scope = AutoPlaySelection.CinemaFallbackScope(playbackProfileId, profileRevision, cinemaLoadGeneration)
            fun valid() = cinemaScopeCurrent() && hostInForeground.value && !isAutoNextContinuationAborted() &&
                _uiState.value.autoPlayStream != null &&
                cinemaLoadGeneration == scope.session && cinemaSession == cinema &&
                cinemaInputs == inputs && cinemaDebridPreferences == preferences
            if (!valid() || cinemaFallbackAnswer != null) return null
            val movie = contentType.equals("movie", ignoreCase = true)
            val offer = withContext(Dispatchers.Default) {
                AutoPlaySelection.proposeCinemaFallback(scope, pool, stream, tried, inputs, preferences,
                    cinema, season, episode, movie, MAX_NOT_CACHED_FALLBACKS)
            } ?: return null
            if (!valid() || cinemaFallbackAnswer != null) return null
            val answer = AutoPlaySelection.CinemaFallbackAnswer(offer)
            cinemaFallbackAnswer = answer
            _cinemaFallbackOffer.value = offer
            val accepted = try {
                answer.await()
            } finally {
                if (cinemaFallbackAnswer === answer) cancelCinemaFallbackQuestion()
            }
            if (!accepted || !valid()) return null
            // Re-read actual per-profile rules after the human decision, before any provider request.
            val liveCinema = cinemaSettingsStore.automaticEntryPreferences(playbackProfileId)
            val livePreferences = debridSettingsDataStore.settingsForProfile(playbackProfileId).first().streamPreferences
            val livePlayer = playerSettingsDataStore.playerSettingsForProfile(playbackProfileId).first()
            val liveAddons = addonRepository.getInstalledAddons().first().enabledAddons().map { it.displayName }.toSet()
            if (!valid() || liveCinema != cinema || livePreferences != preferences ||
                livePlayer.streamAutoPlaySource != inputs.source || livePlayer.streamAutoPlayRegex != inputs.regexPattern ||
                livePlayer.streamAutoPlaySelectedAddons != inputs.selectedAddons ||
                livePlayer.streamAutoPlaySelectedPlugins != inputs.selectedPlugins || liveAddons != inputs.installedAddonNames) return null
            val confirmed = withContext(Dispatchers.Default) {
                AutoPlaySelection.confirmCinemaFallback(offer, true, scope, _uiState.value.allStreams.toList(),
                    stream, tried, inputs, livePreferences, cinema, season, episode, movie, MAX_NOT_CACHED_FALLBACKS)
            }
            return confirmed?.takeIf { valid() && it in _uiState.value.allStreams }
        }
        val selected = withContext(Dispatchers.Default) {
            AutoPlaySelection.selectCinemaFallback(pool, stream, tried, inputs, preferences, cinema, season, episode,
                contentType.equals("movie", ignoreCase = true), MAX_NOT_CACHED_FALLBACKS)
        }
        return selected?.takeIf { cinemaScopeCurrent() && cinemaSession == cinema && cinemaInputs == inputs &&
            cinemaDebridPreferences == preferences && it in _uiState.value.allStreams }
    }

    private suspend fun tryNextAutoFailoverSource(
        stream: Stream,
        triedKeys: Set<String>,
        strictCinema: Boolean,
        logReason: String,
        exhaustedMessage: String
    ): StreamPlaybackInfo? {
        val tried = triedKeys + listOfNotNull(
            SourceFailoverSelection.failoverKey(stream),
            SourceFailoverSelection.addressKey(stream.getStreamUrl()),
            SourceFailoverSelection.debridKey(stream)
        )
        val next = if (strictCinema) nextStrictCinemaSource(stream, tried) else nextCachedSourceAfter(stream, tried)
        if (strictCinema && !cinemaScopeCurrent()) return null
        if (next != null && tried.size <= MAX_NOT_CACHED_FALLBACKS * 3) {
            Log.i(TAG, "resolveStreamForPlayback: $logReason, trying next source (${next.addonName})")
            updateUiStateIfChanged {
                it.copy(directAutoPlayMessage = context.getString(R.string.debrid_not_cached_trying_next), selectedSourceLine = null)
            }
            return resolveStreamForPlayback(next, tried, strictCinema = strictCinema)?.takeIf {
                !strictCinema || cinemaScopeCurrent()
            }?.also {
                if (playedFallbackSource == null) playedFallbackSource = next
                updateUiStateIfChanged { state ->
                    if (state.isDirectAutoPlayFlow) state.copy(directAutoPlayMessage = null)
                    else state.copy(showDirectAutoPlayOverlay = false, directAutoPlayMessage = null)
                }
            }
        }
        showDirectDebridPlaybackError(exhaustedMessage, refreshStreams = false)
        return null
    }

    /**
     * Picks the next eligible source across ALL addons keeping the same quality/resolution first
     * (Debrid Cached -> HTTP Direct -> Usenet -> P2P) before stepping down in quality.
     * Never selects uncached Debrid entries; returns null to return cleanly to the source list.
     */
    private fun nextCachedSourceAfter(stream: Stream, tried: Set<String>): Stream? {
        val streams = _uiState.value.allStreams.ifEmpty { _uiState.value.filteredStreams }
        val movie = contentType.equals("movie", ignoreCase = true)
        val knownTitle = contentName ?: title
        val currentCut = if (movie) stream.filmCutEvidence(knownTitle) else null
        val predicate: (Stream) -> Boolean = { candidate ->
            (currentCut == null || FilmCutFallbackPolicy.permits(currentCut, candidate.filmCutEvidence(knownTitle))) &&
                matchesSessionLanguage(candidate)
        }
        return SourceFailoverSelection.selectNextByQualityAndTier(
            streams = streams,
            currentStream = stream,
            triedKeys = tried,
            season = season,
            episode = episode,
            preferences = latestDebridStreamPreferences ?: com.nuvio.tv.domain.model.DebridStreamPreferences()
        ) { candidate ->
            predicate(candidate) &&
                !RecentFailedSourceCooldown.isCoolingDown(candidate.infoHash ?: candidate.url ?: candidate.name)
        } ?: SourceFailoverSelection.selectNextByQualityAndTier(
            streams = streams,
            currentStream = stream,
            triedKeys = tried,
            season = season,
            episode = episode,
            preferences = latestDebridStreamPreferences ?: com.nuvio.tv.domain.model.DebridStreamPreferences(),
            predicate = predicate
        )
    }

    private fun showDirectDebridPlaybackError(message: String, refreshStreams: Boolean) {
        directAutoPlayFlowEnabledForSession = false
        updateUiStateIfChanged {
            it.copy(
                isDirectAutoPlayFlow = false,
                showDirectAutoPlayOverlay = false,
                directAutoPlayMessage = null,
                selectedSourceLine = null,
                autoPlayStream = null,
                playbackErrorMessage = message
            )
        }
        if (refreshStreams) {
            loadStreams(forceRefresh = true)
        }
    }

    /**
     * Gets the selected stream for playback
     */
    private fun partySharedLinkPlayback(host: com.nuvio.tv.core.party.PartyMedia): StreamPlaybackInfo =
        StreamPlaybackInfo(
            url = host.sharedUrl,
            title = title,
            streamName = host.streamName ?: host.addonName ?: title,
            year = year,
            isExternal = false,
            isTorrent = false,
            infoHash = null,
            ytId = null,
            headers = null,
            contentId = contentId ?: videoId.substringBefore(":"),
            contentType = contentType,
            contentName = contentName ?: title,
            poster = poster,
            backdrop = backdrop,
            logo = logo,
            videoId = videoId,
            season = season,
            episode = episode,
            episodeTitle = episodeName,
            bingeGroup = null,
            profileId = playbackProfileId,
            languageChoice = languageChoice,
            filename = host.fingerprint.filename,
            videoHash = host.fingerprint.videoHash,
            videoSize = host.fingerprint.sizeBytes,
            contentLanguage = contentLanguage
        )

    fun getStreamForPlayback(
        stream: Stream,
        saveLastLink: Boolean = true,
        attachSidecar: Boolean = true,
        finishStreamLoad: Boolean = true
    ): StreamPlaybackInfo {
        if (finishStreamLoad) cancelStreamsLoad()
        val playbackInfo = StreamPlaybackInfo(
            url = stream.getStreamUrl(),
            title = _uiState.value.title,
            streamName = stream.name ?: stream.addonName,
            year = year,
            isExternal = stream.isExternal(),
            isTorrent = stream.isTorrent(),
            infoHash = stream.getEffectiveInfoHash(),
            ytId = stream.ytId,
            headers = stream.behaviorHints?.proxyHeaders?.request,
            contentId = contentId ?: videoId.substringBefore(":"),  // Use explicit contentId or extract from videoId
            contentType = contentType,
            contentName = contentName ?: title,
            poster = poster,
            backdrop = backdrop,
            logo = logo,
            videoId = videoId,
            season = season,
            episode = episode,
            episodeTitle = episodeName,
            bingeGroup = stream.behaviorHints?.bingeGroup,
            profileId = playbackProfileId,
            languageChoice = languageChoice,
            filename = stream.behaviorHints?.filename,
            videoHash = stream.behaviorHints?.videoHash,
            videoSize = stream.behaviorHints?.videoSize,
            // Already resolved by loadMetadataIfNeeded, including the per-episode
            // case; the route value is only a seed for it.
            runtimeMinutes = _uiState.value.runtime,
            addonName = stream.addonName,
            addonLogo = stream.addonLogo,
            streamDescription = stream.description,
            fileIdx = stream.getEffectiveFileIdx(),
            sources = stream.sources,
            contentLanguage = contentLanguage,
            launchStartedAtMs = TtffTrace.t0ElapsedMsOrNull(),
            audioDelayMs = stream.behaviorHints?.audioDelayMs,
            audioDelayLanguage = stream.behaviorHints?.audioDelayLanguage
        )
        if (attachSidecar) StreamSidecarSubtitles.set(playbackUrlFor(playbackInfo), stream.subtitles)

        val url = playbackInfo.url
        if (saveLastLink && !url.isNullOrBlank() && !playbackInfo.isExternal) {
            pendingCacheSaveJob = viewModelScope.launch {
                streamLinkCacheDataStore.save(
                    contentKey = streamCacheKey,
                    url = url,
                    streamName = playbackInfo.streamName,
                    headers = playbackInfo.headers,
                    filename = playbackInfo.filename,
                    videoHash = playbackInfo.videoHash,
                    videoSize = playbackInfo.videoSize,
                    infoHash = playbackInfo.infoHash,
                    fileIdx = playbackInfo.fileIdx,
                    bingeGroup = playbackInfo.bingeGroup,
                    contentLanguage = contentLanguage,
                    year = year,
                    audioDelayMs = playbackInfo.audioDelayMs,
                    audioDelayLanguage = playbackInfo.audioDelayLanguage,
                    addonName = playbackInfo.addonName,
                    addonLogo = playbackInfo.addonLogo,
                    streamDescription = playbackInfo.streamDescription
                )
            }
        }
        return playbackInfo
    }

    suspend fun awaitStreamLinkCacheSave() {
        pendingCacheSaveJob?.join()
    }

    private suspend fun persistBingeGroupForPlayback(playbackInfo: StreamPlaybackInfo) {
        val cid = playbackInfo.contentId?.takeIf { it.isNotBlank() } ?: return
        bingeGroupCacheDataStore.replace(cid, playbackInfo.bingeGroup, playbackInfo.filename, playbackInfo.infoHash)
    }

    fun persistBingeGroupForStream(pressed: Stream) {
        val cid = contentId?.takeIf { it.isNotBlank() } ?: return
        val stream = playedFallbackSource ?: pressed
        val bg = stream.behaviorHints?.bingeGroup
        val fn = stream.behaviorHints?.filename
        val ih = stream.infoHash
        viewModelScope.launch {
            bingeGroupCacheDataStore.replace(cid, bg, fn, ih)
        }
    }

    private fun bingeGroupNextFilename(lastFilename: String): String {
        val (lastSeason, lastEpisode) = FilenameEpisodeMatcher.extractSeasonEpisode(lastFilename)
            ?: return lastFilename
        return FilenameEpisodeMatcher.buildNextFilename(
            filename = lastFilename,
            currentSeason = lastSeason,
            currentEpisode = lastEpisode,
            nextSeason = season,
            nextEpisode = episode ?: 0
        ) ?: lastFilename
    }

    /**
     * The binge group's file for this episode: the same release by filename first, then by
     * infohash. Several add-ons can list the same file, so the matches are ranked rather than
     * taken in list order.
     */
    private fun bingeGroupFileMatch(
        streams: List<Stream>,
        bingeGroup: String,
        nextFilename: String?,
        infoHash: String?,
        debridPreferences: com.nuvio.tv.domain.model.DebridStreamPreferences?
    ): Stream? {
        val eligible = StreamAutoPlaySelector.languageEligible(streams, languageChoice, debridPreferences, languageContentName)
        val group = eligible.filter { !it.isExternal() && it.behaviorHints?.bingeGroup == bingeGroup }
        if (group.isEmpty()) {
            // A local plugin's group carries per-episode words, so it is matched by its identity tokens.
            val byFilename = nextFilename?.let { name ->
                StreamAutoPlaySelector.selectEarlyBingeGroupMatch(
                    eligible.filter { FilenameEpisodeMatcher.matches(it.behaviorHints?.filename, name) },
                    bingeGroup
                )
            }
            return byFilename ?: infoHash?.let { hash ->
                StreamAutoPlaySelector.selectEarlyBingeGroupMatch(
                    eligible.filter { it.infoHash?.equals(hash, ignoreCase = true) == true },
                    bingeGroup
                )
            }
        }
        val byFilename = if (nextFilename != null) {
            group.filter { FilenameEpisodeMatcher.matches(it.behaviorHints?.filename, nextFilename) }
        } else emptyList()
        val byInfoHash = if (byFilename.isEmpty() && infoHash != null) {
            group.filter { it.infoHash?.equals(infoHash, ignoreCase = true) == true }
        } else emptyList()
        val matches = byFilename.ifEmpty { byInfoHash }
        if (matches.isEmpty()) return null
        return StreamQualityRank.rank(matches, debridPreferences, languageChoice, languageContentName).firstOrNull()
    }

    override fun onCleared() {
        cancelCinemaFallbackQuestion()
        cancelFilmCutRequest()
        super.onCleared()
        copyPrePick.left()
        if (isTorrentStreamStarted && !externalPlaybackTracker.isOwningTorrentStream) {
            torrentService.stopStream()
            isTorrentStreamStarted = false
        }
        externalOverlayHideJob?.cancel()
        streamLoadScope?.cancel()
        streamLoadScope = null
        streamLoadJob = null
        sourceChipErrorDismissJob?.cancel()
    }

    /**
     * Get the resume position (in ms) for the given playback info.
     * Returns 0 if no progress is saved.
     */
    suspend fun getResumePositionMs(playbackInfo: StreamPlaybackInfo): Long {
        if (playbackInfo.filmCutRequestId != null) return 0L
        val contentId = playbackInfo.contentId ?: return 0L
        val progress = if (playbackInfo.season != null && playbackInfo.episode != null) {
            watchProgressRepository.getEpisodeProgress(
                contentId,
                playbackInfo.season,
                playbackInfo.episode,
                playbackInfo.profileId
            )
        } else {
            watchProgressRepository.getProgress(contentId, playbackInfo.profileId)
        }
        val wp = progress.first() ?: return 0L
        // Don't resume if completed
        if (wp.isCompleted()) return 0L
        return wp.position
    }

    /**
     * Launch external player via the centralized [ExternalPlaybackTracker].
     * Handles metadata, keep-alive service, Zidoo polling, and ActivityResult - all
     * independently of composable lifecycle.
     *
     * If "Forward subtitles to external player" is enabled, fetches subtitles in
     * preferred language before launching (with overlay feedback).
     */
    suspend fun launchExternalPlayer(
        playbackInfo: StreamPlaybackInfo,
        url: String,
        resumePositionMs: Long = 0L,
        startFromBeginning: Boolean = false,
        autoLaunch: Boolean = false,
        context: android.content.Context
    ) {
        if (playbackInfo.filmCutRequestId != null) return
        streamRepository.setLocalPluginSearchPaused(true)
        externalOverlayHideJob?.cancel()
        // Preserve the current message; blanking it made the card's Crossfade flash
        // empty before the subtitle/skip fetch set the next one.
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                externalPlayerOverlayVisible = true
            )
        }

        // Persist only the stream that actually launches. A missing group clears stale reuse state.
        persistBingeGroupForPlayback(playbackInfo)

        var playUrl = url
        if (playbackInfo.isTorrent || url.startsWith("torrent:")) {
            val torrentSettingsData = torrentSettings.settings.first()
            val statsHidden = torrentSettingsData.hideTorrentStats

            updateUiStateIfChanged {
                it.copy(
                    directAutoPlayMessage = context.getString(R.string.player_torrent_starting_engine),
                    directAutoPlayProgress = null
                )
            }
            
            val fileLimit = playbackInfo.videoSize ?: Long.MAX_VALUE
            val preloadTarget = minOf(5_242_880L, fileLimit)

            val preloadCompleted = kotlinx.coroutines.CompletableDeferred<Unit>()
            val statsJob = viewModelScope.launch {
                torrentService.state.collectLatest { torrentState ->
                    when (torrentState) {
                        is TorrentState.Idle -> { /* No-op */ }
                        is TorrentState.Connecting -> {
                            updateUiStateIfChanged {
                                it.copy(
                                    directAutoPlayMessage = context.getString(R.string.player_torrent_connecting_peers),
                                    directAutoPlayProgress = null
                                )
                            }
                        }
                        is TorrentState.Streaming -> {
                            val message = if (statsHidden) {
                                null
                            } else {
                                val speed = formatSpeed(context, torrentState.downloadSpeed)
                                val peerInfo = context.getString(R.string.player_torrent_peer_info, torrentState.seeds, torrentState.peers)
                                val mbLoaded = formatMB(context, torrentState.loadedBytes)
                                context.getString(R.string.player_torrent_loading_status, mbLoaded, peerInfo, speed)
                            }

                            val progress = (torrentState.deliveredBytes.toFloat() / preloadTarget).coerceIn(0f, 1f)

                            updateUiStateIfChanged {
                                it.copy(
                                    directAutoPlayMessage = message,
                                    directAutoPlayProgress = progress
                                )
                            }

                            if (torrentState.deliveredBytes >= preloadTarget) {
                                preloadCompleted.complete(Unit)
                            }
                        }
                        is TorrentState.Error -> {
                            preloadCompleted.completeExceptionally(Exception(torrentState.message))
                        }
                    }
                }
            }

            var call: okhttp3.Call? = null
            var fetchJob: kotlinx.coroutines.Job? = null
            var keepStreamForPlayer = false
            try {
                val trackers = playbackInfo.sources
                    ?.filter { it.startsWith("tracker:") }
                    ?.map { it.removePrefix("tracker:") }
                    ?: emptyList()
                val localUrl = torrentService.startStream(
                    infoHash = playbackInfo.infoHash ?: "",
                    fileIdx = playbackInfo.fileIdx,
                    filename = playbackInfo.filename,
                    trackers = trackers
                )
                playUrl = localUrl
                isTorrentStreamStarted = true

                val client = okhttp3.OkHttpClient.Builder()
                    .dns(com.nuvio.tv.core.network.IPv4FirstDns())
                    .socketFactory(com.nuvio.tv.core.network.NoDelaySocketFactory)
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val request = okhttp3.Request.Builder()
                    .url(localUrl)
                    .build()
                val activeCall = client.newCall(request)
                call = activeCall

                fetchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        activeCall.execute().use { response ->
                            if (response.isSuccessful) {
                                val byteStream = response.body?.byteStream()
                                val buffer = ByteArray(16384)
                                while (this@launch.isActive) {
                                    val read = byteStream?.read(buffer) ?: -1
                                    if (read == -1) break
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "Preload background HTTP request cancelled or failed: ${e.message}")
                    }
                }

                val preloaded = kotlinx.coroutines.withTimeoutOrNull(60_000L) {
                    preloadCompleted.await()
                    true
                } ?: false

                if (!preloaded) {
                    throw Exception(context.getString(R.string.torrent_error_start_timeout, 60))
                }
                keepStreamForPlayer = true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start torrent stream for external player", e)
                updateUiStateIfChanged {
                    it.copy(
                        showDirectAutoPlayOverlay = false,
                        externalPlayerOverlayVisible = false,
                        directAutoPlayMessage = null,
                        directAutoPlayProgress = null,
                        playbackErrorMessage = context.getString(
                            R.string.player_error_failed_start_torrent,
                            e.message ?: context.getString(R.string.error_unknown)
                        )
                    )
                }
                externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
                streamRepository.setLocalPluginSearchPaused(false)
                return
            } finally {
                call?.cancel()
                fetchJob?.cancel()
                statsJob.cancel()
                if (!keepStreamForPlayer && isTorrentStreamStarted) {
                    torrentService.stopStream()
                    isTorrentStreamStarted = false
                }
            }
        }

        externalPlayerLaunched = true
        // Block stopExternalPlayerTracking during subtitle fetch and player launch.
        // Will be set to real timestamp right before the player intent is sent.
        externalPlayerLaunchTimeMs = Long.MAX_VALUE

        val contentId = playbackInfo.contentId ?: videoId.substringBefore(":")
        val metadata = com.nuvio.tv.core.player.ExternalPlaybackMetadata(
            contentId = contentId,
            contentType = playbackInfo.contentType ?: "movie",
            contentName = playbackInfo.contentName ?: playbackInfo.title,
            poster = playbackInfo.poster,
            backdrop = playbackInfo.backdrop,
            logo = playbackInfo.logo,
            videoId = playbackInfo.videoId ?: contentId,
            season = playbackInfo.season,
            episode = playbackInfo.episode,
            episodeTitle = playbackInfo.episodeTitle,
            year = playbackInfo.year,
            profileId = playbackInfo.profileId
        )

        var launched = false
        try {
            val baseSettings = if (languageChoice.usesSessionTracks) {
                playerSettingsDataStore.playerSettingsForProfile(playbackProfileId).first()
            } else playerSettingsDataStore.playerSettings.first()
            val settings = languageChoice.playerSettings(baseSettings)
            if (languageChoice.usesSessionTracks) {
                android.widget.Toast.makeText(context, R.string.playback_language_external, android.widget.Toast.LENGTH_LONG).show()
            }
            val subtitleInputs = if (settings.externalPlayerForwardSubtitles) {
                fetchSubtitlesForExternalPlayer(metadata, playbackInfo, settings)
            } else {
                null
            }
            if (settings.externalPlayerSendSkipSegments) {
                updateUiStateIfChanged {
                    it.copy(
                        directAutoPlayMessage = if (settings.showPlayerLoadingStatus) {
                            context.getString(R.string.external_player_loading_skip_segments)
                        } else {
                            null
                        },
                        directAutoPlayProgress = null
                    )
                }
            }

            // Set timestamp right before actual launch so the 500ms guard
            // protects against spurious ON_RESUME after the player intent is sent.
            externalPlayerLaunchTimeMs = System.currentTimeMillis()

            if (languageChoice.usesSessionTracks && !languageScopeCurrent()) return
            launched = externalPlaybackTracker.launchPlayer(
                metadata = metadata,
                url = playUrl,
                title = metadata.buildPlayerTitle(),
                headers = playbackInfo.headers,
                resumePositionMs = resumePositionMs,
                startFromBeginning = startFromBeginning,
                subtitles = subtitleInputs,
                autoLaunch = autoLaunch,
                nextEpisodeSnapshot = playbackMetaVideos?.let { videos ->
                    externalPlaybackTracker.resolveNextEpisodeSnapshot(metadata, videos)
                },
                ownsTorrentStream = isTorrentStreamStarted,
                allowAutoNext = !languageChoice.usesSessionTracks,
                context = context
            )
            if (launched) rememberPlayedPlugin(playbackInfo.bingeGroup)
        } finally {
            if (!launched) abortExternalHandoff()
        }
    }

    private fun abortExternalHandoff() {
        if (externalPlaybackTracker.isOwningTorrentStream) return
        streamRepository.setLocalPluginSearchPaused(false)
        externalPlayerLaunched = false
        externalPlayerLaunchTimeMs = 0L
        if (isTorrentStreamStarted) {
            torrentService.stopStream()
            isTorrentStreamStarted = false
        }
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = false,
                externalPlayerOverlayVisible = false,
                directAutoPlayMessage = null,
                directAutoPlayProgress = null
            )
        }
    }

    /**
     * Fetch subtitles in preferred language for external player.
     * Shows "Loading subtitles..." on overlay during fetch.
     * Returns null on failure (player launches without subtitles).
     */
    private suspend fun fetchSubtitlesForExternalPlayer(
        metadata: com.nuvio.tv.core.player.ExternalPlaybackMetadata,
        playbackInfo: StreamPlaybackInfo,
        settings: PlayerSettings
    ): List<com.nuvio.tv.core.player.SubtitleInput>? {
        val preferred = settings.subtitleStyle.preferredLanguage.trim().lowercase()
        if (preferred == "none") return null

        val preferredLanguages = listOfNotNull(
            preferred,
            settings.subtitleStyle.secondaryPreferredLanguage?.trim()?.lowercase()
                ?.takeIf { it != "none" && it.isNotBlank() },
            settings.subtitleStyle.tertiaryPreferredLanguage?.trim()?.lowercase()
                ?.takeIf { it != "none" && it.isNotBlank() }
        ).distinct()

        if (preferredLanguages.isEmpty()) return null

        val showLoadingStatus = settings.showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(R.string.subtitle_loading_addon)
                } else {
                    null
                }
            )
        }

        return try {
            val addonSubtitles = subtitleRepository.getSubtitles(
                type = metadata.contentType,
                id = metadata.contentId,
                videoId = metadata.videoId,
                videoHash = playbackInfo.videoHash,
                videoSize = playbackInfo.videoSize,
                filename = playbackInfo.filename,
                onProgress = { completed, total, addonName ->
                    val msg = if (completed == 0) {
                        context.getString(R.string.player_loading_subtitles_from, total)
                    } else if (addonName != null) {
                        context.getString(R.string.player_loading_subtitles_addon, addonName, completed, total)
                    } else {
                        context.getString(R.string.player_loading_subtitles_progress, completed, total)
                    }
                    if (showLoadingStatus) {
                        updateUiStateIfChanged { it.copy(directAutoPlayMessage = msg) }
                    }
                }
            )
            val allSubtitles = (
                StreamSidecarSubtitles.forUrl(playbackUrlFor(playbackInfo).orEmpty()) + addonSubtitles
            ).distinctBy { "${it.id}|${it.url}" }

            // Filter to preferred languages only
            val filtered = allSubtitles.filter { subtitle ->
                preferredLanguages.any { lang ->
                    com.nuvio.tv.ui.screens.player.PlayerSubtitleUtils.matchesLanguageCode(
                        subtitle.lang, lang
                    )
                }
            }

            if (filtered.isEmpty()) {
                Log.d(TAG, "No subtitles found for preferred languages: $preferredLanguages")
                null
            } else {
                Log.d(TAG, "Found ${filtered.size} subtitles for external player, downloading to cache...")
                val inputs = filtered.map { subtitle ->
                    com.nuvio.tv.core.player.SubtitleInput(
                        url = subtitle.url,
                        name = "${subtitle.getDisplayLanguage()} - ${subtitle.addonName}",
                        lang = subtitle.lang
                    )
                }
                // Download subtitle files to local cache and convert to content:// URIs
                subtitleFileCache.cacheSubtitles(inputs)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch subtitles for external player", e)
            null
        }
    }

    /**
     * Save watch progress returned by an external player.
     * Called when the external player returns position/duration data via ActivityResult.
     *
     * Sends both scrobbleStart + scrobbleStop to Trakt so the playback session is properly
     * recorded (Trakt requires an active session before stop will persist progress).
     */
    fun saveExternalPlayerProgress(
        playbackInfo: StreamPlaybackInfo,
        positionMs: Long,
        durationMs: Long?
    ) {
        val contentId = playbackInfo.contentId ?: return
        val videoId = playbackInfo.videoId ?: contentId
        val effectiveDuration = durationMs ?: 0L

        viewModelScope.launch {
            val progress = WatchProgress(
                contentId = contentId,
                contentType = playbackInfo.contentType ?: "movie",
                name = playbackInfo.contentName ?: playbackInfo.title,
                poster = playbackInfo.poster,
                backdrop = playbackInfo.backdrop,
                logo = playbackInfo.logo,
                videoId = videoId,
                season = playbackInfo.season,
                episode = playbackInfo.episode,
                episodeTitle = playbackInfo.episodeTitle,
                position = positionMs,
                duration = effectiveDuration,
                lastWatched = System.currentTimeMillis()
            )
            Log.d(TAG, "Saving external player progress: pos=${positionMs}ms, dur=${effectiveDuration}ms, " +
                "content=$contentId, video=$videoId")
            watchProgressRepository.saveProgress(progress, playbackInfo.profileId)

            val progressPercent = if (effectiveDuration > 0L) {
                (positionMs.toFloat() / effectiveDuration.toFloat() * 100f).coerceIn(0f, 100f)
            } else {
                0f
            }
            if (progressPercent > 0f) {
                val scrobbleItem = buildScrobbleItem(playbackInfo)
                if (scrobbleItem != null) {
                    trackingScrobbleCoordinator.scrobble(
                        TrackingScrobbleAction.START,
                        TrackingScrobbleEvent(scrobbleItem, 0.0)
                    )
                    trackingScrobbleCoordinator.scrobble(
                        TrackingScrobbleAction.STOP,
                        TrackingScrobbleEvent(scrobbleItem, progressPercent.toDouble())
                    )
                }
            }
        }
    }

    private fun buildScrobbleItem(playbackInfo: StreamPlaybackInfo): TrackingMediaReference? {
        val rawContentId = playbackInfo.contentId ?: return null
        val reference = buildTrackingMediaReference(
            contentType = playbackInfo.contentType ?: "movie",
            parentMetaId = rawContentId,
            videoId = playbackInfo.videoId,
            title = playbackInfo.contentName ?: playbackInfo.title,
            releaseInfo = playbackInfo.year,
            seasonNumber = playbackInfo.season,
            episodeNumber = playbackInfo.episode,
            episodeTitle = playbackInfo.episodeTitle
        )
        return reference.takeIf { media ->
            media.hasResolvableIdentity &&
                (media.kind == TrackingMediaKind.MOVIE ||
                    media.kind == TrackingMediaKind.ANIME ||
                    media.episode != null)
        }
    }

}

internal fun withComputedBadges(
    groups: List<AddonStreams>,
    computed: Map<String, List<StreamBadge>>,
    keyOf: (Stream) -> String
): List<AddonStreams> {
    var changed = false
    val updated = groups.map { group ->
        var groupChanged = false
        val streams = group.streams.map { stream ->
            val badges = computed[keyOf(stream)]
            if (badges != null && badges != stream.badges) {
                groupChanged = true
                stream.copy(badges = badges)
            } else {
                stream
            }
        }
        if (groupChanged) {
            changed = true
            group.copy(streams = streams)
        } else {
            group
        }
    }
    return if (changed) updated else groups
}

private fun Stream.badgeMergeKey(): String {
    serverTarget?.let { target -> return "$addonName|${target.key()}" }
    infoHash?.lowercase()?.let { hash -> return "$addonName|$hash:${fileIdx ?: ""}" }
    // Use the playable URL as primary key - but for streams without a playable URL
    // (e.g. statistic/informational entries that only have externalUrl), fall back
    // to name+title+description to avoid all such streams collapsing to one key.
    val playableUrl = url ?: clientResolve?.let { resolve ->
        resolve.stream?.raw?.filename ?: resolve.infoHash
    }
    if (playableUrl != null) {
        val nameSuffix = name?.takeIf { it.isNotBlank() }?.let { "|$it" } ?: ""
        return "$addonName|$playableUrl$nameSuffix"
    }
    return "$addonName|${name}:${title}:${description?.hashCode() ?: 0}"
}

data class StreamPlaybackInfo(
    val url: String?,
    val title: String,
    val streamName: String,
    val year: String?,
    val isExternal: Boolean,
    val isTorrent: Boolean,
    val infoHash: String?,
    val ytId: String?,
    val headers: Map<String, String>?,
    // Watch progress metadata
    val contentId: String?,
    val contentType: String?,
    val contentName: String?,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val videoId: String?,
    val season: Int?,
    val episode: Int?,
    val episodeTitle: String?,
    val bingeGroup: String?,
    val profileId: Int,
    val filename: String? = null,
    val videoHash: String? = null,
    val videoSize: Long? = null,
    val runtimeMinutes: Int? = null,
    val addonName: String? = null,
    val addonLogo: String? = null,
    val streamDescription: String? = null,
    val fileIdx: Int? = null,
    val sources: List<String>? = null,
    val contentLanguage: String? = null,
    // Time to first frame: SystemClock.elapsedRealtime() at the press that started this
    // launch (title press for auto-select, stream selection for manual).
    val launchStartedAtMs: Long? = null,
    val audioDelayMs: Int? = null,
    val audioDelayLanguage: String? = null,
    val isServerStream: Boolean = false,
    val languageChoice: PlaybackLanguageChoice = PlaybackLanguageChoice.DEFAULT,
    val filmCutRequestId: String? = null,
    val cinemaRequestId: String? = null
)

private fun playbackUrlFor(playbackInfo: StreamPlaybackInfo): String? =
    playbackInfo.url?.takeIf { it.isNotBlank() }
        ?: if (playbackInfo.isTorrent) playbackInfo.infoHash?.let { "torrent://$it" } else null

private fun Stream.isReadyForDebridPreparation(): Boolean =
    getStreamUrl() == null &&
        (isDirectDebrid() || (needsLocalDebridResolve() && debridCacheStatus?.state == StreamDebridCacheState.CACHED))

private fun formatSpeed(context: android.content.Context, bytesPerSec: Long): String {
    return when {
        bytesPerSec >= 1_048_576 -> context.getString(R.string.unit_speed_mb_s, String.format("%.1f", bytesPerSec / 1_048_576.0))
        bytesPerSec >= 1_024 -> context.getString(R.string.unit_speed_kb_s, String.format("%.0f", bytesPerSec / 1_024.0))
        else -> context.getString(R.string.unit_speed_b_s, bytesPerSec)
    }
}

private fun formatMB(context: android.content.Context, bytes: Long): String =
    context.getString(R.string.unit_size_mb, String.format("%.1f", bytes / 1_048_576.0))
