package com.nuvio.tv.ui.screens.player

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.debrid.DirectDebridPlayableResult
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.player.AutoPlaySelection
import com.nuvio.tv.core.player.PlayerSessionTracker
import com.nuvio.tv.core.player.StreamAutoPlaySelector
import com.nuvio.tv.core.stream.StreamListHandOver
import com.nuvio.tv.core.stream.StreamPrefetchCache
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.data.local.toTrackPreference
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.scraperIdFromPluginBingeGroup
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Hard ceiling for next-episode stream search to prevent hanging forever. */
private const val NEXT_EPISODE_HARD_TIMEOUT_MS = 120_000L
private const val CLOUD_LIBRARY_AUTO_NEXT_TIMEOUT_MS = 65_000L

private const val SOURCE_BADGE_PUBLISH_INTERVAL_NS = 300_000_000L

/** Badges the source list only while the sources panel is open; republishes at most every 300 ms. */
internal fun PlayerRuntimeController.scheduleSourceBadgeApplication() {
    val state = _uiState.value
    if (!state.showSourcesPanel) return
    if (sourceBadgeJob?.isActive == true) return
    if (state.sourceAvailableAddons.all { it in sourceBadgedAddonNames }) return

    sourceBadgeJob = scope.launch(Dispatchers.Default) {
        while (true) {
            val newAddons = _uiState.value.sourceAvailableAddons
                .filterTo(HashSet()) { it !in sourceBadgedAddonNames }
            if (newAddons.isEmpty()) break
            val allNewStreams = _uiState.value.sourceAllStreams.filter { it.addonName in newAddons }
            if (allNewStreams.isEmpty() || !streamBadgePresentation.hasActiveFilters()) {
                sourceBadgedAddonNames = sourceBadgedAddonNames + newAddons
                continue
            }
            val badgedByKey = HashMap<String, Stream>()
            var lastPublishNs = System.nanoTime()
            for (chunk in allNewStreams.chunked(5)) {
                ensureActive()
                val chunkGroup = AddonStreams(addonName = "", addonLogo = null, streams = chunk)
                val badgedChunk = streamBadgePresentation.apply(listOf(chunkGroup))
                    .firstOrNull()?.streams ?: chunk
                badgedChunk.forEachIndexed { index, badged ->
                    val original = chunk.getOrNull(index) ?: return@forEachIndexed
                    if (badged !== original) badgedByKey[original.sourceBadgeMergeKey()] = badged
                }
                if (badgedByKey.isNotEmpty() && System.nanoTime() - lastPublishNs >= SOURCE_BADGE_PUBLISH_INTERVAL_NS) {
                    publishSourceBadges(newAddons, badgedByKey)
                    badgedByKey.clear()
                    lastPublishNs = System.nanoTime()
                }
            }
            ensureActive()
            publishSourceBadges(newAddons, badgedByKey)
            sourceBadgedAddonNames = sourceBadgedAddonNames + newAddons
        }
    }
}

private fun PlayerRuntimeController.publishSourceBadges(
    addons: Set<String>,
    badgedByKey: Map<String, Stream>
) {
    if (badgedByKey.isEmpty()) return
    _uiState.update { current ->
        val updatedAll = current.sourceAllStreams.map { s ->
            if (s.addonName in addons) badgedByKey[s.sourceBadgeMergeKey()] ?: s else s
        }
        val selectedAddon = current.sourceSelectedAddonFilter
        val fullFiltered = updatedAll.filterByAddon(selectedAddon)
        sourceFilterFullList = fullFiltered
        val pageEnd = current.sourceFilteredStreams.size.coerceAtMost(fullFiltered.size)
            .coerceAtLeast(SOURCE_FILTER_PAGE_SIZE.coerceAtMost(fullFiltered.size))
        current.copy(
            sourceAllStreams = updatedAll,
            sourceFilteredStreams = if (pageEnd >= fullFiltered.size) fullFiltered
                else fullFiltered.subList(0, pageEnd)
        )
    }
}

/**
 * Schedules badge matching for episode streams in the background.
 */
internal fun PlayerRuntimeController.scheduleEpisodeBadgeApplication() {
    episodeBadgeJob?.cancel()
    episodeBadgeJob = scope.launch(kotlinx.coroutines.Dispatchers.Default) {
        val streams = _uiState.value.episodeAllStreams
        if (streams.isEmpty()) return@launch
        val group = com.nuvio.tv.domain.model.AddonStreams(addonName = "", addonLogo = null, streams = streams)
        val badged = streamBadgePresentation.apply(listOf(group))
        val badgedStreams = badged.flatMap { it.streams }
        if (badgedStreams == streams) return@launch
        _uiState.update { current ->
            val selectedAddon = current.episodeSelectedAddonFilter
            current.copy(
                episodeAllStreams = badgedStreams,
                episodeFilteredStreams = if (selectedAddon == null) badgedStreams else badgedStreams.filter { it.addonName == selectedAddon }
            )
        }
    }
}

private fun Stream.sourceBadgeMergeKey(): String {
    infoHash?.lowercase()?.let { return "$addonName|$it:${fileIdx ?: ""}" }
    val playableUrl = url ?: clientResolve?.let { resolve ->
        resolve.stream?.raw?.filename ?: resolve.infoHash
    }
    if (playableUrl != null) return "$addonName|$playableUrl"
    return "$addonName|${name}:${title}:${description?.hashCode() ?: 0}"
}

internal fun PlayerRuntimeController.showEpisodesPanel() {
    _uiState.update {
        it.copy(
            showEpisodesPanel = true,
            showControls = true,
            showAudioOverlay = false,
            showSubtitleOverlay = false,
            showSubtitleStylePanel = false,
            showSubtitleTimingDialog = false,
            showSpeedDialog = false,
            showMoreDialog = false
        )
    }

    val desiredSeason = currentSeason ?: _uiState.value.episodesSelectedSeason
    if (_uiState.value.episodesAll.isNotEmpty() && desiredSeason != null) {
        selectEpisodesSeason(desiredSeason)
    } else {
        loadEpisodesIfNeeded()
    }
}

private fun Stream.isReadyForDebridPreparation(): Boolean =
    getStreamUrl().isNullOrBlank() &&
        (isDirectDebrid() || (needsLocalDebridResolve() && debridCacheStatus?.state == StreamDebridCacheState.CACHED))

internal fun PlayerRuntimeController.showSourcesPanel() {
    if (hasRestrictedFilmCut) return
    _uiState.update {
        it.copy(
            showSourcesPanel = true,
            showControls = true,
            showAudioOverlay = false,
            showSubtitleOverlay = false,
            showSubtitleStylePanel = false,
            showSubtitleTimingDialog = false,
            showSpeedDialog = false,
            showMoreDialog = false,
            showEpisodesPanel = false,
            showEpisodeStreams = false
        )
    }
    loadSourceStreams(forceRefresh = false)
    scheduleSourceBadgeApplication()
}

internal fun PlayerRuntimeController.buildSourceRequestKey(type: String, videoId: String, season: Int?, episode: Int?): String {
    return "$type|$videoId|${season ?: -1}|${episode ?: -1}"
}

internal data class SourceStreamsRequest(
    val type: String,
    val videoId: String,
    val season: Int?,
    val episode: Int?
)

internal fun PlayerRuntimeController.currentSourceStreamsRequest(): SourceStreamsRequest? {
    val type = contentType
    val season = currentSeason
    val episode = currentEpisode
    return if (type != null && type in listOf("series", "tv") && season != null && episode != null) {
        val vid = currentVideoId ?: contentId ?: return null
        SourceStreamsRequest(type = type, videoId = vid, season = season, episode = episode)
    } else {
        val vid = contentId ?: return null
        SourceStreamsRequest(type = type ?: "movie", videoId = vid, season = null, episode = null)
    }
}

internal fun PlayerRuntimeController.currentSourceRequestKey(): String? =
    currentSourceStreamsRequest()?.let { request ->
        buildSourceRequestKey(
            type = request.type,
            videoId = request.videoId,
            season = request.season,
            episode = request.episode
        )
    }

/** Drops the source list of the previous episode so nothing can fail over into it. */
internal fun PlayerRuntimeController.clearSourceStreams() {
    finishSourceFailover()
    debridResolveJob?.cancel()
    debridResolveJob = null
    errorRetryJob?.cancel()
    errorRetryJob = null
    sourceSwitchStartPositionMs = null
    deadSourceStreamUrls.clear()
    sourceStreamsScope?.cancel()
    sourceStreamsScope = null
    sourceStreamsJob = null
    sourceBadgeJob?.cancel()
    sourceBadgeJob = null
    sourceStreamsCacheRequestKey = null
    sourceStreamsFetchCompleted = false
    sourceStreamsFromMemory = false
    sourceCopyListEarly = false
    sourceBadgedAddonNames = emptySet()
    sourceFilterFullList = emptyList()
    sourceThumbnailCopyStreams = emptyList()
    _uiState.update {
        it.copy(
            isLoadingSourceStreams = false,
            sourceStreamsError = null,
            deadSourceStreamUrls = emptySet(),
            pendingSeekPosition = null,
            sourceAllStreams = emptyList(),
            sourceSelectedAddonFilter = null,
            sourceFilteredStreams = emptyList(),
            sourceAvailableAddons = emptyList(),
            sourceChips = emptyList()
        )
    }
}

/**
 * Fills the source list in the background once playback has settled in. A failover or the sources panel loads it
 * straight away through [loadSourceStreams].
 */
internal fun PlayerRuntimeController.prefetchSourceStreamsWhenSettled() {
    if (hasRestrictedFilmCut) return
    sourcePrefetchJob?.cancel()
    sourcePrefetchJob = scope.launch {
        PlayerSessionTracker.settled.first { it }
        if (_uiState.value.sourceAllStreams.isEmpty() || sourceStreamsCacheRequestKey != currentSourceRequestKey()) {
            loadSourceStreams(forceRefresh = false, background = true)
        }
    }
}

/**
 * [background] is the fill behind a playing film: it leaves local plugin searches paused, so they wait for the sources
 * panel or a failover instead of running against playback.
 */
internal fun PlayerRuntimeController.loadSourceStreams(forceRefresh: Boolean, background: Boolean = false) {
    if (!background) streamRepository.setLocalPluginSearchPaused(false)
    val request = currentSourceStreamsRequest() ?: return
    val type = request.type
    val vid = request.videoId
    val seasonArg = request.season
    val episodeArg = request.episode

    val requestKey = buildSourceRequestKey(type = type, videoId = vid, season = seasonArg, episode = episodeArg)
    val state = _uiState.value
    val hasCachedPayload = state.sourceAllStreams.isNotEmpty() || state.sourceStreamsError != null

    // Fully completed cache hit — nothing to do
    if (!forceRefresh && requestKey == sourceStreamsCacheRequestKey && hasCachedPayload && sourceStreamsFetchCompleted) {
        return
    }
    // Already loading the same request — don't restart
    if (!forceRefresh && state.isLoadingSourceStreams && requestKey == sourceStreamsCacheRequestKey) {
        return
    }

    val targetChanged = requestKey != sourceStreamsCacheRequestKey
    val isResume = !forceRefresh && !targetChanged && requestKey == sourceStreamsCacheRequestKey && hasCachedPayload && !sourceStreamsFetchCompleted
    // The stream screen's list of a moment ago is taken over instead of searching every source again.
    val handedOver = if (forceRefresh || hasCinemaRoute) null else StreamListHandOver.shared.take(
        StreamPrefetchCache.keyOf(type, vid, seasonArg, episodeArg), SystemClock.elapsedRealtime()
    )
    val partial = handedOver?.takeIf { it.partial }
    val handedStreams = handedOver?.takeIf { !it.partial }?.streams
    sourceStreamsFromMemory = handedStreams != null
    sourceCopyListEarly = false
    sourceStreamsScope?.cancel()
    sourceStreamsJob = null
    val newScope = kotlinx.coroutines.CoroutineScope(scope.coroutineContext + kotlinx.coroutines.SupervisorJob())
    sourceStreamsScope = newScope
    sourceChipErrorDismissJob?.cancel()
    sourceStreamsJob = newScope.launch {
        sourceStreamsCacheRequestKey = requestKey
        sourceStreamsFetchCompleted = false
        if (forceRefresh || targetChanged) {
            sourceBadgeJob?.cancel()
            sourceBadgeJob = null
            sourceBadgedAddonNames = emptySet()
            sourceThumbnailCopyStreams = emptyList()
        }
        _uiState.update {
            it.copy(
                isLoadingSourceStreams = true,
                sourceStreamsError = null,
                sourceAllStreams = if (forceRefresh || targetChanged) emptyList() else it.sourceAllStreams,
                sourceSelectedAddonFilter = if (forceRefresh || targetChanged) null else it.sourceSelectedAddonFilter,
                sourceFilteredStreams = if (forceRefresh || targetChanged) emptyList() else it.sourceFilteredStreams,
                sourceAvailableAddons = if (forceRefresh || targetChanged) emptyList() else it.sourceAvailableAddons,
                sourceChips = if (forceRefresh || targetChanged) emptyList() else it.sourceChips
            )
        }

        val reused = handedStreams ?: if (forceRefresh || hasCinemaRoute || partial != null) null
            else StreamPrefetchCache.completedForPlayer(streamRepository,type,vid,seasonArg,episodeArg)
        sourceStreamsFromMemory = reused != null
        val installedAddons = streamAddonsFor(vid)
        val installedAddonOrder = installedAddons.map { it.displayName }
        val installedAddonNames = installedAddonOrder.toSet()
        val preferredServerNames = serverStreams.preferredSourceNames(type, vid)
        var debridPreparationLaunched = false

        // On resume, skip chip reset — keep existing chip statuses
        if (!isResume) {
            updateSourceChipsForFetchStart(type, vid, installedAddons)
        }

        if (reused != null) {
            Log.i(PlayerRuntimeController.TAG, "SOURCE_LIST reused the stream screen's list " +
                "(${if (handedOver != null) "handed over" else "prefetched"}) groups=${reused.size} " +
                "streams=${reused.sumOf { it.streams.size }}")
        }
        if (partial != null) {
            Log.i(PlayerRuntimeController.TAG, "SOURCE_LIST shows the stream screen's list from before the automatic pick " +
                "(handed over, partial) groups=${partial.streams.size} streams=${partial.streams.sumOf { it.streams.size }}, " +
                "the rest loads")
        }
        val live = if (reused != null) {
            flowOf<NetworkResult<List<AddonStreams>>>(NetworkResult.Loading, NetworkResult.Success(reused))
        } else {
            streamRepository.getStreamsFromAllAddons(
                type = type,
                videoId = vid,
                season = seasonArg,
                episode = episodeArg,
                forceRefresh = forceRefresh || hasCinemaRoute,
                priorityBingeGroup = currentStreamBingeGroup.takeUnless { hasCinemaRoute }
            )
        }
        val results = if (partial == null) live else kotlinx.coroutines.flow.flow<NetworkResult<List<AddonStreams>>> {
            emit(NetworkResult.Success(partial.streams))
            live.collect { r ->
                emit(if (r is NetworkResult.Success) NetworkResult.Success(StreamListHandOver.withHanded(partial.streams, r.data)) else r)
            }
        }
        results.collect { result ->
            when (result) {
                is NetworkResult.Success -> {
                    val addonStreams = StreamAutoPlaySelector.orderAddonStreams(result.data, installedAddonOrder, preferredServerNames)
                    val allStreams = addonStreams.flatMap { it.streams }
                    val availableAddons = addonStreams.map { it.addonName }
                    val copyStreams = addonStreams.flatMap { it.thumbnailCopyStreams }
                    sourceThumbnailCopyStreams = if (isResume && sourceThumbnailCopyStreams.isNotEmpty()) {
                        mergeSourceStreams(sourceThumbnailCopyStreams, copyStreams)
                    } else {
                        copyStreams
                    }
                    _uiState.update {
                        // On resume, merge fresh results with any previously cached streams
                        val mergedAllStreams = if (isResume && it.sourceAllStreams.isNotEmpty()) {
                            mergeSourceStreams(it.sourceAllStreams, allStreams)
                        } else {
                            allStreams
                        }
                        // Preserve badges already computed by prior badge jobs
                        val existingBadged = it.sourceAllStreams
                            .filter { s -> s.badges.isNotEmpty() }
                            .associateBy { s -> s.sourceBadgeMergeKey() }
                        val badgePreserved = if (existingBadged.isEmpty()) {
                            mergedAllStreams
                        } else {
                            mergedAllStreams.map { s ->
                                val existing = existingBadged[s.sourceBadgeMergeKey()]
                                if (existing != null && s.badges.isEmpty()) s.copy(badges = existing.badges) else s
                            }
                        }
                        val mergedAvailableAddons = if (isResume && it.sourceAvailableAddons.isNotEmpty()) {
                            (it.sourceAvailableAddons + availableAddons).distinct()
                        } else {
                            availableAddons
                        }
                        val selectedAddon = it.sourceSelectedAddonFilter
                        val filteredStreams = if (selectedAddon == null) {
                            badgePreserved
                        } else {
                            badgePreserved.filter { stream -> stream.addonName == selectedAddon }
                        }
                        sourceFilterFullList = filteredStreams
                        val paginatedStreams = if (filteredStreams.size > SOURCE_FILTER_PAGE_SIZE) {
                            filteredStreams.subList(0, SOURCE_FILTER_PAGE_SIZE)
                        } else {
                            filteredStreams
                        }
                        it.copy(
                            isLoadingSourceStreams = true,
                            sourceAllStreams = badgePreserved,
                            sourceFilteredStreams = paginatedStreams,
                            sourceAvailableAddons = mergedAvailableAddons,
                            sourceChips = mergeSourceChipStatuses(
                                existing = it.sourceChips,
                                succeededNames = addonStreams.map { group -> group.addonName }
                            ),
                            sourceStreamsError = null
                        )
                    }
                    // A background fill leaves plugin searches paused, so the search stays open: thumbnails take the list
                    // once the add-ons and servers have answered.
                    if (partial != null || (background &&
                            streamRepository.sourcesAnsweredExceptPlugins(type, vid, seasonArg, episodeArg))) {
                        sourceCopyListEarly = true
                    }
                    launchSourceDebridPreparationIfNeeded(
                        launched = debridPreparationLaunched,
                        streams = allStreams,
                        season = seasonArg,
                        episode = episodeArg,
                        installedAddonNames = installedAddonNames,
                    ) { debridPreparationLaunched = true }
                    scheduleSourceBadgeApplication()
                }

                is NetworkResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isLoadingSourceStreams = false,
                            sourceStreamsError = result.message
                        )
                    }
                }

                NetworkResult.Loading -> {
                    _uiState.update { it.copy(isLoadingSourceStreams = true) }
                }
            }
        }
        sourceStreamsFetchCompleted = true
        _uiState.update { it.copy(isLoadingSourceStreams = false) }
        markRemainingSourceChipsAsError()
    }
    if (handedOver != null) {
        sourceStreamsJob?.invokeOnCompletion { cause ->
            if (cause != null) StreamListHandOver.shared.giveBack(handedOver)
        }
    }
}

/**
 * Merge fresh stream results with previously cached streams.
 * Newer entries for the same stream (matched by addon + url/infoHash) replace older ones.
 */
private fun mergeSourceStreams(cached: List<Stream>, fresh: List<Stream>): List<Stream> {
    val merged = LinkedHashMap<String, Stream>()
    cached.forEach { stream -> merged[stream.mergeKey()] = stream }
    fresh.forEach { stream -> merged[stream.mergeKey()] = stream }
    return merged.values.toList()
}

private fun Stream.mergeKey(): String =
    infoHash?.lowercase()?.let { hash -> "$addonName|$hash:${fileIdx ?: ""}" }
        ?: "$addonName|${getStreamUrl() ?: externalUrl ?: ytId ?: "${name}:${title}"}"

private fun PlayerRuntimeController.launchSourceDebridPreparationIfNeeded(
    launched: Boolean,
    streams: List<Stream>,
    season: Int?,
    episode: Int?,
    installedAddonNames: Set<String>,
    markLaunched: () -> Unit
) {
    if (hasCinemaRoute || launched || streams.none { it.isReadyForDebridPreparation() }) {
        return
    }
    markLaunched()
    // Off the main thread, like the stream screen: each prepared link rewrites the stream list.
    scope.launch(kotlinx.coroutines.Dispatchers.Default) {
        val playerSettings = effectivePlayerSettings()
        directDebridStreamPreparer.prepare(
            streams = streams,
            season = season,
            episode = episode,
            playerSettings = playerSettings,
            installedAddonNames = installedAddonNames,
            languageChoice = languageChoice,
            contentName = contentName ?: title
        ) { original, prepared ->
            replacePreparedSourceStream(original, prepared)
        }
    }
}

private fun PlayerRuntimeController.replacePreparedSourceStream(
    original: Stream,
    prepared: Stream
) {
    _uiState.update { state ->
        val updatedStreams = replacePreparedFlatStreams(
            streams = state.sourceAllStreams,
            original = original,
            prepared = prepared
        )
        if (updatedStreams == state.sourceAllStreams) {
            state
        } else {
            val selectedAddon = state.sourceSelectedAddonFilter
            val fullFiltered = updatedStreams.filterByAddon(selectedAddon)
            sourceFilterFullList = fullFiltered
            val pageEnd = state.sourceFilteredStreams.size.coerceAtMost(fullFiltered.size)
                .coerceAtLeast(SOURCE_FILTER_PAGE_SIZE.coerceAtMost(fullFiltered.size))
            state.copy(
                sourceAllStreams = updatedStreams,
                sourceFilteredStreams = if (pageEnd >= fullFiltered.size) fullFiltered
                    else fullFiltered.subList(0, pageEnd)
            )
        }
    }
}

internal fun PlayerRuntimeController.dismissSourcesPanel() {
    sourceStreamsScope?.cancel()
    sourceStreamsScope = null
    sourceStreamsJob = null
    sourceChipErrorDismissJob?.cancel()
    streamRepository.setLocalPluginSearchPaused(true)
    _uiState.update {
        it.copy(
            showSourcesPanel = false,
            isLoadingSourceStreams = false
        )
    }
    scheduleHideControls()
}

internal fun PlayerRuntimeController.filterSourceStreamsByAddon(addonName: String?) {
    val allStreams = _uiState.value.sourceAllStreams
    val fullFiltered = if (addonName == null) {
        allStreams
    } else {
        allStreams.filter { it.addonName == addonName }
    }
    sourceFilterFullList = fullFiltered
    val paginatedStreams = if (fullFiltered.size > SOURCE_FILTER_PAGE_SIZE) {
        fullFiltered.subList(0, SOURCE_FILTER_PAGE_SIZE)
    } else {
        fullFiltered
    }
    _uiState.update {
        it.copy(
            sourceSelectedAddonFilter = addonName,
            sourceFilteredStreams = paginatedStreams
        )
    }
}

internal fun PlayerRuntimeController.expandSourceFilteredStreamsIfNeeded() {
    val current = _uiState.value.sourceFilteredStreams
    val full = sourceFilterFullList
    if (current.size >= full.size) return
    val nextEnd = (current.size + SOURCE_FILTER_PAGE_SIZE).coerceAtMost(full.size)
    _uiState.update {
        it.copy(sourceFilteredStreams = full.subList(0, nextEnd))
    }
}

private const val SOURCE_FILTER_PAGE_SIZE = 100

private suspend fun PlayerRuntimeController.updateSourceChipsForFetchStart(
    type: String,
    videoId: String,
    installedAddons: List<com.nuvio.tv.domain.model.Addon>
) {
    val addonNames = installedAddons
        .filter { it.supportsStreamResourceForChip(type, videoId) }
        .map { it.displayName }

    val pluginNames = try {
        if (!serverStreams.isNativeRequest(videoId) && pluginManager.pluginsEnabled.first()) {
            val mediaType = when (type.lowercase()) {
                "series", "tv", "show" -> "tv"
                else -> type.lowercase()
            }
            val groupByRepository = pluginManager.groupStreamsByRepository.first()
            val scrapers = pluginManager.enabledScrapers.first()
                .filter { it.supportsType(mediaType) }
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

    val ordered = (serverSourceNames(type, videoId) + addonNames + pluginNames).distinct()
    _uiState.update {
        it.copy(
            sourceChips = ordered.map { name -> SourceChipItem(name, SourceChipStatus.LOADING) }
        )
    }
}

private fun PlayerRuntimeController.mergeSourceChipStatuses(
    existing: List<SourceChipItem>,
    succeededNames: List<String>
): List<SourceChipItem> {
    if (succeededNames.isEmpty()) return existing
    if (existing.isEmpty()) {
        return succeededNames.distinct().map { SourceChipItem(it, SourceChipStatus.SUCCESS) }
    }

    val successSet = succeededNames.toSet()
    val updated = existing.map { chip ->
        if (chip.name in successSet) chip.copy(status = SourceChipStatus.SUCCESS) else chip
    }.toMutableList()

    val known = updated.map { it.name }.toSet()
    succeededNames.forEach { name ->
        if (name !in known) updated += SourceChipItem(name, SourceChipStatus.SUCCESS)
    }
    return updated
}

private fun PlayerRuntimeController.markRemainingSourceChipsAsError() {
    var markedAnyError = false
    _uiState.update { state ->
        if (!state.sourceChips.any { it.status == SourceChipStatus.LOADING }) return@update state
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
    if (!markedAnyError) return

    sourceChipErrorDismissJob?.cancel()
    sourceChipErrorDismissJob = scope.launch {
        delay(1600L)
        _uiState.update { state ->
            state.copy(
                sourceChips = state.sourceChips.filterNot { it.status == SourceChipStatus.ERROR }
            )
        }
    }
}

private suspend fun PlayerRuntimeController.updateEpisodeSourceChipsForFetchStart(
    type: String,
    videoId: String,
    installedAddons: List<com.nuvio.tv.domain.model.Addon>
) {
    val addonNames = installedAddons
        .filter { it.supportsStreamResourceForChip(type, videoId) }
        .map { it.displayName }

    val pluginNames = try {
        if (!serverStreams.isNativeRequest(videoId) && pluginManager.pluginsEnabled.first()) {
            val mediaType = when (type.lowercase()) {
                "series", "tv", "show" -> "tv"
                else -> type.lowercase()
            }
            val groupByRepository = pluginManager.groupStreamsByRepository.first()
            val scrapers = pluginManager.enabledScrapers.first()
                .filter { it.supportsType(mediaType) }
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

    val ordered = buildList {
        addAll(serverSourceNames(type, videoId))
        addAll(addonNames)
        addAll(pluginNames)
    }.distinct()
    _uiState.update {
        it.copy(
            episodeSourceChips = ordered.map { name -> SourceChipItem(name, SourceChipStatus.LOADING) }
        )
    }
}

private fun PlayerRuntimeController.markRemainingEpisodeSourceChipsAsError() {
    var markedAnyError = false
    _uiState.update { state ->
        if (!state.episodeSourceChips.any { it.status == SourceChipStatus.LOADING }) return@update state
        markedAnyError = true
        state.copy(
            episodeSourceChips = state.episodeSourceChips.map { chip ->
                if (chip.status == SourceChipStatus.LOADING) {
                    chip.copy(status = SourceChipStatus.ERROR)
                } else {
                    chip
                }
            }
        )
    }
    if (!markedAnyError) return

    scope.launch {
        delay(1600L)
        _uiState.update { state ->
            state.copy(
                episodeSourceChips = state.episodeSourceChips.filterNot { it.status == SourceChipStatus.ERROR }
            )
        }
    }
}

private fun com.nuvio.tv.domain.model.Addon.supportsStreamResourceForChip(type: String, videoId: String): Boolean {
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

// The launch stream's filename belongs to that stream only, so a newly selected stream without a
// filename hint falls back to its own url rather than inheriting it.
internal fun streamFilenameFromUrl(url: String): String? =
    url.substringBefore('?').substringAfterLast('/', "")
        .takeIf { it.isNotBlank() && it.contains('.') }

private fun PlayerRuntimeController.applySelectedStreamState(
    stream: Stream,
    url: String,
    headers: Map<String, String>
) {
    val playbackRequest = PlayerMediaSourceFactory.normalizePlaybackRequest(url, headers)
    currentStreamUrl = playbackRequest.url
    SlowStartServer.noteStream(playbackRequest.url, stream.name, stream.description, stream.addonName)
    currentHeaders = playbackRequest.headers
    currentFilename = stream.behaviorHints?.filename ?: streamFilenameFromUrl(playbackRequest.url)
    currentStreamResponseHeaders = stream.behaviorHints?.proxyHeaders?.response.orEmpty()
    currentStreamMimeType = PlayerMediaSourceFactory.inferMimeType(
        url = playbackRequest.url,
        filename = currentFilename,
        responseHeaders = currentStreamResponseHeaders
    )
    // A source switch mints a new debrid link for the same file, and without a file index a
    // multi-file torrent could hand one file's bytes to another, so that case keys on the url.
    val fileIdx = stream.getEffectiveFileIdx()
    currentStreamCacheKey = stream.getEffectiveInfoHash()?.lowercase()?.takeIf { fileIdx != null }?.let { hash ->
        "$hash:$fileIdx"
    }
    parsingErrorProbeAttempted = false
    applyStreamMetadata(stream)
}

/**
 * Apply stream metadata that is common to both HTTP and torrent paths.
 * Ensures binge-group, addon info, and video hints are always set regardless
 * of stream type — critical for next-episode binge matching.
 */
internal fun PlayerRuntimeController.recordDistinctPluginPlay(
    bingeGroup: String?,
    playbackIdentity: String
) {
    val group = bingeGroup?.trim().orEmpty()
    if (scraperIdFromPluginBingeGroup(group) == null) return
    val identity = playbackIdentity.trim().ifEmpty { "$contentId|${currentSeason}|${currentEpisode}" }
    val key = "$group|$identity"
    if (key == recordedPluginPlayIdentity) return
    recordedPluginPlayIdentity = key
    pluginManager.recordPluginProviderPlay(group)
}

private fun PlayerRuntimeController.applyStreamMetadata(stream: Stream) {
    currentStreamBingeGroup = stream.behaviorHints?.bingeGroup
    applyStreamAudioDelay(stream.behaviorHints?.audioDelayMs, stream.behaviorHints?.audioDelayLanguage)
    currentVideoHash = stream.behaviorHints?.videoHash
    currentVideoSize = stream.behaviorHints?.videoSize
    currentEpisodeAutoPlayed = false
    streamSubtitles = stream.subtitles
    currentAddonName = stream.addonName
    currentAddonLogo = stream.addonLogo
    currentStreamDescription = stream.description
    currentVideoCodec = null
    currentVideoWidth = null
    currentVideoHeight = null
    currentVideoBitrate = null
    persistBingeGroup(stream.behaviorHints?.bingeGroup, stream.behaviorHints?.filename, stream.infoHash)
}

// Persist binge group per content so subsequent episode plays
// (from CW, Details, or next-episode) can reuse the same source group.
private fun PlayerRuntimeController.persistBingeGroup(bingeGroup: String?, filename: String? = null, infoHash: String? = null) {
    if (!allowsSharedTimeline) return
    val cid = contentId
    if (cid != null) {
        scope.launch(kotlinx.coroutines.NonCancellable) {
            bingeGroupCacheDataStore.replace(cid, bingeGroup, filename, infoHash)
        }
    }
}

/**
 * Moves the stream metadata onto the release an addon redirected playback to.
 *
 * Some addons fail over by redirecting the player to the next stream they listed, and the player
 * follows that silently, so without this the stream info, the filename hints and the saved link
 * keep describing the stream that never opened. The target is looked up
 * only among streams already in memory: a search started here would compete with playback.
 */
internal fun PlayerRuntimeController.handleStreamRedirect(requestedUrl: String, resolvedUrl: String) {
    if (hasRestrictedFilmCut) return
    scope.launch {
        if (requestedUrl != currentStreamUrl) return@launch
        val addonName = currentAddonName
        val target = findRedirectTargetStream(_uiState.value.sourceAllStreams, addonName, requestedUrl, resolvedUrl)
            ?: currentSourceStreamsRequest()?.let { request ->
                streamRepository.getCachedStreamsFromAllAddons(
                    type = request.type,
                    videoId = request.videoId,
                    season = request.season,
                    episode = request.episode
                )?.let { cached ->
                    findRedirectTargetStream(cached.flatMap { it.streams }, addonName, requestedUrl, resolvedUrl)
                }
            }
        if (target == null) {
            Log.d(PlayerRuntimeController.TAG, "Stream redirect matched no listed stream")
            return@launch
        }
        // The lookup suspends, so the user may have switched streams meanwhile.
        if (requestedUrl != currentStreamUrl) return@launch
        Log.i(
            PlayerRuntimeController.TAG,
            "Stream redirected to another listed release, now showing ${target.name ?: target.addonName}"
        )
        currentFilename = target.behaviorHints?.filename
        currentVideoHash = target.behaviorHints?.videoHash
        currentVideoSize = target.behaviorHints?.videoSize
        currentStreamBingeGroup = target.behaviorHints?.bingeGroup
        currentAddonName = target.addonName
        currentAddonLogo = target.addonLogo
        currentStreamDescription = target.description
        persistBingeGroup(currentStreamBingeGroup)
        _uiState.update {
            it.copy(
                currentStreamName = target.name ?: target.addonName,
                currentStreamAddonName = target.addonName,
                currentStreamDescription = target.description
            )
        }
        // The saved link points at the release that played, so a resume goes straight to it.
        val targetRequest = PlayerMediaSourceFactory.normalizePlaybackRequest(
            target.getStreamUrl() ?: resolvedUrl,
            currentHeaders
        )
        persistSelectedStreamForReuse(stream = target, url = targetRequest.url, headers = targetRequest.headers)
    }
}

private fun PlayerRuntimeController.persistSelectedStreamForReuse(
    stream: Stream,
    url: String,
    headers: Map<String, String>
) {
    if (!streamReuseLastLinkEnabled || stream.serverTarget != null) return

    val key = streamCacheKey ?: return
    val streamName = (stream.name?.takeIf { it.isNotBlank() } ?: stream.addonName)?.takeIf { it.isNotBlank() }
        ?: title

    scope.launch {
        streamLinkCacheDataStore.save(
            contentKey = key,
            url = url,
            streamName = streamName,
            headers = headers,
            filename = currentFilename,
            videoHash = currentVideoHash,
            videoSize = currentVideoSize,
            infoHash = stream.getEffectiveInfoHash(),
            fileIdx = stream.getEffectiveFileIdx(),
            bingeGroup = stream.behaviorHints?.bingeGroup,
            contentLanguage = contentLanguage,
            year = year,
            audioDelayMs = stream.behaviorHints?.audioDelayMs,
            audioDelayLanguage = stream.behaviorHints?.audioDelayLanguage,
            addonName = stream.addonName,
            addonLogo = stream.addonLogo,
            streamDescription = stream.description
        )
    }
}

private fun PlayerRuntimeController.persistTorrentStreamForReuse(stream: Stream) {
    if (!streamReuseLastLinkEnabled) return

    val key = streamCacheKey ?: return
    val infoHash = stream.getEffectiveInfoHash() ?: return
    val streamName = (stream.name?.takeIf { it.isNotBlank() } ?: stream.addonName)?.takeIf { it.isNotBlank() }
        ?: title

    scope.launch {
        streamLinkCacheDataStore.save(
            contentKey = key,
            url = "",
            streamName = streamName,
            headers = emptyMap(),
            filename = stream.behaviorHints?.filename,
            videoHash = stream.behaviorHints?.videoHash,
            videoSize = stream.behaviorHints?.videoSize,
            infoHash = infoHash,
            fileIdx = stream.getEffectiveFileIdx(),
            sources = stream.sources,
            bingeGroup = stream.behaviorHints?.bingeGroup,
            contentLanguage = contentLanguage,
            year = year,
            audioDelayMs = stream.behaviorHints?.audioDelayMs,
            audioDelayLanguage = stream.behaviorHints?.audioDelayLanguage,
            addonName = stream.addonName,
            addonLogo = stream.addonLogo,
            streamDescription = stream.description
        )
    }
}

private fun PlayerRuntimeController.openExternalStreamInBrowser(
    stream: Stream,
    fromEpisodePanel: Boolean
): Boolean {
    if (!stream.isExternal()) return false

    val externalUrl = stream.getStreamUrl()
    if (externalUrl.isNullOrBlank()) {
        _uiState.update {
            if (fromEpisodePanel) {
                it.copy(episodeStreamsError = context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_external_url))
            } else {
                it.copy(sourceStreamsError = context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_external_url))
            }
        }
        return true
    }

    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(externalUrl))
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    runCatching {
        context.startActivity(browserIntent)
    }.onSuccess {
        _uiState.update {
            if (fromEpisodePanel) {
                it.copy(
                    showEpisodesPanel = false,
                    showEpisodeStreams = false,
                    isLoadingEpisodeStreams = false,
                    episodeStreamsError = null
                )
            } else {
                it.copy(
                    showSourcesPanel = false,
                    isLoadingSourceStreams = false,
                    sourceStreamsError = null
                )
            }
        }
    }.onFailure { error ->
        _uiState.update {
            if (fromEpisodePanel) {
                it.copy(episodeStreamsError = error.message ?: context.getString(com.nuvio.tv.R.string.player_stream_error_open_external_link_failed))
            } else {
                it.copy(sourceStreamsError = error.message ?: context.getString(com.nuvio.tv.R.string.player_stream_error_open_external_link_failed))
            }
        }
    }

    return true
}

internal fun PlayerRuntimeController.captureSourceSwitchPosition(carriedPositionMs: Long? = null): Long? {
    // Never resume a real episode at the playhead of a provider notice.
    if (placeholderRejectedForCurrentStream) return carriedPositionMs ?: sourceSwitchStartPositionMs
    val playingPosition = currentPlaybackPositionMs()?.takeIf { hasPresentedPlayback || it > 0L }
    return SourceFailoverSelection.startPositionMs(
        explicitSeekMs = _uiState.value.pendingSeekPosition,
        playingPositionMs = playingPosition,
        carriedPositionMs = carriedPositionMs ?: sourceSwitchStartPositionMs,
        durationMs = currentPlaybackDurationMs()
    )
}

internal suspend fun PlayerRuntimeController.prepareSourceForFailover(stream: Stream): Stream? {
    return when {
        !stream.getStreamUrl().isNullOrBlank() -> stream
        stream.serverTarget != null -> prepareServerStream(stream, quiet = true)
        stream.isDirectDebrid() -> resolveDirectDebridStreamIfNeeded(stream, currentSeason, currentEpisode).stream
        else -> null
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun PlayerRuntimeController.switchToSourceStream(
    stream: Stream,
    /** Dead-source failover rather than the user's pick; keeps an autoplayed episode marked as autoplayed. */
    automatic: Boolean = false,
    carriedPositionMs: Long? = null,
    prepared: Boolean = false,
    cinemaApproved: Boolean = false
) {
    if (hasRestrictedFilmCut || !playbackProfileCurrent()) return
    if (automatic && (!matchesSessionLanguage(stream) || (hasCinemaRoute && (!cinemaApproved ||
            !sourceSelectedAutomatically || isInBackground || !com.nuvio.tv.core.player.cinemaRuntimeReady(stream, currentSeason, currentEpisode))))) return
    if (!automatic && !prepared) {
        if (hasCinemaRoute) {
            cancelCinemaEpisodeLoad()
            cinemaRuntimeOrigin.invalidate()
        }
        sourceSelectedAutomatically = false
        finishSourceFailover()
        errorRetryJob?.cancel()
        errorRetryJob = null
        serverDeadAnswerRetried.clear()
    }
    debridResolveJob?.cancel()
    debridResolveJob = null
    sourceStreamsScope?.cancel()
    sourceStreamsScope = null
    sourceStreamsJob = null
    streamRepository.setLocalPluginSearchPaused(true)
    if (openExternalStreamInBrowser(stream = stream, fromEpisodePanel = false)) return

    val startPosition = captureSourceSwitchPosition(carriedPositionMs)
    val needsResolution = stream.youTubeIdToResolve() != null ||
        (stream.getStreamUrl().isNullOrBlank() && (stream.serverTarget != null || stream.isDirectDebrid() || stream.isTorrent()))
    if (needsResolution && !prepared) {
        val requestKey = currentSourceRequestKey()
        val originalUrl = currentStreamUrl
        _uiState.update { it.copy(isLoadingSourceStreams = true, sourceStreamsError = null) }
        debridResolveJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val (resolved, failure) = when {
                stream.youTubeIdToResolve() != null ->
                    resolveYouTubeStream(stream) to com.nuvio.tv.R.string.youtube_resolution_failed
                stream.serverTarget != null -> prepareServerStream(stream, quiet = automatic) to null
                else -> resolveDirectDebridStreamIfNeeded(stream, currentSeason, currentEpisode).let { it.stream to it.failureRes }
            }
            val preparationContext = kotlinx.coroutines.currentCoroutineContext()
            if (!preparationContext.isActive || requestKey != currentSourceRequestKey() ||
                !playbackProfileCurrent() || originalUrl != currentStreamUrl
            ) {
                resolved?.takeIf { it.serverTarget != null }?.getStreamUrl()
                    ?.takeUnless { it == currentStreamUrl }?.let { serverPlayback.stop(it) }
                preparationContext.ensureActive()
                return@launch
            }
            debridResolveJob = null
            val resolvedAddress = SourceFailoverSelection.addressKey(resolved?.getStreamUrl())
            if (automatic && (resolvedAddress == null ||
                    deadSourceStreamUrls.any { SourceFailoverSelection.addressKey(it) == resolvedAddress })
            ) {
                resolved?.takeIf { it.serverTarget != null }?.getStreamUrl()
                    ?.takeUnless { it == currentStreamUrl }?.let { serverPlayback.stop(it) }
                _uiState.update { it.copy(isLoadingSourceStreams = false) }
                val message = context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_url)
                if (!advanceToNextLiveSource(message, allowAfterFirstFrame = hasPresentedPlayback)) {
                    surfaceSourceFailoverError(message)
                }
                return@launch
            }
            when {
                resolved != null && !resolved.getStreamUrl().isNullOrBlank() ->
                    switchToSourceStream(resolved, automatic, startPosition, prepared = true)
                resolved != null && resolved.isTorrent() && !automatic ->
                    switchToTorrentSourceStream(resolved, captureSourceSwitchPosition(startPosition))
                else -> _uiState.update {
                    it.copy(
                        isLoadingSourceStreams = false,
                        sourceStreamsError = if (failure != null) context.getString(failure) else if (stream.serverTarget != null) null
                            else context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_url)
                    )
                }
            }
        }
        debridResolveJob?.start()
        return
    }

    val url = stream.getStreamUrl()?.takeIf(String::isNotBlank)
    if (url == null) {
        _uiState.update { it.copy(sourceStreamsError = context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_url)) }
        return
    }

    // Stop any active torrent before switching to HTTP stream
    stopTorrentStream()

    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null

    flushPlaybackSnapshotForSwitchOrExit()

    val newHeaders = PlayerMediaSourceFactory.sanitizeHeaders(
        stream.behaviorHints?.proxyHeaders?.request
    )

    resetLoadingOverlayForNewStream()
    releasePlayer(flushPlaybackState = false)

    val carriedStartMs = SourceFailoverSelection.startPositionMs(
        explicitSeekMs = null,
        playingPositionMs = null,
        carriedPositionMs = startPosition,
        durationMs = stream.durationMs
    )
    sourceSwitchStartPositionMs = carriedStartMs
    if (carriedStartMs != null) {
        savedProgressDeferred?.cancel()
        savedProgressDeferred = null
        pendingResumeProgress = null
    }

    val wasAutoPlayed = currentEpisodeAutoPlayed
    applySelectedStreamState(
        stream = stream,
        url = url,
        headers = newHeaders
    )
    currentEpisodeAutoPlayed = automatic && wasAutoPlayed
    val playbackUrl = currentStreamUrl
    val playbackHeaders = currentHeaders
    persistSelectedStreamForReuse(stream = stream, url = playbackUrl, headers = playbackHeaders)

    // Reset stream-state error flags for the new stream.
    hasRetriedCurrentStreamAfter416 = false
    resetErrorRetryState()
    hasRetriedCurrentStreamAfterUnexpectedNpe = false
    hasRetriedCurrentStreamAfterMediaPeriodHolderCrash = false
    hasRetriedAfterMimeOverrideClear = false
    serverAudioChosenByUser = false
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    lastSavedPosition = 0L
    _exoPlayer?.stop()
    resetLoadingOverlayForNewStream()

    _uiState.update {
        it.clearFrameRateDetection().copy(
            isBuffering = true,
            error = null,
            pendingSeekPosition = null,
            currentStreamName = stream.name ?: stream.addonName,
            currentStreamUrl = playbackUrl,
            currentStreamInfoHash = stream.getEffectiveInfoHash(),
            currentStreamFileIdx = stream.getEffectiveFileIdx(),
            currentStreamAddonName = stream.addonName,
            currentStreamDescription = stream.description,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            selectedAudioTrackIndex = -1,
            selectedSubtitleTrackIndex = -1,
            chapters = emptyList(),
            showChaptersPanel = false,
            showSourcesPanel = false,
            isLoadingSourceStreams = false,
            sourceStreamsError = null,
            isTorrentStream = false
        )
    }
    // Refresh the filename for the NEW stream before anything derives state
    // from it (the AFR cache key below, createMediaSource's filename, media
    // session metadata), so a source switch does not carry the previous
    // stream's filename forward. Same pattern as the initial-play and
    // torrent-switch paths.
    currentFilename = stream.behaviorHints?.filename ?: streamFilenameFromUrl(playbackUrl)
    clearChapterSkipState()
    recomputeMergedSkipIntervals()
    showStreamSourceIndicator(stream)
    resetPostPlayOverlayState(clearEpisode = false)

    initializePlayer(playbackUrl, playbackHeaders, startPositionMs = carriedStartMs)
    if (playbackUrl.isNotEmpty()) {
        recordDistinctPluginPlay(
            bingeGroup = stream.behaviorHints?.bingeGroup,
            playbackIdentity = stream.getEffectiveInfoHash() ?: playbackUrl
        )
    }

    if (carriedStartMs == null) loadSavedProgressFor(currentSeason, currentEpisode)
}

internal fun PlayerRuntimeController.dismissEpisodesPanel() {
    cancelCinemaEpisodeLoad()
    episodeStreamsScope?.cancel()
    episodeStreamsScope = null
    episodeStreamsJob = null
    streamRepository.setLocalPluginSearchPaused(true)
    _uiState.update {
        it.copy(
            showEpisodesPanel = false,
            showEpisodeStreams = false,
            isLoadingEpisodeStreams = false
        )
    }
    scheduleHideControls()
}

internal fun PlayerRuntimeController.selectEpisodesSeason(season: Int) {
    val all = _uiState.value.episodesAll
    if (all.isEmpty()) return

    val seasons = _uiState.value.episodesAvailableSeasons
    if (seasons.isNotEmpty() && season !in seasons) return

    val episodesForSeason = all
        .filter { (it.season ?: -1) == season }
        .sortedWith(compareBy<Video> { it.episode ?: Int.MAX_VALUE }.thenBy { it.title })

    _uiState.update {
        it.copy(
            episodesSelectedSeason = season,
            episodes = episodesForSeason
        )
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun PlayerRuntimeController.switchToTorrentSourceStream(
    stream: Stream,
    startPositionMs: Long?
) {
    val infoHash = stream.getEffectiveInfoHash() ?: return
    sourceStreamsScope?.cancel()
    sourceStreamsScope = null
    sourceStreamsJob = null
    stopTorrentStream()
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    flushPlaybackSnapshotForSwitchOrExit()
    resetLoadingOverlayForNewStream()
    releasePlayer(flushPlaybackState = false)
    sourceSwitchStartPositionMs = startPositionMs
    if (startPositionMs != null) pendingResumeProgress = null
    hasRetriedCurrentStreamAfter416 = false
    errorRetryCount = 0
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    lastSavedPosition = 0L
    _uiState.update {
        it.clearFrameRateDetection().copy(
            isBuffering = true,
            error = null,
            pendingSeekPosition = startPositionMs,
            currentStreamName = stream.name ?: stream.addonName,
            currentStreamUrl = "",
            currentStreamInfoHash = stream.getEffectiveInfoHash(),
            currentStreamFileIdx = stream.getEffectiveFileIdx(),
            currentStreamAddonName = stream.addonName,
            currentStreamDescription = stream.description,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            selectedAudioTrackIndex = -1,
            selectedSubtitleTrackIndex = -1,
            chapters = emptyList(),
            showChaptersPanel = false,
            showSourcesPanel = false,
            isLoadingSourceStreams = false,
            sourceStreamsError = null,
            isTorrentStream = true
        )
    }
    clearChapterSkipState()
    recomputeMergedSkipIntervals()
    applyStreamMetadata(stream)
    currentFilename = stream.behaviorHints?.filename
    showStreamSourceIndicator(stream)
    resetPostPlayOverlayState(clearEpisode = false)
    launchTorrentSourceStream(stream, infoHash, loadSavedProgress = startPositionMs == null)
    persistTorrentStreamForReuse(stream)
}

private fun PlayerRuntimeController.switchToTorrentEpisodeStream(
    stream: Stream,
    forcedTargetVideo: Video?,
    isAutoPlay: Boolean
) {
    val infoHash = stream.getEffectiveInfoHash() ?: return
    sourceSelectedAutomatically = isAutoPlay
    consecutiveAutoPlayCount = nextConsecutiveAutoPlayCount(
        currentCount = consecutiveAutoPlayCount,
        isAutoPlay = isAutoPlay
    )
    stopTorrentStream()
    switchToEpisodeStreamCommon(stream, forcedTargetVideo, showSourceIndicator = !isAutoPlay)
    launchTorrentSourceStream(stream, infoHash, loadSavedProgress = true)
    persistTorrentStreamForReuse(stream)
}

internal fun PlayerRuntimeController.loadEpisodesIfNeeded() {
    val type = contentType
    val id = contentId
    if (type.isNullOrBlank() || id.isNullOrBlank()) return
    if (type !in listOf("series", "tv")) return
    if (_uiState.value.episodesAll.isNotEmpty() || _uiState.value.isLoadingEpisodes) return

    scope.launch {
        _uiState.update { it.copy(isLoadingEpisodes = true, episodesError = null) }

        when (
            val result = metaRepository.getMetaFromAllAddons(type = type, id = id)
                .first { it !is NetworkResult.Loading }
        ) {
            is NetworkResult.Success -> {
                val allEpisodes = result.data.videos
                    .sortedWith(
                        compareBy<Video> { it.season ?: Int.MAX_VALUE }
                            .thenBy { it.episode ?: Int.MAX_VALUE }
                            .thenBy { it.title }
                    )

                applyMetaDetails(result.data)

                val seasons = allEpisodes
                    .mapNotNull { it.season }
                    .distinct()
                    .sorted()

                val preferredSeason = when {
                    currentSeason != null && seasons.contains(currentSeason) -> currentSeason
                    initialSeason != null && seasons.contains(initialSeason) -> initialSeason
                    else -> seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull() ?: 1
                }

                val selectedSeason = preferredSeason ?: 1
                val episodesForSeason = allEpisodes
                    .filter { (it.season ?: -1) == selectedSeason }
                    .sortedWith(compareBy<Video> { it.episode ?: Int.MAX_VALUE }.thenBy { it.title })

                _uiState.update {
                    it.copy(
                        isLoadingEpisodes = false,
                        episodesAll = allEpisodes,
                        episodesAvailableSeasons = seasons,
                        episodesSelectedSeason = selectedSeason,
                        episodes = episodesForSeason,
                        episodesError = null
                    )
                }
            }

            is NetworkResult.Error -> {
                _uiState.update { it.copy(isLoadingEpisodes = false, episodesError = result.message) }
            }

            NetworkResult.Loading -> {
            }
        }
    }
}

internal fun PlayerRuntimeController.loadStreamsForEpisode(video: Video) {
    loadStreamsForEpisode(video = video, forceRefresh = false, manualSelection = false)
}

internal fun PlayerRuntimeController.buildEpisodeRequestKey(type: String, video: Video): String {
    return "$type|${video.id}|${video.season ?: -1}|${video.episode ?: -1}"
}

internal fun PlayerRuntimeController.loadStreamsForEpisode(video: Video, forceRefresh: Boolean) {
    loadStreamsForEpisode(video, forceRefresh, manualSelection = true)
}

internal fun PlayerRuntimeController.loadStreamsForEpisode(
    video: Video,
    forceRefresh: Boolean,
    manualSelection: Boolean,
    cinemaUnattended: Boolean = false
) {
    streamRepository.setLocalPluginSearchPaused(false)
    val type = contentType
    if (type.isNullOrBlank()) {
        _uiState.update { it.copy(episodeStreamsError = context.getString(com.nuvio.tv.R.string.player_stream_error_missing_content_type)) }
        return
    }

    val requestKey = buildEpisodeRequestKey(type = type, video = video)
    episodeStreamsScope?.cancel()
    episodeStreamsScope = null
    episodeStreamsJob = null
    val newScope = kotlinx.coroutines.CoroutineScope(scope.coroutineContext + kotlinx.coroutines.SupervisorJob())
    episodeStreamsScope = newScope
    episodeStreamsActiveRequestKey = requestKey
    episodeStreamsActiveManualSelection = manualSelection
    episodeStreamsAdvanceSignal = CompletableDeferred<Unit>()
    episodeStreamsJob = newScope.launch {
        fun currentRequest() = episodeStreamsScope === newScope && isActive && feedbackOwnerCurrent() &&
            episodeStreamsActiveRequestKey == requestKey
        if (!currentRequest()) return@launch
        val playerSettings = when {
            manualSelection -> null
            hasObservedPlayerSettings -> currentPlayerSettingsForReport
            else -> effectivePlayerSettings()
        }
        val autoPlaySettings = playerSettings?.takeIf { if (hasCinemaRoute) cinemaGrant != null && sourceSelectedAutomatically else it.streamAutoPlayMode != StreamAutoPlayMode.MANUAL }
        val state = _uiState.value
        if (!currentRequest()) return@launch
        val hasCachedPayload = PlayerNextEpisodeRules.reusableEpisodePayload(
            state.episodeAllStreams.isNotEmpty(), state.episodeStreamsError, state.isLoadingEpisodeStreams)
        if (!forceRefresh && requestKey == episodeStreamsCacheRequestKey && hasCachedPayload) {
            if (autoPlaySettings != null) {
                val selectedStream = selectEpisodeAutoPlayStream(
                    video = video,
                    settings = autoPlaySettings,
                    streams = state.episodeAllStreams,
                    cinemaUnattended = cinemaUnattended
                )
                if (!currentRequest()) return@launch
                if (selectedStream != null) {
                    switchToEpisodeStream(
                        stream = selectedStream,
                        forcedTargetVideo = video,
                        isAutoPlay = true,
                        cinemaApproved = hasCinemaRoute
                    )
                    return@launch
                }
            }
            _uiState.update {
                it.copy(
                    postPlayMode = if (hasCinemaRoute) null else it.postPlayMode,
                    showEpisodesPanel = if (hasCinemaRoute) true else it.showEpisodesPanel,
                    showControls = if (hasCinemaRoute) true else it.showControls,
                    showEpisodeStreams = true,
                    isLoadingEpisodeStreams = false,
                    episodeStreamsForVideoId = video.id,
                    episodeStreamsSeason = video.season,
                    episodeStreamsEpisode = video.episode,
                    episodeStreamsTitle = video.title
                )
            }
            return@launch
        }

        val targetChanged = requestKey != episodeStreamsCacheRequestKey
        episodeStreamsCacheRequestKey = requestKey
        val previousAddonFilter = _uiState.value.episodeSelectedAddonFilter
        _uiState.update {
            it.copy(
                showEpisodeStreams = autoPlaySettings == null,
                isLoadingEpisodeStreams = true,
                episodeStreamsError = null,
                episodeAllStreams = if (forceRefresh || targetChanged) emptyList() else it.episodeAllStreams,
                episodeSelectedAddonFilter = if (forceRefresh || targetChanged) null else it.episodeSelectedAddonFilter,
                episodeFilteredStreams = if (forceRefresh || targetChanged) emptyList() else it.episodeFilteredStreams,
                episodeAvailableAddons = if (forceRefresh || targetChanged) emptyList() else it.episodeAvailableAddons,
                episodeSourceChips = if (forceRefresh || targetChanged) emptyList() else it.episodeSourceChips,
                episodeStreamsForVideoId = video.id,
                episodeStreamsSeason = video.season,
                episodeStreamsEpisode = video.episode,
                episodeStreamsTitle = video.title
            )
        }

        val installedAddons = streamAddonsFor(video.id)
        val installedAddonOrder = installedAddons.map { it.displayName }
        val installedAddonNames = installedAddonOrder.toSet()
        val preferredServerNames = serverStreams.preferredSourceNames(type, video.id)
        var debridPreparationLaunched = false

        // The episode list and the fallback picker search every source. Plugin-only
        // continuation stays on automatic next-episode playback and prefetch.
        if (!currentRequest()) return@launch
        updateEpisodeSourceChipsForFetchStart(
            type,
            video.id,
            installedAddons
        )

        suspend fun collectEpisodeSources() {
        streamRepository.getStreamsFromAllAddons(
            type = type,
            videoId = video.id,
            season = video.season,
            episode = video.episode,
            forceRefresh = forceRefresh || hasCinemaRoute,
            priorityBingeGroup = currentStreamBingeGroup.takeUnless { hasCinemaRoute }
        ).catch { failure ->
            if (failure is CancellationException || failure !is Exception) throw failure
            emit(NetworkResult.Error(context.getString(com.nuvio.tv.R.string.stream_error_fetch_failed)))
        }.collect { result ->
            if (!currentRequest()) return@collect
            when (result) {
                is NetworkResult.Success -> {
                    val addonStreams = StreamAutoPlaySelector.orderAddonStreams(result.data, installedAddonOrder, preferredServerNames)
                    val allStreams = addonStreams.flatMap { it.streams }
                    val availableAddons = addonStreams.map { it.addonName }
                    val currentFilter = _uiState.value.episodeSelectedAddonFilter
                    val filteredStreams = if (currentFilter == null) {
                        allStreams
                    } else {
                        allStreams.filter { it.addonName == currentFilter }
                    }
                    _uiState.update {
                        it.copy(
                            isLoadingEpisodeStreams = false,
                            episodeAllStreams = allStreams,
                            episodeFilteredStreams = filteredStreams,
                            episodeAvailableAddons = availableAddons,
                            episodeSourceChips = mergeSourceChipStatuses(
                                existing = it.episodeSourceChips,
                                succeededNames = addonStreams.map { group -> group.addonName }
                            ),
                            episodeStreamsError = null
                        )
                    }
                    launchEpisodeDebridPreparationIfNeeded(
                        launched = debridPreparationLaunched,
                        streams = allStreams,
                        season = video.season,
                        episode = video.episode,
                        installedAddonNames = installedAddonNames,
                    ) { debridPreparationLaunched = true }
                    scheduleEpisodeBadgeApplication()
                }

                is NetworkResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isLoadingEpisodeStreams = false,
                            episodeStreamsError = result.message
                        )
                    }
                }

                NetworkResult.Loading -> {
                    _uiState.update { it.copy(isLoadingEpisodeStreams = true) }
                }
            }
        }
        }
        if (hasCinemaRoute) {
            if (withTimeoutOrNull(NEXT_EPISODE_HARD_TIMEOUT_MS) { collectEpisodeSources(); true } != true) {
                markRemainingEpisodeSourceChipsAsError()
                _uiState.update { it.copy(postPlayMode = null, isLoadingEpisodeStreams = false,
                    showEpisodesPanel = true, showEpisodeStreams = true, showControls = true) }
                return@launch
            }
        } else collectEpisodeSources()
        if (!currentRequest()) return@launch
        _uiState.update { it.copy(isLoadingEpisodeStreams = false) }
        markRemainingEpisodeSourceChipsAsError()
        if (autoPlaySettings != null) {
            val selectedStream = selectEpisodeAutoPlayStream(
                video = video,
                settings = autoPlaySettings,
                streams = _uiState.value.episodeAllStreams,
                cinemaUnattended = cinemaUnattended
            )
            if (!currentRequest()) return@launch
            if (selectedStream != null) {
                switchToEpisodeStream(
                    stream = selectedStream,
                    forcedTargetVideo = video,
                    isAutoPlay = true,
                    cinemaApproved = hasCinemaRoute
                )
            } else {
                _uiState.update {
                    it.copy(
                        postPlayMode = if (hasCinemaRoute) null else it.postPlayMode,
                        showEpisodesPanel = if (hasCinemaRoute) true else it.showEpisodesPanel,
                        showControls = if (hasCinemaRoute) true else it.showControls,
                        showEpisodeStreams = true,
                        isLoadingEpisodeStreams = false
                    )
                }
            }
        } else if (hasCinemaRoute) {
            _uiState.update { it.copy(postPlayMode = null, isLoadingEpisodeStreams = false,
                showEpisodesPanel = true, showControls = true, showEpisodeStreams = true) }
        }
    }
}

private suspend fun PlayerRuntimeController.selectEpisodeAutoPlayStream(
    video: Video,
    settings: PlayerSettings,
    streams: List<Stream>,
    cinemaUnattended: Boolean = false
): Stream? {
    if (hasCinemaRoute) {
        val grant = cinemaGrant ?: return null
        if (!playbackProfileCurrent() || !sourceSelectedAutomatically || isInBackground) return null
        val request = currentSourceRequestKey() ?: return null
        val target = buildEpisodeRequestKey(contentType ?: return null, video)
        val currentUrl = currentStreamUrl
        if (episodeStreamsCacheRequestKey != target || _uiState.value.episodeStreamsForVideoId != video.id) return null
        val installedAddonNames = streamAddonsFor(video.id).map { it.displayName }.toSet()
        val cinema = cinemaSettingsStore ?: return null
        val live = playerSettingsDataStore.playerSettingsForProfile(profileId).first()
        val config = cinema.automaticEntryPreferences(profileId)
        val prefs = debridSettingsDataStore.settingsForProfile(profileId).first().streamPreferences
        val inputs = grant.inputs.copy(mode = live.streamAutoPlayMode, source = live.streamAutoPlaySource,
            regexPattern = live.streamAutoPlayRegex, selectedAddons = live.streamAutoPlaySelectedAddons,
            selectedPlugins = live.streamAutoPlaySelectedPlugins, installedAddonNames = installedAddonNames)
        val generation = cinemaRuntimeOrigin.generation
        fun current() = playbackProfileCurrent() && sourceSelectedAutomatically && !isInBackground &&
            cinemaRuntimeOrigin.generation == generation &&
            currentSourceRequestKey() == request && currentStreamUrl == currentUrl &&
            episodeStreamsCacheRequestKey == target && _uiState.value.episodeStreamsForVideoId == video.id &&
            (!cinemaUnattended || (cinemaCancelledNextVideoId != video.id &&
                streamAutoPlayNextEpisodeEnabledSetting && nextEpisodeVideo?.id == video.id &&
                _uiState.value.postPlayMode !is PostPlayMode.StillWatching))
        if (!current() || (cinemaUnattended && !live.streamAutoPlayNextEpisodeEnabled)) return null
        val ready = mutableListOf<Pair<Stream, Stream>>()
        var cacheLookups = 0
        for (original in streams) {
            if (!current()) return null
            val playable = if (original.getStreamUrl() != null) original
                else if (original.isDirectDebrid() && cacheLookups++ < 12)
                    directDebridResolver.cachedCinemaPlayableStream(original, video.season, video.episode, profileId, ::current)
                else null
            if (playable != null) ready.add(original to playable)
        }
        val candidate = withContext(Dispatchers.Default) {
            com.nuvio.tv.core.player.cinemaReadyEpisodeSource(grant, ready.map { it.second }, config, inputs, prefs, video.season, video.episode)
        } ?: return null
        val original = ready.firstOrNull { it.second == candidate }?.first ?: return null
        if (cinemaUnattended) {
            val nextInfo = _uiState.value.nextEpisode ?: return null
            if (!nextInfo.hasAired || nextEpisodeVideo?.id != video.id) return null
            val advanceSignal = episodeStreamsAdvanceSignal
            for (remaining in 3 downTo 1) {
                if (!current() || !streamAutoPlayNextEpisodeEnabledSetting) return null
                if (advanceSignal?.isCompleted == true) break
                _uiState.update { it.copy(postPlayMode = PostPlayMode.AutoPlay(nextInfo, searching = false,
                    sourceName = candidate.getDisplayName(), countdownSec = remaining)) }
                if (advanceSignal == null) delay(1000)
                else withTimeoutOrNull(1000L) { advanceSignal.await() }
            }
        }
        if (!current() || (cinemaUnattended && (!streamAutoPlayNextEpisodeEnabledSetting || nextEpisodeVideo?.id != video.id))) return null
        if (original != candidate && directDebridResolver.cachedCinemaPlayableStream(original, video.season, video.episode,
                profileId, ::current) != candidate) return null
        if (cinema.automaticEntryPreferences(profileId) != config ||
            debridSettingsDataStore.settingsForProfile(profileId).first().streamPreferences != prefs ||
            playerSettingsDataStore.playerSettingsForProfile(profileId).first() != live ||
            streamAddonsFor(video.id).map { it.displayName }.toSet() != installedAddonNames) return null
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        return candidate.takeIf { current() && original in _uiState.value.episodeAllStreams }
    }
    val installedAddonNames = streamAddonsFor(video.id).map { it.displayName }.toSet()
    return StreamAutoPlaySelector.selectAutoPlayStream(
        streams = streams.filter { SourceFailoverSelection.matchesEpisode(it, video.season, video.episode) },
        mode = settings.streamAutoPlayMode,
        regexPattern = settings.streamAutoPlayRegex,
        source = settings.streamAutoPlaySource,
        installedAddonNames = installedAddonNames,
        selectedAddons = settings.streamAutoPlaySelectedAddons,
        selectedPlugins = settings.streamAutoPlaySelectedPlugins,
        debridStreamPreferences = debridSettingsDataStore.settingsForProfile(profileId).first().streamPreferences,
        languageChoice = languageChoice,
        contentName = contentName ?: title
    )
}

private fun PlayerRuntimeController.launchEpisodeDebridPreparationIfNeeded(
    launched: Boolean,
    streams: List<Stream>,
    season: Int?,
    episode: Int?,
    installedAddonNames: Set<String>,
    markLaunched: () -> Unit
) {
    if (hasCinemaRoute || launched || streams.none { it.isReadyForDebridPreparation() }) {
        return
    }
    val owner = episodeStreamsScope ?: return
    markLaunched()
    // Preparation belongs to this episode and is cancelled with its picker.
    owner.launch(kotlinx.coroutines.Dispatchers.Default) {
        val playerSettings = effectivePlayerSettings()
        directDebridStreamPreparer.prepare(
            streams = streams,
            season = season,
            episode = episode,
            playerSettings = playerSettings,
            installedAddonNames = installedAddonNames,
            languageChoice = languageChoice,
            contentName = contentName ?: title
        ) { original, prepared ->
            if (owner.isActive && episodeStreamsScope === owner && feedbackOwnerCurrent()) {
                replacePreparedEpisodeStream(original, prepared)
            }
        }
    }
}

private fun PlayerRuntimeController.replacePreparedEpisodeStream(
    original: Stream,
    prepared: Stream
) {
    _uiState.update { state ->
        val updatedStreams = replacePreparedFlatStreams(
            streams = state.episodeAllStreams,
            original = original,
            prepared = prepared
        )
        if (updatedStreams == state.episodeAllStreams) {
            state
        } else {
            val selectedAddon = state.episodeSelectedAddonFilter
            state.copy(
                episodeAllStreams = updatedStreams,
                episodeFilteredStreams = updatedStreams.filterByAddon(selectedAddon)
            )
        }
    }
}

private fun PlayerRuntimeController.replacePreparedFlatStreams(
    streams: List<Stream>,
    original: Stream,
    prepared: Stream
): List<Stream> {
    if (streams.isEmpty()) return streams
    return directDebridStreamPreparer.replacePreparedStream(
        groups = listOf(
            AddonStreams(
                addonName = "",
                addonLogo = null,
                streams = streams
            )
        ),
        original = original,
        prepared = prepared
    ).firstOrNull()?.streams ?: streams
}

private fun List<Stream>.filterByAddon(addonName: String?): List<Stream> =
    if (addonName == null) {
        this
    } else {
        filter { it.addonName == addonName }
    }

internal fun PlayerRuntimeController.reloadEpisodeStreams() {
    val state = _uiState.value
    val targetVideoId = state.episodeStreamsForVideoId
    val targetVideo = sequenceOf(
        state.episodes.firstOrNull { it.id == targetVideoId },
        state.episodesAll.firstOrNull { it.id == targetVideoId },
        state.episodes.firstOrNull {
            it.season == state.episodeStreamsSeason && it.episode == state.episodeStreamsEpisode
        },
        state.episodesAll.firstOrNull {
            it.season == state.episodeStreamsSeason && it.episode == state.episodeStreamsEpisode
        }
    ).firstOrNull { it != null }

    if (targetVideo != null) {
        loadStreamsForEpisode(video = targetVideo, forceRefresh = true)
    }
}

internal fun PlayerRuntimeController.switchToEpisodeStream(
    stream: Stream,
    forcedTargetVideo: Video? = null,
    isAutoPlay: Boolean = false,
    cinemaApproved: Boolean = false
) {
    if (hasRestrictedFilmCut || !feedbackOwnerCurrent()) return
    if (hasCinemaRoute && isAutoPlay && (!cinemaApproved || !sourceSelectedAutomatically || isInBackground ||
            forcedTargetVideo == null || !com.nuvio.tv.core.player.cinemaRuntimeReady(stream,
                forcedTargetVideo.season, forcedTargetVideo.episode))) {
        forcedTargetVideo?.let { showEpisodeStreamPicker(video = it, forceRefresh = false) }
        return
    }
    if (hasCinemaRoute && !isAutoPlay) {
        cinemaRuntimeOrigin.invalidate()
        sourceSelectedAutomatically = false
        episodeStreamsScope?.cancel()
        episodeStreamsScope = null
        episodeStreamsJob = null
    }
    if (isAutoPlay && !matchesSessionLanguage(stream)) {
        forcedTargetVideo?.let { showEpisodeStreamPicker(video = it, forceRefresh = false) }
        return
    }
    if (openExternalStreamInBrowser(stream = stream, fromEpisodePanel = true)) {
        return
    }
    finishSourceFailover()
    errorRetryJob?.cancel()
    errorRetryJob = null


    if (stream.youTubeIdToResolve() != null) {
        debridResolveJob?.cancel()
        _uiState.update { it.copy(isLoadingEpisodeStreams = true, episodeStreamsError = null) }
        debridResolveJob = scope.launch {
            val resolved = resolveYouTubeStream(stream)
            debridResolveJob = null
            if (resolved != null) {
                switchToEpisodeStream(resolved, forcedTargetVideo, isAutoPlay)
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingEpisodeStreams = false,
                        episodeStreamsError = context.getString(com.nuvio.tv.R.string.youtube_resolution_failed)
                    )
                }
            }
        }
        return
    }

    if (stream.serverTarget != null && stream.getStreamUrl().isNullOrBlank()) {
        debridResolveJob?.cancel()
        _uiState.update { it.copy(isLoadingEpisodeStreams = true, episodeStreamsError = null) }
        debridResolveJob = scope.launch {
            val prepared = prepareServerStream(stream, replacing = forcedTargetVideo != null)
            val preparationContext = kotlinx.coroutines.currentCoroutineContext()
            if (!preparationContext.isActive || !playbackProfileCurrent()) {
                prepared?.getStreamUrl()?.takeUnless { it == currentStreamUrl }?.let { serverPlayback.stop(it) }
                preparationContext.ensureActive()
                return@launch
            }
            debridResolveJob = null
            if (prepared != null) {
                switchToEpisodeStream(prepared, forcedTargetVideo, isAutoPlay)
            } else {
                _uiState.update { it.copy(isLoadingEpisodeStreams = false) }
                forcedTargetVideo?.let { showEpisodeStreamPicker(video = it, forceRefresh = false) }
            }
        }
        return
    }

    if (stream.isTorrent()) {
        val resolveSeason = forcedTargetVideo?.season ?: _uiState.value.episodeStreamsSeason ?: currentSeason
        val resolveEpisode = forcedTargetVideo?.episode ?: _uiState.value.episodeStreamsEpisode ?: currentEpisode
        debridResolveJob?.cancel()
        _uiState.update { it.copy(isLoadingEpisodeStreams = true, episodeStreamsError = null) }
        debridResolveJob = scope.launch {
            val (resolved, failureRes) = resolveDirectDebridStreamIfNeeded(stream, resolveSeason, resolveEpisode)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            debridResolveJob = null
            if (!playbackProfileCurrent()) return@launch
            if (isAutoPlay && resolved != null && !matchesSessionLanguage(resolved)) {
                forcedTargetVideo?.let { showEpisodeStreamPicker(video = it, forceRefresh = false) }
            } else if (resolved != null && !resolved.getStreamUrl().isNullOrBlank()) {
                switchToEpisodeStream(resolved, forcedTargetVideo, isAutoPlay)
            } else if (resolved != null) {
                switchToTorrentEpisodeStream(resolved, forcedTargetVideo, isAutoPlay)
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingEpisodeStreams = false,
                        episodeStreamsError = context.getString(failureRes ?: com.nuvio.tv.R.string.player_stream_error_invalid_url)
                    )
                }
            }
        }
        return
    }

    val url = stream.getStreamUrl()
    if (url.isNullOrBlank()) {
        if (stream.isDirectDebrid()) {
            val resolveSeason = forcedTargetVideo?.season ?: _uiState.value.episodeStreamsSeason ?: currentSeason
            val resolveEpisode = forcedTargetVideo?.episode ?: _uiState.value.episodeStreamsEpisode ?: currentEpisode
            debridResolveJob?.cancel()
            _uiState.update { it.copy(isLoadingEpisodeStreams = true, episodeStreamsError = null) }
            debridResolveJob = scope.launch {
                val (resolved, failureRes) = resolveDirectDebridStreamIfNeeded(stream, resolveSeason, resolveEpisode)
                if (resolved != null && !resolved.getStreamUrl().isNullOrBlank()) {
                    debridResolveJob = null
                    switchToEpisodeStream(resolved, forcedTargetVideo, isAutoPlay)
                } else {
                    debridResolveJob = null
                    _uiState.update {
                        it.copy(
                            isLoadingEpisodeStreams = false,
                            episodeStreamsError = context.getString(failureRes ?: com.nuvio.tv.R.string.player_stream_error_invalid_url)
                        )
                    }
                }
            }
            return
        }
        _uiState.update { it.copy(episodeStreamsError = context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_url)) }
        return
    }

    sourceSelectedAutomatically = isAutoPlay
    if (hasCinemaRoute && isAutoPlay && cinemaApproved) {
        cinemaCancelledNextVideoId = null
        cinemaRuntimeOrigin.beginEpisode(forcedTargetVideo?.id, stream)
        _uiState.update { it.copy(postPlayMode = null, postPlayDismissedForCurrentEpisode = true) }
    }
    consecutiveAutoPlayCount = nextConsecutiveAutoPlayCount(
        currentCount = consecutiveAutoPlayCount,
        isAutoPlay = isAutoPlay,
    )

    // Stop any active torrent before switching to HTTP stream
    stopTorrentStream()

    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    stillWatchingPromptJob?.cancel()
    stillWatchingPromptJob = null

    flushPlaybackSnapshotForSwitchOrExit()

    // Pause current playback immediately so the old stream doesn't continue
    // playing audio/video in the background while the new episode is being prepared.
    _exoPlayer?.stop()

    val newHeaders = PlayerMediaSourceFactory.sanitizeHeaders(
        stream.behaviorHints?.proxyHeaders?.request
    )

    // The URL and headers are final here and the player is still 1-3 s away
    // from opening the datasource, so start chunk 0 now. Fresh presses do not
    // call this.
    //
    // Settings are pushed first, from the cached snapshot (a datastore read
    // would use up the head start). If the snapshot is stale the session is
    // keyed on the wrong geometry, the player declines to adopt it and the
    // path falls back to a normal open.
    lastAppliedPlayerSettings?.let { cachedSettings ->
        applyMediaSourceFactorySettings(cachedSettings)
        runCatching {
            mediaSourceFactory.prestartChunk0(
                url = url,
                headers = newHeaders,
                filename = stream.behaviorHints?.filename
            )
        }
    }

    val targetVideo = forcedTargetVideo
        ?: _uiState.value.episodes.firstOrNull { it.id == _uiState.value.episodeStreamsForVideoId }

    currentStreamBingeGroup = stream.behaviorHints?.bingeGroup
    currentVideoHash = stream.behaviorHints?.videoHash
    currentVideoSize = stream.behaviorHints?.videoSize
    pendingAddonSubtitleLanguage = null
    pendingAddonSubtitleTrackId = null
    pendingAudioSelectionAfterSubtitleRefresh = null
    attachedAddonSubtitleKeys = emptySet()

    applySelectedStreamState(
        stream = stream,
        url = url,
        headers = newHeaders
    )
    currentEpisodeAutoPlayed = isAutoPlay
    val playbackUrl = currentStreamUrl
    val playbackHeaders = currentHeaders
    val targetVideoId = targetVideo?.id ?: _uiState.value.episodeStreamsForVideoId ?: currentVideoId
    persistedTrackPreference = null
    if (languageChoice.usesSessionTracks) rememberedTrackPreference = null
    losslessAudioDefaultAppliedForStream = false
    persistedAudioPreferenceSeenForStream = false
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    hasRetriedCurrentStreamAfter416 = false
    resetErrorRetryState()
    freshLinkForReusedLinkTried = false
    serverDeadAnswerRetried.clear()
    serverAudioChosenByUser = false
    clearSourceStreams()
    carrySubtitleDelayTo(targetVideoId)
    currentVideoId = targetVideoId
    currentSeason = targetVideo?.season ?: _uiState.value.episodeStreamsSeason ?: currentSeason
    currentEpisode = targetVideo?.episode ?: _uiState.value.episodeStreamsEpisode ?: currentEpisode
    currentEpisodeTitle = if (targetVideo != null) targetVideo.title else _uiState.value.episodeStreamsTitle
    persistSelectedStreamForReuse(stream = stream, url = playbackUrl, headers = playbackHeaders)
    // Until the new file loads, MPV keeps reporting the old one, which is often at its end.
    hasRenderedFirstFrame = false
    mpvView?.markMediaRequested(playbackUrl)
    endDetectionArmed = false
    mpvEofSeenClear = false
    exoEndOverrunHandled = false
    currentTraktEpisodeMapping = null
    currentTraktEpisodeMappingKey = null
    lastSavedPosition = 0L

    // This switch keeps the player, so stop a start-up or recovery still running for the old episode here.
    playbackRecoveryJob?.cancel()
    playbackRecoveryJob = null
    playbackRecoveryGate.cancel()
    cancelAfrPreflight()
    _uiState.update {
        it.clearFrameRateDetection().copy(
            isBuffering = true,
            error = null,
            currentSeason = currentSeason,
            currentEpisode = currentEpisode,
            currentVideoId = currentVideoId,
            currentEpisodeTitle = currentEpisodeTitle,
            currentStreamName = stream.name ?: stream.addonName,
            currentStreamUrl = playbackUrl,
            currentStreamInfoHash = stream.getEffectiveInfoHash(),
            currentStreamFileIdx = stream.getEffectiveFileIdx(),
            currentStreamAddonName = stream.addonName,
            currentStreamDescription = stream.description,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            selectedAudioTrackIndex = -1,
            selectedSubtitleTrackIndex = -1,
            chapters = emptyList(),
            showChaptersPanel = false,
            showEpisodesPanel = false,
            showEpisodeStreams = false,
            isLoadingEpisodeStreams = false,
            episodeStreamsError = null,
            isTorrentStream = false,

            parentalWarnings = emptyList(),
            showParentalGuide = false,
            parentalGuideHasShown = false,

            activeSkipInterval = null,
            skipIntervalDismissed = false,
            postPlayMode = null,
            postPlayDismissedForCurrentEpisode = true,
            playbackEnded = false,
            isNextEpisodeMetadataResolved = false,
        )
    }
    if (!isAutoPlay) showStreamSourceIndicator(stream)
    recomputeNextEpisode(resetVisibility = true)

    updateEpisodeDescription()

    playbackStartedForParentalGuide = false
    skipIntervals = emptyList()
    clearChapterSkipState()
    skipIntroFetchedKey = null
    serverSkipIntervals = emptyList()
    providerSkipIntervals = emptyList()
    serverSkipFetchedKey = null
    lastActiveSkipType = null
    autoSkippedIntervalKeys.clear()

    fetchParentalGuide(contentId, contentType, currentSeason, currentEpisode)
    fetchSkipIntervals(contentId, currentSeason, currentEpisode)

    queuePlaybackRawEventLine(
        "LINK_SELECTED: source=in_player_source host=${playbackUrl.safeStreamTraceHost()} " +
            "streamName=${stream.name} addon=${stream.addonName} " +
            "contentId=${contentId ?: "n/a"} videoId=${currentVideoId ?: "n/a"} " +
            "S${currentSeason ?: "-"}E${currentEpisode ?: "-"} torrent=false"
    )
    preparePlaybackBeforeStart(
        url = playbackUrl,
        headers = playbackHeaders,
        loadSavedProgress = true
    )
    recordDistinctPluginPlay(
        bingeGroup = stream.behaviorHints?.bingeGroup,
        playbackIdentity = stream.getEffectiveInfoHash() ?: playbackUrl
    )
}

private fun PlayerRuntimeController.carrySubtitleDelayTo(nextVideoId: String?) {
    val currentDelayMs = _uiState.value.subtitleDelayMs
    val delayMs = subtitleDelayMsAfterSwitch(currentDelayMs, currentVideoId, nextVideoId)
    if (delayMs == currentDelayMs) return
    subtitleDelayUs.set(delayMs.toLong() * 1000L)
    _uiState.update { it.copy(subtitleDelayMs = delayMs) }
}

private fun String.safeStreamTraceHost(): String {
    return runCatching {
        Uri.parse(this).host ?: substringBefore("://").takeIf { it.isNotBlank() } ?: "unknown"
    }.getOrDefault("unknown")
}

/**
 * Shared episode stream setup used by both torrent and HTTP episode switching.
 */
private fun PlayerRuntimeController.switchToEpisodeStreamCommon(
    stream: Stream,
    forcedTargetVideo: Video? = null,
    showSourceIndicator: Boolean
) {
    episodeStreamsScope?.cancel()
    episodeStreamsScope = null
    episodeStreamsJob = null
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    stillWatchingPromptJob?.cancel()
    stillWatchingPromptJob = null
    streamRepository.setLocalPluginSearchPaused(true)
    flushPlaybackSnapshotForSwitchOrExit()

    val targetVideo = forcedTargetVideo
        ?: _uiState.value.episodes.firstOrNull { it.id == _uiState.value.episodeStreamsForVideoId }

    resetLoadingOverlayForNewStream()
    releasePlayer(flushPlaybackState = false)

    applyStreamMetadata(stream)
    currentFilename = stream.behaviorHints?.filename

    persistedTrackPreference = null
    if (languageChoice.usesSessionTracks) rememberedTrackPreference = null
    losslessAudioDefaultAppliedForStream = false
    persistedAudioPreferenceSeenForStream = false
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    // Reset stream-state error flags for the new stream.
    hasRetriedCurrentStreamAfter416 = false
    hasRetriedCurrentStreamAfterUnexpectedNpe = false
    hasRetriedCurrentStreamAfterMediaPeriodHolderCrash = false
    hasRetriedAfterMimeOverrideClear = false
    serverDeadAnswerRetried.clear()
    serverAudioChosenByUser = false
    clearSourceStreams()

    carrySubtitleDelayTo(targetVideo?.id ?: _uiState.value.episodeStreamsForVideoId ?: currentVideoId)
    currentVideoId = targetVideo?.id ?: _uiState.value.episodeStreamsForVideoId ?: currentVideoId
    currentSeason = targetVideo?.season ?: _uiState.value.episodeStreamsSeason ?: currentSeason
    currentEpisode = targetVideo?.episode ?: _uiState.value.episodeStreamsEpisode ?: currentEpisode
    currentEpisodeTitle = if (targetVideo != null) targetVideo.title else _uiState.value.episodeStreamsTitle
    refreshScrobbleItem()

    lastSavedPosition = 0L
    _exoPlayer?.stop()
    resetLoadingOverlayForNewStream()

    _uiState.update {
        it.clearFrameRateDetection().copy(
            isBuffering = true,
            error = null,
            currentSeason = currentSeason,
            currentEpisode = currentEpisode,
            currentEpisodeTitle = currentEpisodeTitle,
            currentStreamName = stream.name ?: stream.addonName,
            currentStreamUrl = "",
            currentStreamInfoHash = stream.getEffectiveInfoHash(),
            currentStreamFileIdx = stream.getEffectiveFileIdx(),
            currentStreamAddonName = stream.addonName,
            currentStreamDescription = stream.description,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            selectedAudioTrackIndex = -1,
            selectedSubtitleTrackIndex = -1,
            chapters = emptyList(),
            showChaptersPanel = false,
            showEpisodesPanel = false,
            showEpisodeStreams = false,
            isLoadingEpisodeStreams = false,
            episodeStreamsError = null,
            isTorrentStream = true,

            parentalWarnings = emptyList(),
            showParentalGuide = false,
            parentalGuideHasShown = false,

            activeSkipInterval = null,
            skipIntervalDismissed = false,
            postPlayMode = null,
            postPlayDismissedForCurrentEpisode = true,
            playbackEnded = false,
            isNextEpisodeMetadataResolved = false,
        )
    }
    if (showSourceIndicator) showStreamSourceIndicator(stream)
    recomputeNextEpisode(resetVisibility = true)
    updateEpisodeDescription()
    refreshSubtitlesForCurrentEpisode()

    playbackStartedForParentalGuide = false
    skipIntervals = emptyList()
    clearChapterSkipState()
    skipIntroFetchedKey = null
    serverSkipIntervals = emptyList()
    providerSkipIntervals = emptyList()
    serverSkipFetchedKey = null
    lastActiveSkipType = null
    autoSkippedIntervalKeys.clear()

    fetchParentalGuide(contentId, contentType, currentSeason, currentEpisode)
    fetchSkipIntervals(contentId, currentSeason, currentEpisode)
}

internal fun PlayerRuntimeController.showEpisodeStreamPicker(video: Video, forceRefresh: Boolean = true) {
    _uiState.update {
        it.copy(
            showEpisodesPanel = true,
            showEpisodeStreams = true,
            showSourcesPanel = false,
            showControls = true,
            showAudioOverlay = false,
            showSubtitleOverlay = false,
            showSubtitleStylePanel = false,
            showSubtitleTimingDialog = false,
            showSpeedDialog = false,
            showMoreDialog = false,
            episodesSelectedSeason = video.season ?: it.episodesSelectedSeason
        )
    }
    loadEpisodesIfNeeded()
    loadStreamsForEpisode(video = video, forceRefresh = forceRefresh)
}

internal suspend fun PlayerRuntimeController.resolveYouTubeStream(stream: Stream): Stream? {
    recordLoadingDiagnosticEvent(
        phase = "resolving_youtube",
        message = context.getString(com.nuvio.tv.R.string.youtube_resolving_stream),
        detail = stream.addonName
    )
    val resolved = youTubeStreamResolver.resolve(stream)
    recordLoadingDiagnosticEvent(
        phase = if (resolved != null) "resolving_youtube_done" else "resolving_youtube_failed",
        message = context.getString(com.nuvio.tv.R.string.youtube_resolving_stream),
        detail = stream.addonName
    )
    return resolved
}

private data class DebridPlaybackResolution(val stream: Stream?, val failureRes: Int? = null)

private suspend fun PlayerRuntimeController.resolveDirectDebridStreamIfNeeded(
    stream: Stream,
    season: Int?,
    episode: Int?
): DebridPlaybackResolution {
    recordLoadingDiagnosticEvent(
        phase = "resolving_debrid",
        message = context.getString(com.nuvio.tv.R.string.player_loading_preparing),
        detail = stream.addonName
    )
    return when (val result = directDebridResolver.resolveToPlayableStream(stream, season, episode)) {
        is DirectDebridPlayableResult.Success -> {
            recordLoadingDiagnosticEvent(
                phase = "resolving_debrid_done",
                message = context.getString(com.nuvio.tv.R.string.player_loading_preparing),
                detail = stream.addonName
            )
            DebridPlaybackResolution(result.stream)
        }
        else -> {
            recordLoadingDiagnosticEvent(
                phase = "resolving_debrid_failed",
                message = context.getString(com.nuvio.tv.R.string.player_loading_preparing),
                detail = result.javaClass.simpleName
            )
            DebridPlaybackResolution(null, when (result) {
                DirectDebridPlayableResult.MissingApiKey -> com.nuvio.tv.R.string.debrid_missing_api_key
                DirectDebridPlayableResult.NotCached -> com.nuvio.tv.R.string.debrid_not_cached
                DirectDebridPlayableResult.Stale -> com.nuvio.tv.R.string.debrid_stale_stream
                else -> com.nuvio.tv.R.string.player_stream_error_invalid_url
            })
        }
    }
}

/**
 * Starts fetching addon streams for the next episode in the background.
 * Results are stored in [StreamSearchSessionCache] so that the subsequent
 * [playNextEpisode] call hits the cache and plays instantly.
 */
private const val NEXT_EPISODE_PRELOAD_MIN_AVAIL_MB_MODEST = 180L

internal fun canPreloadNextEpisodeForMemory(availMb: Long?, is64Bit: Boolean): Boolean =
    is64Bit || availMb == null || availMb >= NEXT_EPISODE_PRELOAD_MIN_AVAIL_MB_MODEST

internal fun PlayerRuntimeController.preloadNextEpisodeSources() {
    if (nextEpisodePreloadTriggered) return
    val nextVideo = nextEpisodeVideo ?: return
    val type = contentType ?: return
    val nextInfo = _uiState.value.nextEpisode ?: return
    if (!nextInfo.hasAired) return
    val memSnapshot = com.nuvio.tv.core.player.BufferSizing.read(context)
    if (!canPreloadNextEpisodeForMemory(memSnapshot?.availMb, com.nuvio.tv.core.player.BufferSizing.is64BitPlaybackProcess)) {
        Log.d(PlayerRuntimeController.TAG, "Skipping next-episode preload on modest device due to low free RAM (${memSnapshot?.availMb}MB)")
        return
    }

    nextEpisodePreloadTriggered = true
    nextEpisodePreloadJob?.cancel()
    nextEpisodePreloadJob = scope.launch {
        Log.d(PlayerRuntimeController.TAG, "Preloading sources for next episode: S${nextVideo.season}E${nextVideo.episode}")
        // The plugin-only modes continue a plugin series. After an addon stream they would
        // narrow the search and keep it from being reused by the episode picker.
        val continuingPlugin = scraperIdFromPluginBingeGroup(currentStreamBingeGroup) != null
        streamRepository.getStreamsFromAllAddons(
            type = type,
            videoId = nextVideo.id,
            season = nextVideo.season,
            episode = nextVideo.episode,
            priorityBingeGroup = currentStreamBingeGroup,
            preferredPluginOnly = continuingPlugin,
            continuePluginOnly = continuingPlugin
        ).collect { /* results cached by StreamSearchSessionCache */ }
    }
}

internal fun PlayerRuntimeController.cancelNextEpisodePreload() {
    nextEpisodePreloadJob?.cancel()
    nextEpisodePreloadJob = null
    nextEpisodePreloadTriggered = false
}

private fun PlayerRuntimeController.revealEpisodeRequest(nextVideo: Video, request: String) {
    _uiState.update { current ->
        val samePayload = episodeStreamsCacheRequestKey == request &&
            current.episodeStreamsForVideoId == nextVideo.id
        current.copy(postPlayMode = null, showEpisodesPanel = true,
            showEpisodeStreams = true, showControls = true,
            isLoadingEpisodeStreams = !samePayload || current.isLoadingEpisodeStreams,
            episodeStreamsForVideoId = nextVideo.id,
            episodeStreamsSeason = nextVideo.season,
            episodeStreamsEpisode = nextVideo.episode,
            episodeStreamsTitle = nextVideo.title,
            episodeAllStreams = if (samePayload) current.episodeAllStreams else emptyList(),
            episodeFilteredStreams = if (samePayload) current.episodeFilteredStreams else emptyList(),
            episodeSelectedAddonFilter = if (samePayload) current.episodeSelectedAddonFilter else null,
            episodeAvailableAddons = if (samePayload) current.episodeAvailableAddons else emptyList(),
            episodeSourceChips = if (samePayload) current.episodeSourceChips else emptyList(),
            episodeStreamsError = if (samePayload) current.episodeStreamsError else null)
    }
}

internal fun PlayerRuntimeController.playNextEpisode(userInitiated: Boolean = false) {
    if (isPlayingDiscExtra) return
    if (!hasCinemaRoute && _uiState.value.nextEpisode?.mixName != null) {
        playMixNext(pressed = userInitiated)
        return
    }
    val nextVideo = nextEpisodeVideo ?: return
    val type = contentType ?: return
    if (hasCinemaRoute) {
        if (!playbackProfileCurrent() || _uiState.value.nextEpisode?.hasAired != true || isInBackground ||
            !type.equals("series", ignoreCase = true)) return
        if (episodeStreamsJob?.isActive == true) {
            if (!userInitiated || _uiState.value.postPlayMode is PostPlayMode.StillWatching) return
            val request = buildEpisodeRequestKey(type, nextVideo)
            if (PlayerNextEpisodeRules.ownsActiveEpisodeSearch(true, episodeStreamsActiveRequestKey, request)) {
                val info = _uiState.value.nextEpisode ?: return
                // The existing job owns this episode; never start a second search.
                if (episodeStreamsActiveManualSelection) {
                    revealEpisodeRequest(nextVideo, request)
                } else {
                    episodeStreamsAdvanceSignal?.complete(Unit)
                    _uiState.update { current ->
                        if (current.postPlayMode is PostPlayMode.AutoPlay) current
                        else current.copy(postPlayMode = PostPlayMode.AutoPlay(info, searching = true),
                            postPlayDismissedForCurrentEpisode = true)
                    }
                }
                return
            }
            // A different request may only be replaced by an explicit user action.
            episodeStreamsScope?.cancel()
            episodeStreamsScope = null
            episodeStreamsJob = null
        }
        if (!userInitiated && (!streamAutoPlayNextEpisodeEnabledSetting || cinemaCancelledNextVideoId == nextVideo.id)) return
        if (!userInitiated && shouldEnterStillWatchingPrompt(stillWatchingEnabledSetting,
                streamAutoPlayNextEpisodeEnabledSetting, true, consecutiveAutoPlayCount, stillWatchingEpisodeThresholdSetting)) {
            enterStillWatchingPromptMode()
            return
        }
        if (_uiState.value.postPlayMode is PostPlayMode.StillWatching) return
        if (sourceSelectedAutomatically) {
            val info = _uiState.value.nextEpisode ?: return
            _uiState.update { it.copy(postPlayMode = PostPlayMode.AutoPlay(info, searching = true),
                postPlayDismissedForCurrentEpisode = true) }
            loadStreamsForEpisode(nextVideo, forceRefresh = false, manualSelection = false, cinemaUnattended = !userInitiated)
        } else showEpisodeStreamPicker(video = nextVideo, forceRefresh = false)
        return
    }
    nextEpisodePreloadTriggered = false

    // Stamps the press so the addon scrape and the bounded
    // streamAutoPlayTimeoutSeconds wait before resolving_debrid can be timed.
    // Logged under TTFF_STAGE.
    val nextEpisodePressElapsedMs = android.os.SystemClock.elapsedRealtime()
    android.util.Log.i(
        "TTFF_STAGE",
        "NEXT_EPISODE_PRESS userInitiated=$userInitiated " +
            "season=${nextVideo.season} episode=${nextVideo.episode}"
    )

    val state = _uiState.value
    val nextInfo = state.nextEpisode ?: return
    if (!nextInfo.hasAired) {
        return
    }
    if (state.postPlayMode is PostPlayMode.StillWatching || isInBackground || !feedbackOwnerCurrent() || hasRestrictedFilmCut) return
    val cloud = type.equals("cloud", ignoreCase = true)
    val request = buildEpisodeRequestKey(type, nextVideo)
    val activeAutoPlay = state.postPlayMode as? PostPlayMode.AutoPlay
    if (cloud) {
        if (activeAutoPlay?.searching == true || activeAutoPlay?.countdownSec != null) return
    } else {
        if (PlayerNextEpisodeRules.ownsActiveEpisodeSearch(nextEpisodeAutoPlayJob?.isActive == true, legacyNextRequest, request)) {
            if (userInitiated) {
                _uiState.update { it.copy(postPlayMode = PostPlayMode.AutoPlay(nextInfo, searching = true),
                    postPlayDismissedForCurrentEpisode = true) }
                legacyNextAdvance?.complete(Unit)
            }
            return
        }
        if (debridResolveJob?.isActive == true) return
        if (episodeStreamsJob?.isActive == true) {
            if (!userInitiated) return
            if (PlayerNextEpisodeRules.ownsActiveEpisodeSearch(true, episodeStreamsActiveRequestKey, request)) {
                revealEpisodeRequest(nextVideo, request)
                return
            }
            episodeStreamsScope?.cancel()
            episodeStreamsScope = null
            episodeStreamsJob = null
        }
        if (!userInitiated && activeAutoPlay != null &&
            (activeAutoPlay.searching || activeAutoPlay.countdownSec != null)) return
    }

    // Follow the episode. Video.runtime is the per-episode value the next-episode
    // resolver already holds, so no lookup and no added latency on the transition.
    // Placed after the early returns so an aborted transition cannot mutate it.
    // Where the addon supplies no per-episode runtime the previous value is kept:
    // same series, so a closer approximation than dropping to null, and every
    // downstream use treats an over-estimate as fail-safe.
    nextVideo.runtime?.let { expectedRuntimeMinutes = it }

    if (type.equals("cloud", ignoreCase = true)) {
        playNextCloudLibraryFile(nextVideo = nextVideo, userInitiated = userInitiated)
        return
    }

    val episodeForMode = state.nextEpisode ?: nextInfo
    _uiState.update {
        it.copy(
            postPlayMode = PostPlayMode.AutoPlay(
                nextEpisode = episodeForMode,
                searching = true,
            ),
            playbackEnded = false,
        )
    }

    nextEpisodeAutoPlayJob?.cancel()
    val advance = CompletableDeferred<Unit>()
    if (userInitiated) advance.complete(Unit)
    legacyNextRequest = request
    legacyNextAdvance = advance
    val origin = currentSourceRequestKey()
    val originUrl = currentStreamUrl
    fun stillNext() = legacyNextAdvance === advance && feedbackOwnerCurrent() && !isInBackground &&
        !isReleasingPlayer && origin == currentSourceRequestKey() && originUrl == currentStreamUrl &&
        nextEpisodeVideo?.let { buildEpisodeRequestKey(type, it) } == request &&
        _uiState.value.nextEpisode?.hasAired == true && _uiState.value.postPlayMode !is PostPlayMode.StillWatching
    nextEpisodeAutoPlayJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        try {
            if (!stillNext()) return@launch
            streamRepository.setLocalPluginSearchPaused(false)
            val playerSettings = if (hasObservedPlayerSettings) {
                currentPlayerSettingsForReport
            } else {
                effectivePlayerSettings()
            }
            val shouldAutoSelectInManualMode =
                playerSettings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL &&
                    (
                        playerSettings.streamAutoPlayNextEpisodeEnabled ||
                            playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode
                        )
            val bingeGroupOnlyManualMode =
                shouldAutoSelectInManualMode &&
                    (!playerSettings.streamAutoPlayNextEpisodeEnabled ||
                        !playerSettings.streamAutoPlayNextEpisodeFallbackEnabled) &&
                    playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode
            val currentSource = NextEpisodeSource.of(
                addonName = currentAddonName,
                streamName = _uiState.value.currentStreamName,
                streamDescription = currentStreamDescription
            )
            val sameSourceOnly = NextEpisodeSource.sameSourceOnly(playerSettings)
            if (!stillNext()) return@launch
            if (playerSettings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL && !shouldAutoSelectInManualMode) {
                _uiState.update {
                    it.copy(
                        postPlayMode = null,
                        postPlayDismissedForCurrentEpisode = true,
                    )
                }
                showEpisodeStreamPicker(video = nextVideo, forceRefresh = true)
                return@launch
            }

            val installedAddons = streamAddonsFor(nextVideo.id)
            val installedAddonOrder = installedAddons.map { it.displayName }
            val preferredServerNames = serverStreams.preferredSourceNames(type, nextVideo.id)
            val serverFirstNames = if (playerSettings.streamAutoPlayMode != StreamAutoPlayMode.MANUAL) {
                serverStreams.autoPlayFirstNames(type, nextVideo.id)
            } else {
                emptySet()
            }
            val effectiveMode = if (shouldAutoSelectInManualMode) {
                StreamAutoPlayMode.FIRST_STREAM
            } else {
                playerSettings.streamAutoPlayMode
            }
            val effectiveSource = if (shouldAutoSelectInManualMode) {
                StreamAutoPlaySource.ALL_SOURCES
            } else {
                playerSettings.streamAutoPlaySource
            }
            val effectiveSelectedAddons = if (shouldAutoSelectInManualMode) {
                emptySet()
            } else {
                playerSettings.streamAutoPlaySelectedAddons
            }
            val effectiveSelectedPlugins = if (shouldAutoSelectInManualMode) {
                emptySet()
            } else {
                playerSettings.streamAutoPlaySelectedPlugins
            }
            val effectiveRegex = if (shouldAutoSelectInManualMode) {
                ""
            } else {
                playerSettings.streamAutoPlayRegex
            }
            var selectedStream: Stream? = null
            var lastSuccessData: List<AddonStreams>? = null
            var autoSelectTriggered = false
            var timeoutElapsed = false
            var lastError: NetworkResult.Error? = null
            var searchFinished = false
            // Time spent ranking inside the settle window.
            var selectionRankMs = 0L
            var selectionRankCalls = 0
            // Completed as soon as a stream is selected or the addon search
            // finishes, so the waiting code below resumes without polling.
            val searchSettled = CompletableDeferred<Unit>()

            val debridPreferencesFlow = if (languageChoice.usesSessionTracks) {
                debridSettingsDataStore.settingsForProfile(profileId)
            } else debridSettingsDataStore.settings
            val debridStreamPreferences = debridPreferencesFlow.first().streamPreferences

            // The current file name with the episode moved on, so the same release can be
            // followed by name across add-ons.
            fun nextEpisodeFilename(): String? =
                com.nuvio.tv.core.player.FilenameEpisodeMatcher.buildNextFilename(
                    filename = currentFilename.orEmpty(),
                    currentSeason = _uiState.value.currentSeason,
                    currentEpisode = _uiState.value.currentEpisode ?: 0,
                    nextSeason = nextVideo.season,
                    nextEpisode = nextVideo.episode ?: 0
                ) ?: currentFilename?.takeIf { it.isNotBlank() }

            fun trySelectStreamInner(data: List<AddonStreams>): Stream? {
                val orderedStreams = StreamAutoPlaySelector.orderAddonStreams(
                    data.withoutAddonsWhenContinuingPlugin(currentStreamBingeGroup),
                    installedAddonOrder,
                    preferredServerNames
                )
                val allStreams = orderedStreams.flatMap { it.streams }
                // AutoPlaySelection derives preferBingeGroupInSelection from
                // preferredBingeGroup != null, not from the SETTING. The two
                // differ in exactly one case -- setting on, no binge group
                // known -- and that case is inert: selectAutoPlayStream gates
                // the binge branch on targetBingeGroup.isNotEmpty(), false
                // either way. Asserted in StreamAutoPlaySelectorTest.
                fun select(streams: List<Stream>): Stream? = AutoPlaySelection.select(
                    streams = streams,
                    inputs = AutoPlaySelection.Inputs(
                        mode = effectiveMode,
                        regexPattern = effectiveRegex,
                        source = effectiveSource,
                        installedAddonNames = installedAddonOrder.toSet(),
                        selectedAddons = effectiveSelectedAddons,
                        selectedPlugins = effectiveSelectedPlugins,
                        preferredBingeGroup = if (playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode) {
                            currentStreamBingeGroup
                        } else {
                            null
                        },
                        languageChoice = languageChoice,
                        contentName = contentName ?: title
                    ),
                    debridStreamPreferences = debridStreamPreferences,
                    bingeGroupOnly = bingeGroupOnlyManualMode
                )
                com.nuvio.tv.core.player.serverFirstPick(allStreams, serverFirstNames,
                    requireSelection = languageChoice.usesSessionTracks, select = ::select)?.let { return it }
                // A pick made for Manual mode tries the current add-on and service first.
                return if (shouldAutoSelectInManualMode) {
                    pickSameSourceFirst(allStreams, currentSource, !sameSourceOnly, ::select)
                } else {
                    select(allStreams)
                }
            }

            fun tryBingeGroupOnlyInner(data: List<AddonStreams>): Stream? {
                if (data.any { group -> group.addonName in serverFirstNames && group.streams.isNotEmpty() }) {
                    return trySelectStreamInner(data)
                }
                if (currentStreamBingeGroup == null || !playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode) return null
                val orderedStreams = StreamAutoPlaySelector.orderAddonStreams(
                    data.withoutAddonsWhenContinuingPlugin(currentStreamBingeGroup),
                    installedAddonOrder,
                    preferredServerNames
                )
                val allStreams = orderedStreams.flatMap { it.streams }
                // Other sources wait until the current add-on has answered or the search is over.
                val allowOtherSources = !sameSourceOnly &&
                    (searchFinished || timeoutElapsed || currentSource.hasResponded(data))
                return pickSameSourceFirst(allStreams, currentSource, allowOtherSources) { streams ->
                    // The next episode's file in the same group first, best quality among the
                    // add-ons that list it; then the group alone.
                    nextEpisodeFilename()?.let { nextFilename ->
                        StreamAutoPlaySelector.selectByFilename(
                            streams = streams,
                            nextFilename = nextFilename,
                            bingeGroup = currentStreamBingeGroup,
                            debridStreamPreferences = debridStreamPreferences,
                            languageChoice = languageChoice,
                            contentName = contentName ?: title
                        )
                    } ?: AutoPlaySelection.select(
                        // The guard above returns early when currentStreamBingeGroup is
                        // null, so the derived preferBingeGroupInSelection is true here.
                        streams = streams,
                        inputs = AutoPlaySelection.Inputs(
                            mode = effectiveMode,
                            regexPattern = effectiveRegex,
                            source = effectiveSource,
                            installedAddonNames = installedAddonOrder.toSet(),
                            selectedAddons = effectiveSelectedAddons,
                            selectedPlugins = effectiveSelectedPlugins,
                            preferredBingeGroup = currentStreamBingeGroup,
                            languageChoice = languageChoice,
                            contentName = contentName ?: title
                        ),
                        debridStreamPreferences = debridStreamPreferences,
                        bingeGroupOnly = true
                    )
                }
            }

            // The same release in any group, once the group search has had its chance.
            fun tryFilenameOnlyInner(data: List<AddonStreams>): Stream? {
                val nextFilename = nextEpisodeFilename() ?: return null
                val orderedStreams = StreamAutoPlaySelector.orderAddonStreams(
                    data.withoutAddonsWhenContinuingPlugin(currentStreamBingeGroup),
                    installedAddonOrder,
                    preferredServerNames
                )
                return pickSameSourceFirst(orderedStreams.flatMap { it.streams }, currentSource, !sameSourceOnly) { streams ->
                    StreamAutoPlaySelector.selectByFilename(
                        streams = streams,
                        nextFilename = nextFilename,
                        debridStreamPreferences = debridStreamPreferences,
                        languageChoice = languageChoice,
                        contentName = contentName ?: title
                    )
                }
            }

            // Ranking can take about 500 ms on a slow box. These timed
            // wrappers run it off the main thread and let the settle line
            // separate ranking cost from time spent awaiting; all three local
            // selectors funnel through them.
            suspend fun trySelectStream(data: List<AddonStreams>): Stream? {
                val rankT0 = android.os.SystemClock.elapsedRealtime()
                val result = withContext(Dispatchers.Default) { trySelectStreamInner(data) }
                selectionRankMs += android.os.SystemClock.elapsedRealtime() - rankT0
                selectionRankCalls++
                return result
            }

            suspend fun tryBingeGroupOnly(data: List<AddonStreams>): Stream? {
                val rankT0 = android.os.SystemClock.elapsedRealtime()
                val result = withContext(Dispatchers.Default) { tryBingeGroupOnlyInner(data) }
                selectionRankMs += android.os.SystemClock.elapsedRealtime() - rankT0
                selectionRankCalls++
                return result
            }

            suspend fun tryFilenameOnly(data: List<AddonStreams>): Stream? {
                val rankT0 = android.os.SystemClock.elapsedRealtime()
                val result = withContext(Dispatchers.Default) { tryFilenameOnlyInner(data) }
                selectionRankMs += android.os.SystemClock.elapsedRealtime() - rankT0
                selectionRankCalls++
                return result
            }

            fun recordSelection(candidate: Stream) {
                if (autoSelectTriggered) return
                autoSelectTriggered = true
                selectedStream = candidate
                searchSettled.complete(Unit)
            }

            val timeoutSeconds = playerSettings.streamAutoPlayTimeoutSeconds

            val continuingPlugin = scraperIdFromPluginBingeGroup(currentStreamBingeGroup) != null
            val innerJob = launch {
                // Binge lookahead: read THROUGH the prefetch cache that the
                // lookahead fills. streamsFor() substitutes the flow rather than
                // bypassing this consumer: a hit emits Loading then one Success
                // then completes, which is indistinguishable from a very fast
                // scrape, so the timeout/auto-select machinery below is
                // untouched. A miss, an expired entry or a join timeout falls
                // through to the live flow.
                //
                // The win is not only the scrape: with a hit, searchSettled
                // completes almost immediately and the bounded
                // streamAutoPlayTimeoutSeconds wait is skipped rather than served.
                com.nuvio.tv.core.stream.StreamPrefetchCache.streamsFor(
                    repository = streamRepository,
                    type = type,
                    videoId = nextVideo.id,
                    season = nextVideo.season,
                    episode = nextVideo.episode,
                    priorityBingeGroup = currentStreamBingeGroup,
                    preferredPluginOnly = continuingPlugin,
                    continuePluginOnly = continuingPlugin
                ).catch { failure ->
                    if (failure is CancellationException || failure !is Exception) throw failure
                    emit(NetworkResult.Error(context.getString(com.nuvio.tv.R.string.stream_error_fetch_failed)))
                }.collect { result ->
                    ensureActive()
                    if (!stillNext()) return@collect
                    when (result) {
                        is NetworkResult.Success -> {
                            lastSuccessData = result.data
                            if (!autoSelectTriggered) {
                                val candidate = when {
                                    timeoutElapsed -> trySelectStream(result.data)
                                    playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode ->
                                        tryBingeGroupOnly(result.data)
                                    else -> null
                                }
                                if (candidate != null) recordSelection(candidate)
                            }
                        }
                        is NetworkResult.Error -> lastError = result
                        NetworkResult.Loading -> Unit
                    }
                }
                // Every addon has responded: take whatever matched, then settle so
                // the waiting code below resumes even if nothing was selected.
                searchFinished = true
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { data ->
                        if (!currentSource.hasResponded(data)) {
                            tryBingeGroupOnly(data)?.let { recordSelection(it) }
                        }
                        if (!autoSelectTriggered) trySelectStream(data)?.let { recordSelection(it) }
                    }
                }
                searchSettled.complete(Unit)
            }

            suspend fun promoteSearch() {
                if (autoSelectTriggered || !stillNext()) return
                timeoutElapsed = true
                val data = lastSuccessData ?: return
                val candidate = tryFilenameOnly(data) ?: trySelectStream(data)
                if (candidate != null && stillNext()) recordSelection(candidate)
            }
            val timeoutMs = timeoutSeconds * 1_000L
            if (PlayerSettings.isBoundedTimeout(timeoutSeconds)) {
                PlayerNextEpisodeRules.awaitEpisodeSearch(searchSettled, advance, timeoutMs, ::promoteSearch)
                timeoutElapsed = true
                if (!autoSelectTriggered) {
                    // The same release by name before the full selection.
                    lastSuccessData?.let { tryFilenameOnly(it)?.let { s -> recordSelection(s) } }
                }
                if (!autoSelectTriggered) {
                    val data = lastSuccessData
                    if (data != null) {
                        trySelectStream(data)?.let { recordSelection(it) }
                    } else {
                        // No addon responded yet: keep waiting for the first
                        // usable result up to the hard timeout, matching the
                        // instant and unlimited branches below. searchSettled
                        // completes when the scrape settles, so this resolves
                        // at scrape-end (typically seconds); the cap is only a
                        // hung-addon backstop, not a fixed wait. Without it a
                        // slow in-flight next-episode prefetch that is about
                        // to land would be abandoned for the manual picker.
                        withTimeoutOrNull(NEXT_EPISODE_HARD_TIMEOUT_MS) { searchSettled.await() }
                        if (!autoSelectTriggered) {
                            lastSuccessData?.let { tryFilenameOnly(it)?.let { s -> recordSelection(s) } }
                        }
                        if (!autoSelectTriggered) {
                            lastSuccessData?.let { trySelectStream(it)?.let { s -> recordSelection(s) } }
                        }
                    }
                }
                innerJob.cancel()
            } else if (timeoutSeconds == 0) {
                timeoutElapsed = true
                withTimeoutOrNull(NEXT_EPISODE_HARD_TIMEOUT_MS) { searchSettled.await() }
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { tryFilenameOnly(it)?.let { s -> recordSelection(s) } }
                }
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { data -> trySelectStream(data)?.let { recordSelection(it) } }
                }
                innerJob.cancel()
            } else {
                PlayerNextEpisodeRules.awaitEpisodeSearch(searchSettled, advance, NEXT_EPISODE_HARD_TIMEOUT_MS, ::promoteSearch)
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { tryFilenameOnly(it)?.let { s -> recordSelection(s) } }
                }
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { data -> trySelectStream(data)?.let { recordSelection(it) } }
                }
                innerJob.cancel()
            }

            // Everything above is scrape + auto-select, including the bounded
            // timeout wait. Subtracting this from the press stamp prices the
            // scrape and selection block; the resolve that follows is already
            // priced by resolving_debrid -> resolving_debrid_done.
            android.util.Log.i(
                "TTFF_STAGE",
                "NEXT_EPISODE_STREAMS_SETTLED " +
                    "ms=${android.os.SystemClock.elapsedRealtime() - nextEpisodePressElapsedMs} " +
                    "selected=${selectedStream != null} timeoutElapsed=$timeoutElapsed " +
                    "selectMs=$selectionRankMs selectCalls=$selectionRankCalls"
            )
            ensureActive()
            if (!stillNext()) return@launch
            fun matchesTarget(stream: Stream) =
                SourceFailoverSelection.matchesEpisode(stream, nextVideo.season, nextVideo.episode)
            val streamToPlay = selectedStream?.takeIf(::matchesTarget)?.let {
                resolveDirectDebridStreamIfNeeded(it, nextVideo.season, nextVideo.episode).stream
            }?.takeIf { matchesTarget(it) && matchesSessionLanguage(it) }
            ensureActive()
            if (!stillNext()) return@launch
            if (streamToPlay != null) {
                val sourceName = (streamToPlay.name?.takeIf { it.isNotBlank() } ?: streamToPlay.addonName).trim()
                // The countdown exists so the decision can be cancelled.
                //
                // A deliberate press skips it: the user already chose, and
                // resolveDirectDebridStreamIfNeeded() has returned above, so a
                // countdown would overlap no work and only add latency.
                //
                // Auto-play keeps three seconds: an unattended transition
                // needs a cancellable window.
                //
                // Button-suppression note: countdownSec != null is what greys
                // out SkipNext while the card is up. searching = true already
                // covers the whole resolve above, and with no countdown
                // the resolve runs straight into switchToEpisodeStream, so the
                // unguarded window is ~0 ms.
                PlayerNextEpisodeRules.countEpisodeDown(advance, ::stillNext) { remaining ->
                    _uiState.update { current ->
                        val episodeForMode = current.nextEpisode ?: nextInfo
                        current.copy(
                            postPlayMode = PostPlayMode.AutoPlay(
                                nextEpisode = episodeForMode,
                                searching = false,
                                sourceName = sourceName,
                                countdownSec = remaining,
                            ),
                        )
                    }
                }
                ensureActive()
                if (!stillNext()) return@launch
                _uiState.update {
                    it.copy(
                        postPlayMode = null,
                        postPlayDismissedForCurrentEpisode = true,
                        playbackEnded = false,
                    )
                }
                switchToEpisodeStream(
                    stream = streamToPlay,
                    forcedTargetVideo = nextVideo,
                    isAutoPlay = !advance.isCompleted
                )
            } else {
                _uiState.update {
                    it.copy(
                        postPlayMode = null,
                        postPlayDismissedForCurrentEpisode = true,
                    )
                }
                if (languageChoice == com.nuvio.tv.core.player.PlaybackLanguageChoice.DUBBED) {
                    android.widget.Toast.makeText(context, com.nuvio.tv.R.string.playback_language_dubbed_fallback, android.widget.Toast.LENGTH_LONG).show()
                }
                showEpisodeStreamPicker(
                    video = nextVideo,
                    forceRefresh = advance.isCompleted || lastError != null || selectedStream != null
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            if (!stillNext()) return@launch
            _uiState.update {
                it.copy(
                    postPlayMode = null,
                    postPlayDismissedForCurrentEpisode = true,
                )
            }
            showEpisodeStreamPicker(video = nextVideo, forceRefresh = advance.isCompleted)
        }
    }
    nextEpisodeAutoPlayJob?.start()
}

private fun PlayerRuntimeController.playNextCloudLibraryFile(
    nextVideo: Video,
    userInitiated: Boolean
) {
    val playbackContext = cloudPlaybackContext ?: return
    val nextFile = playbackContext.nextFile ?: return
    val nextInfo = _uiState.value.nextEpisode ?: return
    _uiState.update {
        it.copy(postPlayMode = PostPlayMode.AutoPlay(nextEpisode = nextInfo, searching = true))
    }

    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = scope.launch {
        try {
            when (val result = withTimeoutOrNull(CLOUD_LIBRARY_AUTO_NEXT_TIMEOUT_MS) {
                cloudLibraryRepository.resolvePlayback(playbackContext.item, nextFile)
            }) {
                is com.nuvio.tv.core.cloud.CloudLibraryPlaybackResult.Success -> {
                    val filename = result.filename ?: nextFile.name
                    val stream = Stream(
                        name = playbackContext.item.providerName,
                        title = filename,
                        description = playbackContext.item.name,
                        url = result.url,
                        ytId = null,
                        infoHash = null,
                        fileIdx = null,
                        externalUrl = null,
                        behaviorHints = com.nuvio.tv.domain.model.StreamBehaviorHints(
                            notWebReady = null,
                            bingeGroup = null,
                            countryWhitelist = null,
                            proxyHeaders = null,
                            videoSize = result.videoSizeBytes ?: nextFile.sizeBytes,
                            filename = filename
                        ),
                        addonName = playbackContext.item.providerName,
                        addonLogo = null
                    )
                    val advancedContext = playbackContext.advanceTo(nextFile)
                    cloudSessionToken?.let { cloudPlaybackSessionStore.update(it, advancedContext) }
                    cloudPlaybackContext = advancedContext
                    _uiState.update { it.copy(title = filename) }
                    switchToEpisodeStream(
                        stream = stream,
                        forcedTargetVideo = nextVideo,
                        isAutoPlay = !userInitiated
                    )
                }
                else -> {
                    _uiState.update {
                        it.copy(
                            postPlayMode = null,
                            postPlayDismissedForCurrentEpisode = true,
                            error = context.getString(com.nuvio.tv.R.string.cloud_library_play_failed)
                        )
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            _uiState.update {
                it.copy(
                    postPlayMode = null,
                    postPlayDismissedForCurrentEpisode = true,
                    error = context.getString(com.nuvio.tv.R.string.cloud_library_play_failed)
                )
            }
        }
    }
}

private fun List<AddonStreams>.withoutAddonsWhenContinuingPlugin(bingeGroup: String?): List<AddonStreams> {
    if (scraperIdFromPluginBingeGroup(bingeGroup) == null) return this
    return mapNotNull { group ->
        val streams = group.streams.filter { stream ->
            scraperIdFromPluginBingeGroup(stream.behaviorHints?.bingeGroup) != null
        }
        if (streams.isEmpty()) null else group.copy(streams = streams)
    }
}
