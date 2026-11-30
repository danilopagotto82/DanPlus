package com.nuvio.tv.ui.screens.player

import android.widget.Toast
import com.nuvio.tv.R
import com.nuvio.tv.core.player.AutoPlaySelection
import com.nuvio.tv.core.player.CinemaAutoRecommendation
import com.nuvio.tv.core.player.CinemaNetworkProbe
import com.nuvio.tv.core.player.CinemaSelectionMode
import com.nuvio.tv.core.player.CinemaCandidate
import com.nuvio.tv.core.player.CinemaContinuation
import com.nuvio.tv.core.player.CinemaDevice
import com.nuvio.tv.core.player.CinemaLanguage
import com.nuvio.tv.core.player.CinemaTarget
import com.nuvio.tv.data.local.PersistedTrackPreference
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.domain.model.Video
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

internal fun PlayerRuntimeController.cinemaTarget(videoId: String, season: Int?, episode: Int?) =
    CinemaTarget(contentId, videoId, season, episode, year?.toIntOrNull(), contentLanguage)

internal suspend fun PlayerRuntimeController.cinemaContinuation(
    target: CinemaTarget,
    settings: PlayerSettings,
    installedAddonNames: Set<String>,
    preferredBingeGroup: String? = null
): CinemaContinuation? {
    val intent = cinemaIntent ?: return null
    val preferences = cinemaSettingsStore.preferences(profileId).first().takeIf { it.enabled } ?: return null
    val device = withContext(Dispatchers.Default) { CinemaDevice.capture(context) }
    val sample = if (preferences.selectionMode == CinemaSelectionMode.AUTOMATIC) CinemaNetworkProbe.cached(context) else null
    val effective = CinemaAutoRecommendation.effective(preferences, device, sample)
    return CinemaContinuation(
        target,
        AutoPlaySelection.Inputs(
            settings.streamAutoPlayMode, settings.streamAutoPlayRegex, settings.streamAutoPlaySource,
            installedAddonNames, settings.streamAutoPlaySelectedAddons, settings.streamAutoPlaySelectedPlugins,
            preferredBingeGroup
        ),
        debridSettingsDataStore.settings.first().streamPreferences,
        effective, device, intent.language, CinemaAutoRecommendation.reliableSpeed(sample)
    )
}

internal fun PlayerRuntimeController.useCinemaTracks(candidate: CinemaCandidate?) {
    if (candidate == null && cinemaTrackPreference == null) return
    cinemaTrackPreference = candidate?.let { cinemaPlaybackTracks(it.audioLanguage, it.embeddedSubtitle, it.sidecar) }
    persistedTrackPreference = null
    loadedTrackPreference = null
    if (candidate != null && candidate.language != cinemaIntent?.language) {
        val message = if (candidate.language == CinemaLanguage.DUBBED) R.string.cinema_continuing_dubbed
        else R.string.cinema_continuing_subtitled
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}

internal fun cinemaPlaybackTracks(audio: String, embedded: Boolean, sidecar: Subtitle?) = PersistedTrackPreference(
    subtitleType = when {
        embedded -> "INTERNAL"
        sidecar != null -> "ADDON"
        else -> null
    },
    subtitleLanguage = if (embedded) "pt-BR" else sidecar?.lang,
    subtitleName = null, subtitleTrackId = null,
    subtitleIsForced = false.takeIf { embedded },
    addonSubtitleId = sidecar?.id, addonSubtitleUrl = sidecar?.url, addonSubtitleAddonName = sidecar?.addonName,
    audioLanguage = audio, audioName = null, audioTrackId = null
)

internal fun PlayerRuntimeController.showCinemaEpisodePicker(video: Video, forceRefresh: Boolean) {
    showEpisodeStreamPicker(video, forceRefresh)
    Toast.makeText(context, R.string.cinema_no_match, Toast.LENGTH_SHORT).show()
}

internal fun PlayerRuntimeController.cancelCinemaSelection() {
    cancelSourceSelectionForProfileChange()
    cancelNextEpisodePreload()
    com.nuvio.tv.core.stream.StreamPrefetchCache.cancelPending()
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    episodeStreamsScope?.cancel()
    episodeStreamsScope = null
    episodeStreamsJob = null
    debridResolveJob?.cancel()
    debridResolveJob = null
    _uiState.update { state ->
        state.copy(postPlayMode = null, isLoadingEpisodeStreams = false, isLoadingSourceStreams = false)
    }
}
