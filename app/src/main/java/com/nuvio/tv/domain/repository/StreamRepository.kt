package com.nuvio.tv.domain.repository

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import kotlinx.coroutines.flow.Flow

interface StreamRepository {
    /** Opt-in source metadata search. No local plugin execution, provider checks, resolve or media I/O. */
    fun getStreamsForPrefetch(
        type: String, videoId: String, season: Int?, episode: Int?, expectedConfiguration: String? = null
    ): Flow<NetworkResult<List<AddonStreams>>> = kotlinx.coroutines.flow.emptyFlow()

    /** Local hashed configuration; unknown provenance is never playback-complete. */
    suspend fun prefetchConfigurationToken(type: String, videoId: String, season: Int?, episode: Int?): String? = null

    /** Local admission check: can a metadata-only result stand in for a normal source search? */
    suspend fun canReusePrefetch(
        type: String, videoId: String, season: Int?, episode: Int?, groups: List<AddonStreams>
    ): Boolean = false

    /** Suspends local plugin work while playback owns the device, then resumes the same search. */
    fun setLocalPluginSearchPaused(paused: Boolean)

    /** Every add-on and server of the running search has answered; only local plugins are still out (or paused). */
    fun sourcesAnsweredExceptPlugins(type: String, videoId: String, season: Int?, episode: Int?): Boolean = false

    /**
     * Fetches streams from all installed addons for a given video ID
     * @param type The content type (movie, series, etc.)
     * @param videoId The video ID (for movies: IMDB ID, for series: IMDB_ID:season:episode)
     * @param season Optional season number for TV shows (used by local plugins)
     * @param episode Optional episode number for TV shows (used by local plugins)
     * @return Flow of AddonStreams grouped by addon
     */
    fun getStreamsFromAllAddons(
        type: String,
        videoId: String,
        season: Int? = null,
        episode: Int? = null,
        forceRefresh: Boolean = false,
        priorityBingeGroup: String? = null,
        preferredPluginOnly: Boolean = false,
        continuePluginOnly: Boolean = false
    ): Flow<NetworkResult<List<AddonStreams>>>

    /**
     * Returns streams a recent search already holds for this video, including a plugin
     * continuation stored under a different search mode. Never starts a search.
     */
    suspend fun getCachedStreamsFromAllAddons(
        type: String,
        videoId: String,
        season: Int? = null,
        episode: Int? = null
    ): List<AddonStreams>?

    /**
     * Fetches streams from a specific addon.
     *
     * Takes the installed [Addon] rather than a bare base URL so the display name and logo
     * stamped onto the returned streams come from the manifest already held in memory.
     *
     * @param addon The installed addon to query
     * @param type The content type
     * @param videoId The video ID
     * @return NetworkResult containing list of streams
     */
    suspend fun getStreamsFromAddon(
        addon: Addon,
        type: String,
        videoId: String
    ): NetworkResult<List<Stream>>
}
