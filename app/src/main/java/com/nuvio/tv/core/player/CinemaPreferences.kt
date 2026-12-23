package com.nuvio.tv.core.player

// Release gate: keep the incomplete Cinema flow unavailable until all entry/retry/device gates pass.
internal const val CINEMA_AUTOMATIC_HOMOLOGATED = true

internal enum class CinemaSelectionMode { ADVANCED, AUTOMATIC }
internal enum class CinemaQuality { MAXIMUM, BALANCED, ECONOMY }
internal enum class CinemaLanguage { DUBBED, SUBTITLED }
internal enum class CinemaFallback { MANUAL, ASK, AUTOMATIC }
internal enum class CinemaRemember { PLAYBACK, SERIES, PROFILE }

internal fun CinemaLanguage.alternative() = when (this) {
    CinemaLanguage.DUBBED -> CinemaLanguage.SUBTITLED
    CinemaLanguage.SUBTITLED -> CinemaLanguage.DUBBED
}

internal data class CinemaPlaybackIntent(val language: CinemaLanguage, val profileRevision: Long) {
    fun encode() = "$profileRevision:${language.name}"

    fun owns(profileId: Int, activeProfileId: Int, activeRevision: Long) =
        profileId == activeProfileId && profileRevision == activeRevision

    companion object {
        fun decode(value: String?): CinemaPlaybackIntent? {
            val revision = value?.substringBefore(':')?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val language = CinemaLanguage.entries.firstOrNull { it.name == value.substringAfter(':') } ?: return null
            return CinemaPlaybackIntent(language, revision)
        }
    }
}

internal data class CinemaPreferences(
    val enabled: Boolean = false,
    val quality: CinemaQuality = CinemaQuality.BALANCED,
    val language: CinemaLanguage? = null,
    val fallback: CinemaFallback = CinemaFallback.MANUAL,
    val limitToFullHd: Boolean = false,
    val allowRemux: Boolean = false,
    val selectionMode: CinemaSelectionMode = CinemaSelectionMode.ADVANCED
)

/** Advisory only: a candidate is not authorization to enable arbitrary Remux playback. */
internal enum class CinemaRemuxReadiness {
    NO_ASSESSMENT, RESOLUTION_NOT_PROVEN, FILTER_BLOCKED, NETWORK_UNMEASURED,
    NETWORK_LIMITED, AUDIO_NOT_DETECTED, CANDIDATE
}

internal fun cinemaRemuxReadiness(
    plan: com.nuvio.tv.core.assessment.AssessmentSourcePlan?,
    stability: com.nuvio.tv.core.network.StreamSweepEngine.StabilityAssessment?,
    audio: com.nuvio.tv.core.assessment.AudioTransportEvidence?
): CinemaRemuxReadiness {
    if (plan == null) return CinemaRemuxReadiness.NO_ASSESSMENT
    val remux = com.nuvio.tv.domain.model.DebridStreamQuality.BLURAY_REMUX
    if (remux in plan.before.excludedQualities ||
        (plan.before.requiredQualities.isNotEmpty() && remux !in plan.before.requiredQualities))
        return CinemaRemuxReadiness.FILTER_BLOCKED
    if (com.nuvio.tv.core.assessment.AssessmentSourceField.RESOLUTION !in plan.evaluatedFields ||
        plan.evaluatedResolution != com.nuvio.tv.domain.model.DebridStreamResolution.P2160)
        return CinemaRemuxReadiness.RESOLUTION_NOT_PROVEN
    if (stability == null || !stability.stabilityMeasured)
        return CinemaRemuxReadiness.NETWORK_UNMEASURED
    if (!stability.speedSufficient ||
        stability.status != com.nuvio.tv.core.network.StreamSweepEngine.StabilityStatus.MEASURED_STABLE)
        return CinemaRemuxReadiness.NETWORK_LIMITED
    if (audio == null || (!audio.trueHdSupported && !audio.dtsHdSupported &&
            !audio.verifiedPlaybackTrueHd && !audio.verifiedPlaybackDtsHd))
        return CinemaRemuxReadiness.AUDIO_NOT_DETECTED
    return CinemaRemuxReadiness.CANDIDATE
}

/** Scoped preview, produced only from the current assessment's proven resolution.
 * A 4K sample is not proof that an arbitrary Remux can play reliably.
 */
internal class CinemaPresetProposal private constructor(
    val profileId: Int, val profileRevision: Long,
    val before: CinemaPreferences, val after: CinemaPreferences
) {
    companion object {
        fun fromAssessment(
            profileId: Int, profileRevision: Long, before: CinemaPreferences,
            plan: com.nuvio.tv.core.assessment.AssessmentSourcePlan,
            requested: CinemaQuality
        ): CinemaPresetProposal? {
            if (profileId < 1 || profileRevision < 0 ||
                com.nuvio.tv.core.assessment.AssessmentSourceField.RESOLUTION !in plan.evaluatedFields) return null
            val resolution = plan.evaluatedResolution ?: return null
            val fullHd = com.nuvio.tv.domain.model.DebridStreamResolution.P1080
            val ultraHd = com.nuvio.tv.domain.model.DebridStreamResolution.P2160
            val base = plan.before
            val target = when (requested) {
                CinemaQuality.ECONOMY -> fullHd.takeIf { resolution == fullHd || resolution == ultraHd }
                CinemaQuality.BALANCED -> ultraHd.takeIf { resolution == ultraHd }
                CinemaQuality.MAXIMUM -> null // Remux-specific validation and consent remain a separate gate.
            } ?: return null
            if (target in base.excludedResolutions ||
                (base.requiredResolutions.isNotEmpty() && target !in base.requiredResolutions)) return null
            // Do not propose a configuration that contradicts explicit advanced quality rules.
            val web = com.nuvio.tv.domain.model.DebridStreamQuality.WEB_DL
            if (requested == CinemaQuality.BALANCED &&
                (web in base.excludedQualities || (base.requiredQualities.isNotEmpty() && web !in base.requiredQualities))) return null
            val remux = com.nuvio.tv.domain.model.DebridStreamQuality.BLURAY_REMUX
            if (base.requiredQualities.isNotEmpty() && base.requiredQualities.all { it == remux }) return null
            val after = before.copy(quality = requested, limitToFullHd = target == fullHd, allowRemux = false)
            return CinemaPresetProposal(profileId, profileRevision, before, after)
        }
    }
}

/** In-memory, single-use handoff. A route string alone cannot create a Cinema session. */
internal data class CinemaPlayerGrant(
    val profileId: Int, val intent: CinemaPlaybackIntent, val contentId: String?,
    val videoId: String, val url: String, val settings: CinemaPreferences,
    val inputs: AutoPlaySelection.Inputs,
    val sourcePreferences: com.nuvio.tv.domain.model.DebridStreamPreferences,
    val origin: com.nuvio.tv.domain.model.Stream? = null
) {
    fun matches(owner: Int?, activeOwner: Int, revision: Long, ready: Boolean,
        content: String?, video: String?, language: PlaybackLanguageChoice, address: String): Boolean =
        ready && owner == profileId && intent.owns(profileId, activeOwner, revision) &&
            contentId == content && videoId == video && intent.language.name == language.name &&
            url == address && url.isNotBlank() && videoId.isNotBlank()
}

internal class CinemaPlayerHandoff(private val clockMs: () -> Long) {
    private data class Pending(val token: String, val grant: CinemaPlayerGrant, val deadline: Long)
    private var pending: Pending? = null

    @Synchronized fun offer(grant: CinemaPlayerGrant): String {
        val token = java.util.UUID.randomUUID().toString()
        pending = Pending(token, grant, clockMs() + 30_000L)
        return token
    }

    @Synchronized fun claim(token: String, matches: (CinemaPlayerGrant) -> Boolean): CinemaPlayerGrant? {
        val entry = pending ?: return null
        if (entry.token != token) return null
        pending = null
        return entry.grant.takeIf { clockMs() < entry.deadline && matches(it) }
    }
}

internal val cinemaPlayerHandoff = CinemaPlayerHandoff { System.nanoTime() / 1_000_000L }

/** Exact source identity for the current episode, with a bounded recovery budget. */
internal class CinemaRuntimeOrigin(grant: CinemaPlayerGrant?) {
    private var videoId = grant?.videoId
    private var source = grant?.let { g -> g.origin?.takeIf { it.getStreamUrl() == g.url } }
    private val tried = linkedSetOf<String>()
    var generation = 0L
        private set

    fun current(video: String?, url: String) =
        source?.takeIf { video != null && video == videoId && it.getStreamUrl() == url }

    fun attempted(): Set<String> = tried.toSet()

    fun beginEpisode(video: String?, selected: com.nuvio.tv.domain.model.Stream) {
        generation++
        videoId = video
        source = selected.takeIf { video != null && cinemaRuntimeReady(it, null, null) }
        tried.clear()
    }

    fun invalidate() {
        generation++
        videoId = null
        source = null
        tried.clear()
    }

    fun commitFallback(video: String?, url: String, candidate: com.nuvio.tv.domain.model.Stream): Boolean {
        val old = current(video, url) ?: return false
        val policy = com.nuvio.tv.ui.screens.player.SourceFailoverSelection
        val key = policy.failoverKey(old) ?: return false
        val next = policy.failoverKey(candidate) ?: return false
        if (tried.size >= 3 || key == next || next in tried || !cinemaRuntimeReady(candidate, null, null) ||
            policy.addressKey(old.getStreamUrl()) == policy.addressKey(candidate.getStreamUrl())) return false
        tried.add(key)
        source = candidate
        generation++
        return true
    }
}

internal fun cinemaRuntimeReady(stream: com.nuvio.tv.domain.model.Stream, season: Int?, episode: Int?): Boolean {
    val policy = com.nuvio.tv.ui.screens.player.SourceFailoverSelection
    return stream.serverTarget == null && policy.addressKey(stream.getStreamUrl()) != null &&
        cinemaTransportAllowed(stream, season, episode)
}

internal fun cinemaTransportAllowed(
    stream: com.nuvio.tv.domain.model.Stream, season: Int? = null, episode: Int? = null
): Boolean {
    val policy = com.nuvio.tv.ui.screens.player.SourceFailoverSelection
    if (stream.isExternal() || stream.ytId != null || policy.isUsenet(stream) ||
        !policy.matchesEpisode(stream, season, episode)) return false
    if (stream.serverTarget != null) return true
    val url = stream.getStreamUrl()?.takeIf(String::isNotBlank)
    val cached = stream.confirmedCinemaCache()
    if (url == null) return cached && (stream.isDirectDebrid() || stream.isTorrent())
    if (policy.addressKey(url) == null) return false
    // Only a genuine direct link may ignore unrelated cache metadata.
    return cached || (stream.clientResolve == null && stream.getEffectiveInfoHash() == null)
}

/** Exact torrent/file identity; conflicting duration or size is a veto, not a match. */
internal fun cinemaSameFile(first: com.nuvio.tv.domain.model.Stream, second: com.nuvio.tv.domain.model.Stream): Boolean {
    fun hash(s: com.nuvio.tv.domain.model.Stream) = s.getEffectiveInfoHash()?.lowercase(java.util.Locale.ROOT)
        ?.takeIf { it.length in setOf(40, 64) && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    val a = hash(first) ?: return false
    val index = first.getEffectiveFileIdx() ?: return false
    val sizeA = first.behaviorHints?.videoSize
    val sizeB = second.behaviorHints?.videoSize
    return index >= 0 && a == hash(second) && index == second.getEffectiveFileIdx() &&
        (first.durationMs == null || second.durationMs == null || first.durationMs == second.durationMs) &&
        (sizeA == null || sizeB == null || sizeA == sizeB)
}

internal fun cinemaReadyEpisodeSource(
    grant: CinemaPlayerGrant, streams: List<com.nuvio.tv.domain.model.Stream>,
    currentSettings: CinemaPreferences?, currentInputs: AutoPlaySelection.Inputs,
    currentPreferences: com.nuvio.tv.domain.model.DebridStreamPreferences,
    season: Int?, episode: Int?
): com.nuvio.tv.domain.model.Stream? {
    if (currentSettings != grant.settings || currentInputs != grant.inputs ||
        currentPreferences != grant.sourcePreferences || season == null || episode == null) return null
    val ready = streams.filter { cinemaRuntimeReady(it, season, episode) }
    return AutoPlaySelection.selectCinema(ready, currentInputs, currentPreferences, grant.settings)
}

internal fun CinemaPreferences.automaticEntry(homologated: Boolean = CINEMA_AUTOMATIC_HOMOLOGATED): CinemaPreferences? =
    takeIf { homologated && enabled && selectionMode == CinemaSelectionMode.AUTOMATIC }

/** Device-local storage is the device boundary; an observed route is not a durable network ID. */
internal data class CinemaDeliveryScope private constructor(
    val profileId: Int, val profileRevision: Long, val routeId: String, val originId: String
) {
    fun valid() = profileId > 0 && profileRevision >= 0 && opaque.matches(routeId) && opaque.matches(originId)
    fun matchesEndpoint(endpoint: com.nuvio.tv.ui.screens.player.PlaybackEndpoint) = originId == endpointId(routeId,endpoint)
    companion object {
        private val opaque = Regex("[0-9a-f]{64}")
        private fun digest(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
        private fun endpointId(route: String, endpoint: com.nuvio.tv.ui.screens.player.PlaybackEndpoint) =
            digest(listOf(route,endpoint.scheme,endpoint.host.lowercase(java.util.Locale.ROOT),endpoint.port).joinToString("|"))
        fun observed(profileId: Int, revision: Long, lifetime: String, generation: Long,
            endpoint: com.nuvio.tv.ui.screens.player.PlaybackEndpoint): CinemaDeliveryScope? {
            if (lifetime.isBlank() || generation < 0 || endpoint.scheme !in setOf("http","https") ||
                endpoint.host.isBlank() || endpoint.port !in 1..65535) return null
            val route = digest(lifetime + "|" + generation)
            return decoded(profileId,revision,route,endpointId(route,endpoint))
        }
        fun decoded(profileId: Int, revision: Long, route: String, origin: String) =
            CinemaDeliveryScope(profileId,revision,route,origin).takeIf { it.valid() }
    }
}

/** Actual qualifying window timestamps, not the later read or save time. */
internal data class CinemaDeliveryObservation private constructor(
    val scope: CinemaDeliveryScope, val oldestMs: Long, val newestMs: Long,
    val bps: Double, val windows: Int
) {
    fun validAt(nowMs: Long) = scope.valid() && oldestMs >= 0 && newestMs >= oldestMs &&
        nowMs >= newestMs && nowMs-oldestMs in 0..60_000L && bps.isFinite() && bps > 0.0 && windows in 3..20
    fun headroom(stream: com.nuvio.tv.domain.model.Stream): Double? {
        val size = stream.behaviorHints?.videoSize?.takeIf { it > 0L } ?: return null
        val duration = stream.durationMs?.takeIf { it > 0L } ?: return null
        return (bps / (size.toDouble() * 8000.0 / duration * 1.5)).takeIf { it.isFinite() && it > 0.0 }
    }
    companion object {
        fun create(scope: CinemaDeliveryScope, oldestMs: Long, newestMs: Long, bps: Double, windows: Int) =
            CinemaDeliveryObservation(scope,oldestMs,newestMs,bps,windows).takeIf { it.validAt(newestMs) }
        /** Caller must hold independently authorized, continuously observed route scope. */
        fun fromRate(scope: CinemaDeliveryScope, rate: com.nuvio.tv.ui.screens.player.PlaybackTransferRate): CinemaDeliveryObservation? {
            val sample = rate.sample
            val endpoint = sample.endpoint ?: return null
            if (!sample.endpointVerified || sample.coverage != com.nuvio.tv.ui.screens.player.PlaybackTransferCoverage.PROGRESSIVE ||
                !scope.matchesEndpoint(endpoint)) return null
            return create(scope,rate.advisoryOldestMs ?: return null,rate.advisoryNewestMs ?: return null,
                rate.advisoryDeliveryBps ?: return null,rate.advisoryWindows)?.takeIf { it.validAt(sample.sampledAtMs) }
        }
    }
}

/** Bounded local ledger. A repeated read must never extend sample lifetime. */
internal object CinemaDeliveryLedger {
    fun decode(raw: String?): List<CinemaDeliveryObservation> {
        if (raw.isNullOrEmpty() || raw.length > 8192) return emptyList()
        val lines = raw.split('\n')
        if (lines.size !in 2..21 || lines.first() != "v1") return emptyList()
        val result = mutableListOf<CinemaDeliveryObservation>()
        for (line in lines.drop(1)) {
            val fields = line.split('|')
            if (fields.size != 8) return emptyList()
            val scope = CinemaDeliveryScope.decoded(fields[0].toIntOrNull() ?: return emptyList(),
                fields[1].toLongOrNull() ?: return emptyList(),fields[2],fields[3]) ?: return emptyList()
            val entry = CinemaDeliveryObservation.create(scope,fields[4].toLongOrNull() ?: return emptyList(),
                fields[5].toLongOrNull() ?: return emptyList(),fields[6].toDoubleOrNull() ?: return emptyList(),
                fields[7].toIntOrNull() ?: return emptyList()) ?: return emptyList()
            if (result.any { it.scope == scope }) return emptyList()
            result.add(entry)
        }
        return result
    }
    fun find(raw: String?, scope: CinemaDeliveryScope, nowMs: Long) =
        decode(raw).singleOrNull { it.scope == scope && it.validAt(nowMs) }
    fun merge(raw: String?, value: CinemaDeliveryObservation, nowMs: Long): String? {
        if (!value.validAt(nowMs)) return null
        val records = decode(raw).filter { it.validAt(nowMs) && it.scope.profileId == value.scope.profileId &&
            it.scope.profileRevision == value.scope.profileRevision && it.scope.routeId == value.scope.routeId }
        if (records.any { it.scope == value.scope && it.newestMs >= value.newestMs }) return null
        val next = (records.filterNot { it.scope == value.scope } + value).sortedByDescending { it.newestMs }.take(20)
        if (value !in next) return null
        return "v1\n" + next.joinToString("\n") { item ->
            with(item) { listOf(scope.profileId,scope.profileRevision,scope.routeId,scope.originId,
                oldestMs,newestMs,bps,windows).joinToString("|") }
        }
    }
}

/** Candidate origin mappings must be proven by the caller, not inferred from URLs or display names. */
internal class CinemaDeliveryAdvisory(
    scopes: Map<com.nuvio.tv.domain.model.Stream,CinemaDeliveryScope>,
    observations: List<CinemaDeliveryObservation>,
    private val clockMs: () -> Long,
    private val authorizedAndCurrent: () -> Boolean
) {
    private val scopes = scopes.toMap()
    private val evidence = observations.take(20).groupBy { it.scope }
    fun betterDeliveryPool(baseline: com.nuvio.tv.domain.model.Stream,
        admitted: List<com.nuvio.tv.domain.model.Stream>): List<com.nuvio.tv.domain.model.Stream> {
        if (!authorizedAndCurrent()) return emptyList()
        val baseScope = scopes[baseline] ?: return emptyList()
        val now = clockMs()
        fun headroom(stream: com.nuvio.tv.domain.model.Stream): Double? {
            val scope = scopes[stream] ?: return null
            if (scope.profileId != baseScope.profileId || scope.profileRevision != baseScope.profileRevision ||
                scope.routeId != baseScope.routeId) return null
            return evidence[scope]?.singleOrNull()?.takeIf { it.validAt(now) }?.headroom(stream)
        }
        if ((headroom(baseline) ?: return emptyList()) >= 1.0) return emptyList()
        val options = admitted.filter { it != baseline && it.confirmedCinemaCache() == baseline.confirmedCinemaCache() &&
            (headroom(it) ?: 0.0) >= 1.0 }
        return options.takeIf { authorizedAndCurrent() } ?: emptyList()
    }
}
