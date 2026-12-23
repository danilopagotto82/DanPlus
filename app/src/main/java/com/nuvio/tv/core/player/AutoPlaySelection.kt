package com.nuvio.tv.core.player

import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.Stream

/**
 * The single call site for auto-play selection, so the stream screen, the
 * details-page pre-resolve and the prefetch rank cannot pick differently.
 * A divergent pre-resolve would cost a wasted debrid link on every play.
 *
 * No selection logic lives here: it assembles arguments and delegates to
 * StreamAutoPlaySelector and StreamQualityRank. preferBingeGroupInSelection is
 * derived from [Inputs]; only [bingeGroupOnly] is passed.
 *
 * [debridStreamPreferences] is not part of [Inputs]: callers read it at call
 * time, and a snapshot would change when it is read.
 *
 * Upstream: NuvioMedia/NuvioTV. Licensed under GPL-3.0.
 */
object AutoPlaySelection {

    /**
     * Settings-derived selector inputs, snapshotted once per loadStreams().
     * Every field is already a snapshot in the caller: playerSettings comes
     * from a single .first(), installedAddonOrder from a single
     * getInstalledAddons().first(), and preferredBingeGroup from a single
     * BingeGroupCacheDataStore.get().
     */
    data class Inputs(
        val mode: StreamAutoPlayMode,
        val regexPattern: String,
        val source: StreamAutoPlaySource,
        val installedAddonNames: Set<String>,
        val selectedAddons: Set<String>,
        val selectedPlugins: Set<String>,
        val preferredBingeGroup: String?,
        val languageChoice: PlaybackLanguageChoice = PlaybackLanguageChoice.DEFAULT,
        val contentName: String? = null,
        val selectedFilmCut: String? = null
    )

    /** Strict Cinema admission delegates ranking and source scoping to the existing selector. */
    internal fun selectCinema(
        streams: List<Stream>, inputs: Inputs, preferences: DebridStreamPreferences?,
        cinema: CinemaPreferences,
        delivery: CinemaDeliveryAdvisory? = null,
        season: Int? = null, episode: Int? = null
    ): Stream? {
        if (cinema.automaticEntry(homologated = true) == null || !inputs.languageChoice.usesSessionTracks || inputs.selectedFilmCut != null) return null
        val base = preferences ?: DebridStreamPreferences()
        val effective = inputs.languageChoice.sourcePreferences(base)
        val filter = com.nuvio.tv.core.debrid.DirectDebridStreamFilter
        val ceiling = if (cinema.limitToFullHd || cinema.quality == CinemaQuality.ECONOMY) 1080 else 2160
        val eligible = streams.filter { stream ->
            val facts = filter.factsFor(stream, effective)
            cinemaTransportAllowed(stream, season, episode) &&
                facts.resolution.value in 1..ceiling &&
                facts.quality != com.nuvio.tv.domain.model.DebridStreamQuality.UNKNOWN &&
                (cinema.allowRemux || facts.quality != com.nuvio.tv.domain.model.DebridStreamQuality.BLURAY_REMUX) &&
                filter.passesCinemaConstraints(stream, effective)
        }
        val ranking = if (cinema.quality == CinemaQuality.BALANCED) {
            val web = com.nuvio.tv.domain.model.DebridStreamQuality.WEB_DL
            base.copy(preferredQualities = listOf(web) + base.preferredQualities.filterNot { it == web })
        } else base
        val strictInputs = inputs.copy(mode = StreamAutoPlayMode.QUALITY_RANK, preferredBingeGroup = null)
        val baseline = select(eligible, strictInputs, ranking, strictCinema = true) ?: return null
        // No proven alternative means no change. Never relax admission.
        if (delivery == null || inputs.mode == StreamAutoPlayMode.MANUAL) return baseline
        val alternative = select(delivery.betterDeliveryPool(baseline,eligible), strictInputs, ranking, strictCinema = true)
            ?: return baseline
        return alternative.takeIf { delivery.betterDeliveryPool(baseline,listOf(it)).isNotEmpty() } ?: baseline
    }

    /** A notice describes a selected source, never claims that playback has verified its tracks. */
    internal fun cinemaResolutionDowngrade(
        requested: Stream, selected: Stream, preferences: DebridStreamPreferences
    ): Pair<Int, Int>? {
        val filter = com.nuvio.tv.core.debrid.DirectDebridStreamFilter
        val original = filter.factsFor(requested, preferences).resolution.value
        val actual = filter.factsFor(selected, preferences).resolution.value
        return (original to actual).takeIf {
            original in setOf(2160, 1080) && actual in setOf(1080, 720) && actual < original
        }
    }

    internal data class CinemaFallbackScope(val profileId: Int, val revision: Long, val session: Long)
    internal class CinemaFallbackOffer internal constructor(
        val scope: CinemaFallbackScope, val current: Stream, val candidate: Stream,
        val attempted: Set<String>, val inputs: Inputs, val preferences: DebridStreamPreferences,
        val cinema: CinemaPreferences, val season: Int?, val episode: Int?, val movie: Boolean, val maxAttempts: Int
    )

    /** A displayed offer owns exactly one response, including dismissal. */
    internal class CinemaFallbackAnswer(val offer: CinemaFallbackOffer) {
        private val answer = kotlinx.coroutines.CompletableDeferred<Boolean>()
        fun respond(expected: CinemaFallbackOffer, accepted: Boolean): Boolean =
            expected === offer && answer.complete(accepted)
        fun cancel() { answer.complete(false) }
        suspend fun await(): Boolean = answer.await()
    }

    /** ASK may propose a source, but only explicit confirmation can return a playable candidate. */
    internal fun proposeCinemaFallback(
        scope: CinemaFallbackScope, streams: List<Stream>, current: Stream, attempted: Set<String>,
        inputs: Inputs, preferences: DebridStreamPreferences, cinema: CinemaPreferences,
        season: Int?, episode: Int?, movie: Boolean, maxAttempts: Int
    ): CinemaFallbackOffer? {
        if (cinema.fallback != CinemaFallback.ASK || scope.profileId < 1 || scope.revision < 0 || scope.session < 0) return null
        val candidate = strictCinemaFallbackCandidate(streams, current, attempted, inputs, preferences,
            cinema, season, episode, movie, maxAttempts) ?: return null
        return CinemaFallbackOffer(scope, current, candidate, attempted.toSet(), inputs, preferences,
            cinema, season, episode, movie, maxAttempts)
    }

    /** Re-rank under the live constraints; never consent to a different source than the preview. */
    internal fun confirmCinemaFallback(
        offer: CinemaFallbackOffer, accepted: Boolean, scope: CinemaFallbackScope,
        streams: List<Stream>, current: Stream, attempted: Set<String>, inputs: Inputs,
        preferences: DebridStreamPreferences, cinema: CinemaPreferences,
        season: Int?, episode: Int?, movie: Boolean, maxAttempts: Int
    ): Stream? {
        if (!accepted || cinema.fallback != CinemaFallback.ASK || offer.scope != scope ||
            offer.current != current || offer.attempted != attempted || offer.inputs != inputs ||
            offer.preferences != preferences || offer.cinema != cinema || offer.season != season ||
            offer.episode != episode || offer.movie != movie || offer.maxAttempts != maxAttempts) return null
        return strictCinemaFallbackCandidate(streams, current, attempted, inputs, preferences,
            cinema, season, episode, movie, maxAttempts)?.takeIf { it == offer.candidate }
    }

    /** Reuse the strict admission/ranking policy on a bounded set of untried sources. */
    internal fun selectCinemaFallback(
        streams: List<Stream>, current: Stream, attempted: Set<String>, inputs: Inputs,
        preferences: DebridStreamPreferences, cinema: CinemaPreferences, season: Int?, episode: Int?,
        movie: Boolean, maxAttempts: Int
    ): Stream? {
        if (cinema.fallback != CinemaFallback.AUTOMATIC) return null
        return strictCinemaFallbackCandidate(streams, current, attempted, inputs, preferences,
            cinema, season, episode, movie, maxAttempts)
    }

    private fun strictCinemaFallbackCandidate(
        streams: List<Stream>, current: Stream, attempted: Set<String>, inputs: Inputs,
        preferences: DebridStreamPreferences, cinema: CinemaPreferences, season: Int?, episode: Int?,
        movie: Boolean, maxAttempts: Int
    ): Stream? {
        if (maxAttempts < 1 || attempted.size > maxAttempts) return null
        val failover = com.nuvio.tv.ui.screens.player.SourceFailoverSelection
        val currentKey = failover.failoverKey(current) ?: return null
        val currentDebrid = failover.debridKey(current)
        val currentAddress = failover.addressKey(current.getStreamUrl())
        val cut = if (movie) current.filmCutEvidence(inputs.contentName) else null
        val attemptedSources = streams.filter { failover.failoverKey(it) in attempted }
        val attemptedAddresses = attemptedSources.mapNotNullTo(hashSetOf()) { failover.addressKey(it.getStreamUrl()) }
        val attemptedDebrid = attemptedSources.mapNotNullTo(hashSetOf(), failover::debridKey)
        val facts = com.nuvio.tv.core.debrid.DirectDebridStreamFilter
        val ceiling = facts.factsFor(current, preferences).resolution.value
        val pool = streams.filter { candidate ->
            val key = failover.failoverKey(candidate)
            val address = failover.addressKey(candidate.getStreamUrl())
            val debrid = failover.debridKey(candidate)
            key != null && key != currentKey && key !in attempted &&
                (address == null || (address != currentAddress && address !in attemptedAddresses)) &&
                (debrid == null || (debrid != currentDebrid && debrid !in attemptedDebrid)) &&
                facts.factsFor(candidate, preferences).resolution.value in 1..ceiling &&
                cinemaTransportAllowed(candidate, season, episode) &&
                (!candidate.getStreamUrl().isNullOrBlank() || candidate.isDirectDebrid() || candidate.serverTarget != null) &&
                (cut == null || FilmCutFallbackPolicy.permits(cut, candidate.filmCutEvidence(inputs.contentName)))
        }
        return selectCinema(pool, inputs, preferences, cinema)
    }

    /** Discover only unambiguous cuts which pass the actual selector. On demand, no network. */
    internal fun availableFilmCuts(
        streams: List<Stream>, inputs: Inputs, preferences: DebridStreamPreferences?
    ): List<FilmCut> {
        if (inputs.mode == StreamAutoPlayMode.MANUAL) return emptyList()
        val observed = streams.mapNotNull { stream ->
            stream.filmCutEvidence(inputs.contentName).takeUnless { it.ambiguous }?.cuts?.singleOrNull()
        }.toSet()
        return FilmCut.entries.filter { cut ->
            cut in observed && select(streams, inputs.copy(selectedFilmCut = cut.name, preferredBingeGroup = null), preferences) != null
        }
    }

    /** Final admission of a shortcut or retry. Never relax the requested edition. */
    internal fun admitsExplicitFilmCut(
        stream: Stream, inputs: Inputs, preferences: DebridStreamPreferences?
    ): Boolean = inputs.selectedFilmCut != null &&
        select(listOf(stream), inputs.copy(preferredBingeGroup = null), preferences) != null

    /**
     * Selects the stream to auto-play, or null for the picker.
     *
     * @param bingeGroupOnly when true, a binge-group miss returns null instead
     *   of falling back to the configured mode -- the eager pre-timeout check.
     */
    fun select(
        streams: List<Stream>,
        inputs: Inputs,
        debridStreamPreferences: DebridStreamPreferences?,
        bingeGroupOnly: Boolean = false,
        strictCinema: Boolean = false
    ): Stream? = StreamAutoPlaySelector.selectAutoPlayStream(
        streams = streams,
        mode = inputs.mode,
        regexPattern = inputs.regexPattern,
        source = inputs.source,
        installedAddonNames = inputs.installedAddonNames,
        selectedAddons = inputs.selectedAddons,
        selectedPlugins = inputs.selectedPlugins,
        preferredBingeGroup = inputs.preferredBingeGroup,
        preferBingeGroupInSelection = inputs.preferredBingeGroup != null,
        bingeGroupOnly = bingeGroupOnly,
        debridStreamPreferences = debridStreamPreferences,
        languageChoice = inputs.languageChoice,
        contentName = inputs.contentName,
        selectedFilmCut = inputs.selectedFilmCut,
        strictCinema = strictCinema
    )
}
