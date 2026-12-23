package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.player.FilmCutHandoff
import com.nuvio.tv.core.player.FilmCutPlaybackGrant
import com.nuvio.tv.core.player.PlaybackLanguageChoice
import androidx.lifecycle.SavedStateHandle
import org.json.JSONArray
import java.net.URLDecoder

internal data class PlayerNavigationArgs(
    val streamUrl: String,
    val title: String,
    val streamName: String?,
    val year: String?,
    val headersJson: String?,
    val contentId: String?,
    val contentType: String?,
    val contentName: String?,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val videoId: String?,
    val initialSeason: Int?,
    val initialEpisode: Int?,
    val initialEpisodeTitle: String?,
    val bingeGroup: String?,
    val filename: String?,
    val videoHash: String?,
    val videoSize: Long?,
    val runtimeMinutes: Int?,
    val startFromBeginning: Boolean,
    val addonName: String?,
    val addonLogo: String?,
    val streamDescription: String?,
    val infoHash: String?,
    val fileIdx: Int?,
    val sourcesJson: String?,
    val contentLanguage: String?,
    val cloudSessionToken: String?,
    val rememberedAudioLanguage: String?,
    val rememberedAudioName: String?,
    val launchStartedAtMs: Long?,
    val profileId: Int?,
    val audioDelayMs: Int? = null,
    val audioDelayLanguage: String? = null,
    val languageChoice: PlaybackLanguageChoice = PlaybackLanguageChoice.DEFAULT,
    val sourceSelectedAutomatically: Boolean = false,
    val filmCutRequestId: String? = null,
    val filmCutRouteLanguage: String? = null,
    val cinemaRequestId: String? = null
) {
    val hasCinemaRoute: Boolean get() = cinemaRequestId != null
    val hasRestrictedFilmCut: Boolean get() = filmCutRequestId != null
    val allowsSharedTimeline: Boolean get() = !hasRestrictedFilmCut

    fun claimFilmCut(handoff: FilmCutHandoff, activeProfileId: Int, profileRevision: Long): FilmCutPlaybackGrant? {
        val requestId = filmCutRequestId ?: return null
        return handoff.claim(requestId) { grant ->
            contentType.equals("movie", ignoreCase = true) && profileId == activeProfileId &&
                initialSeason == null && initialEpisode == null && cloudSessionToken == null &&
                grant.matches(profileId, profileRevision, contentId, videoId, filmCutRouteLanguage, streamUrl)
        }
    }

    fun claimCinema(activeOwner: Int, revision: Long, ready: Boolean): com.nuvio.tv.core.player.CinemaPlayerGrant? {
        val token = cinemaRequestId ?: return null
        return com.nuvio.tv.core.player.cinemaPlayerHandoff.claim(token) { grant ->
            !hasRestrictedFilmCut && sourceSelectedAutomatically && cloudSessionToken == null &&
                grant.matches(profileId, activeOwner, revision, ready, contentId, videoId, languageChoice, streamUrl)
        }
    }

    val torrentTrackers: List<String>
        get() {
            val json = sourcesJson ?: return emptyList()
            return try {
                val arr = JSONArray(json)
                (0 until arr.length())
                    .mapNotNull { arr.optString(it) }
                    .filter { it.startsWith("tracker:") }
                    .map { it.removePrefix("tracker:") }
            } catch (_: Exception) {
                emptyList()
            }
        }

    companion object {
        fun from(savedStateHandle: SavedStateHandle): PlayerNavigationArgs {
            fun decodedOrNull(key: String): String? {
                val value = savedStateHandle.get<String>(key) ?: return null
                if (value.isEmpty()) return null
                // Stream metadata occasionally contains stray `%` or malformed escapes
                // Fall back to the raw value rather
                // than crashing the player on launch.
                return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
            }

            return PlayerNavigationArgs(
                streamUrl = savedStateHandle.get<String>("streamUrl") ?: "",
                title = decodedOrNull("title") ?: "",
                streamName = decodedOrNull("streamName"),
                year = decodedOrNull("year"),
                headersJson = decodedOrNull("headers"),
                // NavController already decodes these IDs.
                contentId = savedStateHandle.get<String>("contentId")?.takeIf { it.isNotEmpty() },
                contentType = savedStateHandle.get<String>("contentType")?.takeIf { it.isNotEmpty() },
                contentName = decodedOrNull("contentName"),
                poster = decodedOrNull("poster"),
                backdrop = decodedOrNull("backdrop"),
                logo = decodedOrNull("logo"),
                videoId = savedStateHandle.get<String>("videoId")?.takeIf { it.isNotEmpty() },
                initialSeason = savedStateHandle.get<String>("season")?.toIntOrNull(),
                initialEpisode = savedStateHandle.get<String>("episode")?.toIntOrNull(),
                initialEpisodeTitle = decodedOrNull("episodeTitle"),
                bingeGroup = savedStateHandle.get<String>("bingeGroup")?.takeIf { it.isNotEmpty() },
                filename = decodedOrNull("filename"),
                videoHash = savedStateHandle.get<String>("videoHash")?.takeIf { it.isNotEmpty() },
                videoSize = savedStateHandle.get<String>("videoSize")?.toLongOrNull(),
                runtimeMinutes = savedStateHandle.get<String>("runtimeMinutes")?.toIntOrNull(),
                startFromBeginning = savedStateHandle.get<String>("startFromBeginning")?.toBooleanStrictOrNull() == true,
                addonName = decodedOrNull("addonName"),
                addonLogo = decodedOrNull("addonLogo"),
                streamDescription = decodedOrNull("streamDescription"),
                infoHash = savedStateHandle.get<String>("infoHash")?.takeIf { it.isNotEmpty() },
                fileIdx = savedStateHandle.get<String>("fileIdx")?.toIntOrNull(),
                sourcesJson = decodedOrNull("sources"),
                contentLanguage = decodedOrNull("contentLanguage"),
                cloudSessionToken = decodedOrNull("cloudSessionToken"),
                rememberedAudioLanguage = decodedOrNull("rememberedAudioLanguage"),
                rememberedAudioName = decodedOrNull("rememberedAudioName"),
                launchStartedAtMs = savedStateHandle.get<String>("launchStartedAtMs")?.toLongOrNull(),
                profileId = savedStateHandle.get<String>("profileId")?.toIntOrNull(),
                audioDelayMs = savedStateHandle.get<String>("audioDelayMs")?.toIntOrNull(),
                audioDelayLanguage = decodedOrNull("audioDelayLanguage"),
                languageChoice = PlaybackLanguageChoice.fromRoute(savedStateHandle.get<String>("languageChoice"))
                    ?: PlaybackLanguageChoice.DEFAULT,
                sourceSelectedAutomatically = savedStateHandle.get<String>("autoPlayNav")?.toBooleanStrictOrNull() == true,
                filmCutRequestId = savedStateHandle.get<String>("filmCutRequest"),
                filmCutRouteLanguage = savedStateHandle.get<String>("languageChoice"),
                cinemaRequestId = savedStateHandle.get<String>("cinemaRequest")
            )
        }
    }
}
