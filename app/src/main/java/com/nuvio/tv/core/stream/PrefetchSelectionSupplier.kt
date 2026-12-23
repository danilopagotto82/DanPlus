package com.nuvio.tv.core.stream

import com.nuvio.tv.core.player.AutoPlaySelection
import com.nuvio.tv.core.player.CinemaPreferences
import com.nuvio.tv.core.player.automaticEntry
import com.nuvio.tv.core.player.PrefetchedSelection
import com.nuvio.tv.core.player.SelectionSnapshot
import com.nuvio.tv.core.player.StreamAutoPlaySelector
import com.nuvio.tv.core.player.confirmedCinemaCache
import com.nuvio.tv.data.local.BingeGroupCacheDataStore
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.repository.AddonRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

internal data class PrefetchOwner(val id: Int, val revision: Long, val generation: Long, val stableId: String?) {
    fun current(profiles: com.nuvio.tv.core.profile.ProfileManager): Boolean =
        profiles.activeProfileReady.value && profiles.activeProfileId.value == id &&
            profiles.profileSelectionRevision.value == revision &&
            profiles.profileHistoryGenerationChanges.value == generation &&
            profiles.activeProfile?.let { it.id == id && it.serverProfileId == stableId } == true

    companion object {
        fun capture(profiles: com.nuvio.tv.core.profile.ProfileManager, requested: Int?): PrefetchOwner? {
            val revision = profiles.profileSelectionRevision.value
            val active = profiles.activeProfile ?: return null
            if (requested != null && requested != active.id) return null
            return PrefetchOwner(active.id, revision, profiles.profileHistoryGenerationChanges.value,
                active.serverProfileId).takeIf { it.current(profiles) }
        }
    }
}

/** Local ranking of already obtained source metadata; never resolves or opens media. */
@Singleton
class PrefetchSelectionSupplier @Inject constructor(
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val addonRepository: AddonRepository,
    private val bingeGroupCacheDataStore: BingeGroupCacheDataStore,
    private val debridSettingsDataStore: DebridSettingsDataStore,
    private val streamBadgePresentation: com.nuvio.tv.core.streams.StreamBadgePresentation,
    private val serverStreams: com.nuvio.tv.data.mediaserver.ServerStreams,
    private val cinemaSettingsStore: com.nuvio.tv.data.local.CinemaSettingsStore? = null,
    private val profileManager: com.nuvio.tv.core.profile.ProfileManager? = null
) {

    /** Cache the local winner and its settings snapshot for validation at the Play press. */
    suspend fun rankForPrefetch(
        groups: List<AddonStreams>,
        contentId: String?,
        season: Int?,
        episode: Int?,
        bingeOverride: String? = null,
        type: String? = null,
        videoId: String? = null,
        profileId: Int? = null,
        contentName: String? = null,
        expectedLanguage: com.nuvio.tv.core.player.PlaybackLanguageChoice? = null,
        cinemaPreview: Boolean = false
    ): PrefetchedSelection? {
        if (!groups.any { it.streams.isNotEmpty() }) return null
        val profiles = profileManager
        val owner = if (com.nuvio.tv.core.player.CINEMA_AUTOMATIC_HOMOLOGATED) {
            PrefetchOwner.capture(profiles ?: return null, profileId) ?: return null
        } else null
        val cinema = owner?.let { current ->
            val store = cinemaSettingsStore ?: return null
            store.automaticEntryPreferences(current.id)
        }
        if (cinema != null && !cinemaPreview) return null
        val saved = if (profileId == null) playerSettingsDataStore.playerSettings.first()
        else playerSettingsDataStore.playerSettingsForProfile(profileId).first()
        val asking = saved.askPlaybackLanguage || (cinema != null && !saved.preferredSessionLanguage.usesSessionTracks)
        val settings = if (asking) {
            val preferred = saved.previewSessionLanguage.takeIf { it.usesSessionTracks && it == expectedLanguage }
                ?: return null
            saved.copy(preferredSessionLanguage = preferred)
        } else saved
        if (cinema == null && settings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL) return null
        if (cinema != null && !settings.preferredSessionLanguage.usesSessionTracks) return null
        if (settings.preferredSessionLanguage.usesSessionTracks &&
            (profileId == null || contentName.isNullOrBlank() || expectedLanguage != settings.preferredSessionLanguage)) return null
        if (expectedLanguage != null && expectedLanguage != settings.preferredSessionLanguage) return null
        val preferredServerNames = if (cinema == null && type != null && videoId != null) {
            serverStreams.preferredSourceNames(type, videoId)
        } else {
            emptySet()
        }
        if (owner != null && (profiles == null || !owner.current(profiles))) return null
        val ranked = rank(groups, contentId, bingeOverride, preferredServerNames, settings, profileId,
            contentName, cinema, season, episode)
            ?: return null
        if (owner != null && (profiles == null || !owner.current(profiles) ||
                cinemaSettingsStore?.automaticEntryPreferences(owner.id) != cinema || !owner.current(profiles))) return null
        return ranked
    }

    internal fun automaticCinema(profileId: Int): kotlinx.coroutines.flow.Flow<CinemaPreferences?> =
        if (com.nuvio.tv.core.player.CINEMA_AUTOMATIC_HOMOLOGATED)
            cinemaSettingsStore?.preferences(profileId)?.map { it.automaticEntry() } ?: flowOf(null)
        else flowOf(null)

    internal suspend fun previewPreferences(profileId: Int): com.nuvio.tv.domain.model.DebridStreamPreferences =
        debridSettingsDataStore.settingsForProfile(profileId).first().streamPreferences

    internal suspend fun rankedSignal(key: String, selection: PrefetchedSelection): SourcePrefetchSignal {
        val preferences = selection.snapshot.preferences
        return SourcePrefetchSignal(
            uiKey = key,
            phase = SourcePrefetchPhase.RANKED,
            facts = preferences?.let {
                com.nuvio.tv.core.debrid.DirectDebridStreamFilter.factsFor(selection.winner, it)
            },
            badges = streamBadgePresentation.badgesFor(selection.winner).map { it.copy(imageURL = "") },
            fileSizeBytes = com.nuvio.tv.core.debrid.StreamTextSizeParser.effectiveSizeBytes(selection.winner)?.takeIf { it > 0 },
            confirmedCache = selection.winner.confirmedCinemaCache()
        )
    }

    /**
     * Every input is read HERE and snapshotted; the stream screen compares its
     * own snapshot before consuming the winner, so a setting that moved in
     * between discards the cached pick rather than acting on a stale one.
     *
     * The ordering step is not optional: StreamQualityRank.rank is a stable
     * sort, so incoming order decides ties. Ranking the raw scrape output would
     * break ties differently from the presented list.
     */
    private suspend fun rank(
        groups: List<AddonStreams>,
        contentId: String?,
        bingeOverride: String?,
        preferredServerNames: Set<String>,
        settings: com.nuvio.tv.data.local.PlayerSettings,
        profileId: Int?,
        contentName: String?,
        cinema: CinemaPreferences?,
        season: Int?,
        episode: Int?
    ): PrefetchedSelection? {
        val installedAddonOrder = addonRepository.getInstalledAddons()
            .first()
            .enabledAddons()
            .map { it.displayName }

        // A caller that KNOWS the group the press will prefer supplies
        // it. The binge lookahead does -- it is running inside the playback
        // whose group the next-episode path will match against -- and
        // without it the two disagree whenever Prefer Binge Group is on and
        // Reuse Binge Group is off. The lookahead then pre-resolves a
        // different stream from the one the press selects, so the press
        // misses DirectDebridResolver's cache and the prewarm warms the
        // wrong node, costing seconds. The cache-backed derivation stays the
        // default for the three callers with no playback in progress.
        val preferredBingeGroup = if (cinema != null) null else bingeOverride ?: if (
            settings.streamAutoPlayPreferBingeGroupForNextEpisode &&
            settings.streamAutoPlayReuseBingeGroup
        ) {
            contentId?.let { bingeGroupCacheDataStore.get(it) }
        } else {
            null
        }

        val preferences = (if (profileId == null) debridSettingsDataStore.settings
            else debridSettingsDataStore.settingsForProfile(profileId)).first().streamPreferences

        val inputs = AutoPlaySelection.Inputs(
            mode = if (cinema == null) settings.streamAutoPlayMode else StreamAutoPlayMode.QUALITY_RANK,
            regexPattern = settings.streamAutoPlayRegex,
            source = settings.streamAutoPlaySource,
            installedAddonNames = installedAddonOrder.toSet(),
            selectedAddons = settings.streamAutoPlaySelectedAddons,
            selectedPlugins = settings.streamAutoPlaySelectedPlugins,
            preferredBingeGroup = preferredBingeGroup,
            languageChoice = settings.preferredSessionLanguage,
            contentName = contentName.takeIf { settings.preferredSessionLanguage.usesSessionTracks }
        )

        // Same server order as the stream screen, so a winner ranked here also holds there.
        val ordered = StreamAutoPlaySelector.orderAddonStreams(groups, installedAddonOrder, preferredServerNames)
        val allStreams = ordered.flatMap { it.streams }
        val winner = (if (cinema != null) {
            AutoPlaySelection.selectCinema(allStreams, inputs, preferences, cinema, season = season, episode = episode)
        } else AutoPlaySelection.select(allStreams, inputs, preferences)) ?: return null

        return PrefetchedSelection(
            snapshot = SelectionSnapshot(
                inputs = inputs,
                installedAddonOrder = installedAddonOrder,
                preferences = preferences,
                preferredServerNames = preferredServerNames
            ),
            winner = winner,
            candidates = allStreams
        )
    }
}
