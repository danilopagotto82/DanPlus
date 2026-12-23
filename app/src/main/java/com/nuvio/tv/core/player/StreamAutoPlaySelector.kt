package com.nuvio.tv.core.player

import com.nuvio.tv.core.debrid.DirectDebridStreamFilter
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.indexOfPluginBingeMatch
import com.nuvio.tv.domain.model.scraperIdFromPluginBingeGroup

object StreamAutoPlaySelector {
    internal fun languageEligible(
        streams: List<Stream>, choice: PlaybackLanguageChoice,
        base: DebridStreamPreferences? = null, contentName: String? = null
    ): List<Stream> {
        if (choice != PlaybackLanguageChoice.DUBBED) return streams
        val preferences = choice.sourcePreferences(base ?: DebridStreamPreferences())
        return streams.filter { DirectDebridStreamFilter.passesRequiredAudioFilters(it, preferences, contentName) }
    }

    internal fun matchesLanguage(
        stream: Stream, choice: PlaybackLanguageChoice,
        base: DebridStreamPreferences? = null, contentName: String? = null
    ): Boolean = choice != PlaybackLanguageChoice.DUBBED ||
        DirectDebridStreamFilter.passesRequiredAudioFilters(
            stream, choice.sourcePreferences(base ?: DebridStreamPreferences()), contentName
        )

    fun orderAddonStreams(
        streams: List<AddonStreams>,
        installedOrder: List<String>,
        preferredNames: Set<String> = emptySet()
    ): List<AddonStreams> {
        if (streams.isEmpty()) return streams
        val (servers, rest) = streams.partition { it.addonName in preferredNames || it.isServerGroup() }
        if (servers.isNotEmpty()) {
            val (preferred, others) = servers.partition { it.addonName in preferredNames }
            return preferred + others + orderAddonStreams(rest, installedOrder)
        }

        val addonRankByName = HashMap<String, Int>(installedOrder.size)
        installedOrder.forEachIndexed { index, addonName ->
            if (addonName !in addonRankByName) {
                addonRankByName[addonName] = index
            }
        }

        val (directDebridEntries, remainingEntries) = streams.partition {
            it.streams.any { stream -> stream.isDirectDebrid() }
        }
        if (installedOrder.isEmpty()) return directDebridEntries + remainingEntries
        val (addonEntries, pluginEntries) = remainingEntries.partition { it.addonName in addonRankByName }
        val orderedAddons = addonEntries.sortedBy { addonRankByName.getValue(it.addonName) }
        return directDebridEntries + orderedAddons + pluginEntries
    }

    private fun AddonStreams.isServerGroup(): Boolean = streams.any { it.serverTarget != null }

    private fun isPlayable(stream: Stream): Boolean {
        // External URL streams (e.g. error pages, web links) are not playable.
        if (stream.isExternal()) return false
        if (stream.serverTarget != null) return true
        when (stream.debridCacheStatus?.state) {
            StreamDebridCacheState.CHECKING,
            StreamDebridCacheState.NOT_CACHED,
            StreamDebridCacheState.UNKNOWN -> return false
            StreamDebridCacheState.CACHED,
            null -> Unit
        }
        return stream.getStreamUrl() != null ||
            stream.isTorrent() ||
            stream.isDirectDebrid() ||
            // A YouTube id is resolved to a playable URL on the device when the stream is played.
            // Builds without in-app YouTube playback open the watch page instead, an external link.
            (AppFeaturePolicy.inAppTrailerPlaybackEnabled && stream.youTubeIdToResolve() != null)
    }

    /**
     * The best playable stream of the release [nextFilename] names, from any add-on, and only
     * from [bingeGroup] when one is given. Several add-ons can list the same file, so the matches
     * are ranked rather than taken in list order.
     */
    fun selectByFilename(
        streams: List<Stream>,
        nextFilename: String,
        bingeGroup: String? = null,
        debridStreamPreferences: DebridStreamPreferences? = null,
        languageChoice: PlaybackLanguageChoice = PlaybackLanguageChoice.DEFAULT,
        contentName: String? = null
    ): Stream? {
        val matches = languageEligible(streams, languageChoice, debridStreamPreferences, contentName).filter { stream ->
            !stream.isExternal() &&
                (bingeGroup == null || stream.behaviorHints?.bingeGroup == bingeGroup) &&
                FilenameEpisodeMatcher.matches(stream.behaviorHints?.filename, nextFilename) &&
                isPlayable(stream)
        }
        return rankCacheFirst(matches, debridStreamPreferences, languageChoice, contentName).firstOrNull()
    }

    /**
     * Exact binge group for addons. For a local plugin, the stream whose identity tokens
     * still match after the next episode's own shared words are removed.
     * Only playable streams are considered, matching the autoplay selector.
     */
    fun selectBingeGroupMatch(streams: List<Stream>, targetBingeGroup: String): Stream? {
        if (targetBingeGroup.isBlank()) return null
        val playableStreams = streams.filter { !it.isExternal() && isPlayable(it) }
        if (playableStreams.isEmpty()) return null

        val exact = playableStreams.firstOrNull { it.behaviorHints?.bingeGroup == targetBingeGroup }
        if (exact != null) return exact
        if (scraperIdFromPluginBingeGroup(targetBingeGroup) == null) return null

        val index = indexOfPluginBingeMatch(
            targetBingeGroup,
            playableStreams.map { it.behaviorHints?.bingeGroup }
        )
        return index?.let { playableStreams[it] }
    }

    /**
     * Filename and info-hash binge matches run as soon as a stream arrives, before a
     * torrent's debrid check finishes. Addon groups stay an exact string and are not
     * required to be playable yet. Plugin groups fall back to identity tokens, and
     * that fallback only considers streams that are already playable.
     */
    fun selectEarlyBingeGroupMatch(streams: List<Stream>, targetBingeGroup: String): Stream? {
        if (targetBingeGroup.isBlank()) return null
        val visible = streams.filter { !it.isExternal() }
        val exact = visible.firstOrNull { it.behaviorHints?.bingeGroup == targetBingeGroup }
        if (exact != null) return exact
        if (scraperIdFromPluginBingeGroup(targetBingeGroup) == null) return null
        return selectBingeGroupMatch(visible, targetBingeGroup)
    }

    fun selectAutoPlayStream(
        streams: List<Stream>,
        mode: StreamAutoPlayMode,
        regexPattern: String,
        source: StreamAutoPlaySource,
        installedAddonNames: Set<String>,
        selectedAddons: Set<String>,
        selectedPlugins: Set<String>,
        preferredBingeGroup: String? = null,
        preferBingeGroupInSelection: Boolean = false,
        bingeGroupOnly: Boolean = false,
        debridStreamPreferences: DebridStreamPreferences? = null,
        languageChoice: PlaybackLanguageChoice = PlaybackLanguageChoice.DEFAULT,
        contentName: String? = null,
        selectedFilmCut: String? = null,
        strictCinema: Boolean = false
    ): Stream? {
        val eligible = languageEligible(streams, languageChoice, debridStreamPreferences, contentName)
        if (eligible.isEmpty()) return null

        val effectiveSource = if (!AppFeaturePolicy.pluginsEnabled && source == StreamAutoPlaySource.ENABLED_PLUGINS_ONLY) {
            StreamAutoPlaySource.INSTALLED_ADDONS_ONLY
        } else {
            source
        }

        val sourceScopedStreams = when (effectiveSource) {
            StreamAutoPlaySource.ALL_SOURCES -> eligible
            StreamAutoPlaySource.INSTALLED_ADDONS_ONLY -> eligible.filter { it.serverTarget != null || it.addonName in installedAddonNames }
            StreamAutoPlaySource.ENABLED_PLUGINS_ONLY -> eligible.filter { it.addonName !in installedAddonNames }
        }
        val candidateStreams = sourceScopedStreams.filter { stream ->
            val isAddonStream = stream.addonName in installedAddonNames
            if (stream.serverTarget != null) {
                true
            } else if (isAddonStream) {
                selectedAddons.isEmpty() || stream.addonName in selectedAddons
            } else {
                selectedPlugins.isEmpty() || stream.addonName in selectedPlugins
            }
        }
        if (strictCinema) {
            if (mode != StreamAutoPlayMode.QUALITY_RANK || selectedFilmCut != null) return null
            return rankCacheFirst(candidateStreams.filter { cinemaTransportAllowed(it) },
                debridStreamPreferences, languageChoice, contentName).firstOrNull()
        }
        if (selectedFilmCut != null) {
            val cut = FilmCut.entries.firstOrNull { it.name == selectedFilmCut } ?: return null
            if (mode == StreamAutoPlayMode.MANUAL) return null
            val configured = debridStreamPreferences ?: DebridStreamPreferences()
            val effective = languageChoice.sourcePreferences(configured)
            val scoped = FilmCutPolicy.eligible(candidateStreams, cut) { it.filmCutEvidence(contentName) }
                .filter {
                    val needsCache = it.isTorrent() || it.clientResolve?.type.equals("debrid", ignoreCase = true)
                    isPlayable(it) && (!needsCache || it.confirmedCinemaCache()) &&
                        DirectDebridStreamFilter.passesCinemaConstraints(it, configured) &&
                        DirectDebridStreamFilter.passesCinemaConstraints(it, effective)
                }
            val group = preferredBingeGroup?.trim()?.takeIf { it.isNotEmpty() }
            val matches = if (preferBingeGroupInSelection && group != null)
                scoped.filter { it.behaviorHints?.bingeGroup == group } else emptyList()
            // Regex remains a hard constraint even for a stored group.
            fun choose(pool: List<Stream>): Stream? {
                val allowed = if (mode == StreamAutoPlayMode.REGEX_MATCH) filterByAutoPlayRegex(pool, regexPattern) else pool
                return rankCacheFirst(allowed, debridStreamPreferences, languageChoice, contentName).firstOrNull()
            }
            if (bingeGroupOnly) return choose(matches)
            return choose(matches.filter { it.confirmedCinemaCache() })
                ?: choose(scoped.filter { it.confirmedCinemaCache() })
                ?: choose(matches) ?: choose(scoped)
        }

        // Binge group matching takes priority over mode and source filters — even in MANUAL mode,
        // a persisted binge group should auto-play without showing the picker.
        // Search ALL streams, not just candidateStreams, since binge group reuse should
        // not be limited by autoplay source/addon selection filters. An installed-addons-only
        // filter would otherwise drop a plugin result set and open the sidebar.
        val targetBingeGroup = preferredBingeGroup?.trim().orEmpty()
        if (preferBingeGroupInSelection && targetBingeGroup.isNotEmpty()) {
            val bingeGroupMatches = eligible.filter { stream ->
                !stream.isExternal() &&
                    stream.behaviorHints?.bingeGroup == targetBingeGroup &&
                    isPlayable(stream)
            }
            val bingeGroupMatch = if (mode == StreamAutoPlayMode.QUALITY_RANK && bingeGroupMatches.size > 1) {
                rankCacheFirst(bingeGroupMatches, debridStreamPreferences, languageChoice, contentName).firstOrNull()
            } else {
                selectBingeGroupMatch(eligible, targetBingeGroup)
            }
            if (bingeGroupMatch != null) return bingeGroupMatch
            // When bingeGroupOnly is set (MANUAL mode with only binge-group
            // preference enabled), don't fall back to a non-matching stream —
            // return null so the caller shows the stream picker instead.
            if (bingeGroupOnly) return null
        }

        if (bingeGroupOnly) return null

        if (candidateStreams.isEmpty()) return null

        if (mode == StreamAutoPlayMode.MANUAL) return null

        return selectByMode(candidateStreams, mode, regexPattern, debridStreamPreferences, languageChoice, contentName)
    }

    private fun rankCacheFirst(streams: List<Stream>, preferences: DebridStreamPreferences?,
                               choice: PlaybackLanguageChoice, contentName: String?): List<Stream> =
        StreamQualityRank.rank(streams, preferences, choice, contentName).let { ranked ->
            if (preferences?.preferConfirmedCache == false) ranked
            else FilmCutPolicy.preferConfirmedCache(ranked) { it.confirmedCinemaCache() }
        }

    private fun selectByMode(
        candidateStreams: List<Stream>,
        mode: StreamAutoPlayMode,
        regexPattern: String,
        debridStreamPreferences: DebridStreamPreferences?,
        languageChoice: PlaybackLanguageChoice,
        contentName: String?
    ): Stream? {
        return when (mode) {
            StreamAutoPlayMode.MANUAL -> null
            StreamAutoPlayMode.FIRST_STREAM -> candidateStreams.firstOrNull { isPlayable(it) }
            StreamAutoPlayMode.QUALITY_RANK ->
                rankCacheFirst(candidateStreams.filter { isPlayable(it) }, debridStreamPreferences, languageChoice, contentName).firstOrNull()
            StreamAutoPlayMode.REGEX_MATCH -> filterByAutoPlayRegex(candidateStreams, regexPattern).firstOrNull()
        }
    }

    internal fun filterByAutoPlayRegex(candidateStreams: List<Stream>, regexPattern: String): List<Stream> {
        val pattern = regexPattern.trim()

        // Try to compile the user regex
        val userRegex = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()
        if (userRegex == null) return emptyList()

        // Auto-extract exclusion patterns from negative lookaheads
        val exclusionMatches = Regex("\\(\\?![^)]*?\\(([^)]+)\\)").findAll(pattern)

        val exclusionWords = exclusionMatches
            .flatMap { match -> match.groupValues[1].split("|") }
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()

        val excludeRegex = if (exclusionWords.isNotEmpty()) {
            runCatching { Regex("\\b(${exclusionWords.joinToString("|")})\\b", RegexOption.IGNORE_CASE) }
                .getOrElse { return emptyList() }
        } else null

        return candidateStreams.filter { stream ->
            if (!isPlayable(stream)) return@filter false

            val searchableText = buildString {
                append(stream.addonName).append(' ')
                append(stream.name.orEmpty()).append(' ')
                append(stream.title.orEmpty()).append(' ')
                append(stream.description.orEmpty()).append(' ')
                append(stream.getStreamUrl().orEmpty())
                if (stream.isTorrent()) append(' ').append(stream.infoHash.orEmpty())
                if (stream.serverTarget != null) append(' ').append(stream.behaviorHints?.filename.orEmpty())
            }

            // Must match include pattern
            if (!userRegex.containsMatchIn(searchableText)) return@filter false

            // Must NOT match exclusion pattern
            if (excludeRegex != null && excludeRegex.containsMatchIn(searchableText)) {
                return@filter false
            }

            true
        }
    }

}
