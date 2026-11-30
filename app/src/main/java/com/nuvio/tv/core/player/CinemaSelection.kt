package com.nuvio.tv.core.player

import android.view.Display
import com.nuvio.tv.core.debrid.DirectDebridStreamFilter
import com.nuvio.tv.domain.model.DebridStreamAudioTag
import com.nuvio.tv.domain.model.DebridStreamEncode
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamQuality
import com.nuvio.tv.domain.model.DebridStreamResolution
import com.nuvio.tv.domain.model.DebridStreamVisualTag
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.domain.model.normalizeLanguageCode
import java.util.Locale

internal data class CinemaTarget(
    val contentId: String?,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
    val year: Int?,
    val originalLanguage: String?,
    val durationMs: Long? = null
)

internal data class CinemaCandidate(
    val stream: Stream,
    val language: CinemaLanguage,
    val audioLanguage: String,
    val embeddedSubtitle: Boolean = false,
    val sidecar: Subtitle? = null,
    val height: Int = 0
)

internal data class CinemaPlan(val ranked: List<CinemaCandidate>, val askBeforePlaying: Boolean = false)

internal class CinemaContinuation(
    val target: CinemaTarget,
    private val inputs: AutoPlaySelection.Inputs,
    private val preferences: DebridStreamPreferences,
    private val settings: CinemaPreferences,
    private val device: CinemaDevice,
    private val language: CinemaLanguage,
    private val measuredMbps: Double? = null
) {
    fun rank(
        streams: List<Stream>,
        nextFilename: String? = null,
        bingeOnly: Boolean = false,
        filenameOnly: Boolean = false,
        allowAlternative: Boolean = true
    ): List<CinemaCandidate> {
        fun eligible(wanted: CinemaLanguage): List<CinemaCandidate> {
            val ranked = CinemaSelection.candidates(streams, inputs, preferences, settings, device, target, wanted, nextFilename, measuredMbps)
                .filter { !filenameOnly || (nextFilename != null && FilenameEpisodeMatcher.matches(it.stream.behaviorHints?.filename, nextFilename)) }
            if (bingeOnly) {
                val group = inputs.preferredBingeGroup ?: return emptyList()
                val match = StreamAutoPlaySelector.selectBingeGroupMatch(ranked.map { it.stream }, group)
                return ranked.filter { it.stream == match || it.stream.behaviorHints?.bingeGroup == group }
            }
            return ranked
        }
        val preferred = eligible(language)
        if (preferred.isNotEmpty() || !allowAlternative || settings.fallback != CinemaFallback.AUTOMATIC) return preferred
        if (streams.any { it.debridCacheStatus?.state == StreamDebridCacheState.CHECKING }) return emptyList()
        return eligible(language.alternative())
    }
}

internal object CinemaSelection {
    private const val MAX_METADATA_LENGTH = 2_048
    private val portugueseBr = Regex("""(?iu)(?<![\p{L}\d])(?:pt[ ._-]br|por[ ._-]br|pob|brazilian portuguese|portugu[eê]s(?: do)? brasil)(?![\p{L}\d])""")
    private val brazilFlag = "\uD83C\uDDE7\uD83C\uDDF7"
    private val portuguesePt = Regex("""(?i)(?<![\p{L}\d])(?:pt[ ._-]pt|por[ ._-]pt|european portuguese)(?![\p{L}\d])""")
    private val audioLine = Regex("""(?imu)^\h*(?:[^\p{L}\p{N}\r\n]{0,12})?(?:[áa]udio|audio language|idioma do [áa]udio)\h*[:=]\h*([^\r\n]+)""")
    private val embeddedLine = Regex("""(?im)^\s*(?:legendas? embutidas?|embedded subtitles?)\h*[:=]\h*([^\r\n]+)""")
    private val subtitleTag = Regex("""(?i)\b(?:legendas?|legendad[oa]|subs?|subtitled|subtitles?|hardsub)\b""")
    private val forcedSubtitleTag = Regex("""(?iu)\b(?:forced|forçad[oa]s?)\b""")
    private val dubbedTag = Regex("""(?i)\b(?:dublad[oa]|dubbed|dub)\b""")
    private val dualAudioTag = Regex("""(?i)\b(?:dual[ ._-]*audio|dual|multi[ ._-]*audio)\b""")
    private val originalTag = Regex("""(?i)\b(?:original|orig)\b""")
    private val episodeWithSeason = Regex("""(?i)(?<![a-z0-9])s\s*(\d{1,3})\s*e\s*(\d{1,4})(?!\d)|(?<![\w\d])(\d{1,2})x(\d{1,3})(?!\d)""")
    private val episodeContinuation = Regex("""(?i)^\h*(?:[^\p{L}\p{N}\r\n]{0,12})?(?:[-_. ]?e(?:p)?\.?\s*\d|-\s*\d{1,3}(?!\w))""")
    private val imdb = Regex("""(?i)tt\d+""")
    private val isoLanguages = Locale.getISOLanguages().toSet()
    private val originalCodes = isoLanguages.associateBy { code ->
        Locale.forLanguageTag(code).getISO3Language()
    }

    fun plan(
        preferred: List<CinemaCandidate>,
        fallback: CinemaFallback,
        checking: Boolean,
        alternatives: () -> List<CinemaCandidate>
    ): CinemaPlan {
        if (preferred.isNotEmpty() || checking || fallback == CinemaFallback.MANUAL) return CinemaPlan(preferred)
        val ranked = alternatives()
        return CinemaPlan(ranked, askBeforePlaying = ranked.isNotEmpty() && fallback == CinemaFallback.ASK)
    }

    fun candidates(
        streams: List<Stream>,
        inputs: AutoPlaySelection.Inputs,
        preferences: DebridStreamPreferences,
        settings: CinemaPreferences,
        device: CinemaDevice,
        target: CinemaTarget,
        language: CinemaLanguage,
        nextFilename: String? = null,
        measuredMbps: Double? = null
    ): List<CinemaCandidate> {
        // The repository supplies results from enabled sources for this content.
        // Cinema must not inherit the legacy autoplay addon allowlist.
        // The language chosen in Cinema overrides the unrelated legacy language filters.
        val formatPreferences = preferences.copy(requiredLanguages = emptyList(), excludedLanguages = emptyList(),
            preferredLanguages = emptyList())
        var playable = 0
        var identity = 0
        var languageMatched = 0
        val bandwidthFits = mutableMapOf<Stream, CinemaBandwidthPolicy.Fit>()
        val eligible = streams.mapNotNull { stream ->
            if (stream.isYouTube() || !StreamAutoPlaySelector.isPlayable(stream)) return@mapNotNull null
            playable++
            if (!matchesIdentity(stream, target)) return@mapNotNull null
            identity++
            val candidate = languageCandidate(stream, target.originalLanguage, language) ?: return@mapNotNull null
            languageMatched++
            val facts = DirectDebridStreamFilter.factsFor(stream, formatPreferences)
            if (!DirectDebridStreamFilter.passesExclusionFilters(facts, formatPreferences) ||
                !DirectDebridStreamFilter.passesRequirements(facts, formatPreferences) ||
                !compatible(facts, settings, device)) return@mapNotNull null
            val duration = stream.durationMs?.takeIf { it > 0 }
                ?: com.nuvio.tv.core.player.thumbnail.CopyChoice.parsedDurationMs(stream.clientResolve?.stream?.raw?.parsed?.duration)
                ?: target.durationMs
            val fit = CinemaBandwidthPolicy.classify(facts.size, duration, measuredMbps)
            bandwidthFits[stream] = fit
            if (fit == CinemaBandwidthPolicy.Fit.ABOVE_BUDGET) return@mapNotNull null
            candidate.copy(height = facts.resolution.value)
        }
        // Counts only: never log URLs, release names, IDs or credentials.
        runCatching { android.util.Log.i("CinemaSelection", "gates total=" + streams.size +
            " playable=$playable identity=$identity language=$languageMatched compatible=" + eligible.size) }
        val ranking = when (settings.quality) {
            CinemaQuality.MAXIMUM -> formatPreferences
            CinemaQuality.BALANCED -> formatPreferences.copy(
                preferredQualities = listOf(DebridStreamQuality.WEB_DL, DebridStreamQuality.WEBRIP) + formatPreferences.preferredQualities
            )
            CinemaQuality.ECONOMY -> formatPreferences.copy(
                preferredResolutions = listOf(DebridStreamResolution.P720, DebridStreamResolution.P1080) + formatPreferences.preferredResolutions,
                preferredQualities = listOf(DebridStreamQuality.WEB_DL, DebridStreamQuality.WEBRIP) + formatPreferences.preferredQualities
            )
        }
        val byStream = eligible.associateBy { it.stream }
        val ranked = StreamQualityRank.rank(byStream.keys.toList(), ranking)
        val bingeGroup = inputs.preferredBingeGroup
        val bingeMatch = bingeGroup?.let { StreamAutoPlaySelector.selectBingeGroupMatch(ranked, it) }
        return ranked.map(byStream::getValue).sortedWith(
            compareByDescending<CinemaCandidate> { bandwidthFits[it.stream] == CinemaBandwidthPolicy.Fit.WITHIN_BUDGET }
                .thenByDescending { it.embeddedSubtitle }
                .thenByDescending { nextFilename != null && FilenameEpisodeMatcher.matches(it.stream.behaviorHints?.filename, nextFilename) }
                .thenByDescending { bingeGroup != null && (it.stream == bingeMatch || it.stream.behaviorHints?.bingeGroup == bingeGroup) }
        )
    }

    private fun compatible(
        facts: DirectDebridStreamFilter.StreamFacts,
        settings: CinemaPreferences,
        device: CinemaDevice
    ): Boolean {
        val ceiling = minOf(device.resolutionCeiling, if (settings.limitToFullHd) 1080 else Int.MAX_VALUE)
        if (facts.resolution.value > ceiling) return false
        if (facts.quality == DebridStreamQuality.BLURAY_REMUX &&
            (settings.quality != CinemaQuality.MAXIMUM || !settings.allowRemux || device.metered != false)
        ) return false
        if (facts.encode == DebridStreamEncode.AV1 && !device.hardwareAv1) return false
        val hdr = facts.visualTags
        if (DebridStreamVisualTag.DV in hdr &&
            (!device.hardwareDv || Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION !in device.hdrTypes)
        ) return false
        if ((DebridStreamVisualTag.HDR in hdr || DebridStreamVisualTag.HDR10 in hdr || DebridStreamVisualTag.HDR10_PLUS in hdr) &&
            Display.HdrCapabilities.HDR_TYPE_HDR10 !in device.hdrTypes &&
            Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS !in device.hdrTypes
        ) return false
        if (DebridStreamVisualTag.HLG in hdr && Display.HdrCapabilities.HDR_TYPE_HLG !in device.hdrTypes) return false
        val audio = facts.audioTags
        if (DebridStreamAudioTag.TRUEHD in audio && !device.directTrueHd) return false
        if ((DebridStreamAudioTag.DTS_HD in audio || DebridStreamAudioTag.DTS_HD_MA in audio ||
                DebridStreamAudioTag.DTS_X in audio) && !device.directDtsHd
        ) return false
        return true
    }

    internal fun languageCandidate(stream: Stream, original: String?, language: CinemaLanguage): CinemaCandidate? {
        // Only release/track metadata from this candidate; provider name, link and generic language flags are excluded.
        val parsed = stream.clientResolve?.stream?.raw?.parsed
        val descriptions = listOfNotNull(
            stream.description, stream.title,
            stream.name?.takeUnless { stream.addonName.isNotBlank() && it.contains(stream.addonName, ignoreCase = true) },
            parsed?.rawTitle
        ).map { it.take(MAX_METADATA_LENGTH) }
        val audio = descriptions.flatMap { text -> audioLine.findAll(text).map { it.groupValues[1] }.toList() }
            .map { it.substringBefore('|').substringBefore(';') }
        if (language == CinemaLanguage.DUBBED) {
            val brazilian = if (audio.isNotEmpty()) {
                audio.any { (portugueseBr.containsMatchIn(it) || brazilFlag in it) && !subtitleTag.containsMatchIn(it) } &&
                    audio.none { portuguesePt.containsMatchIn(it) }
            } else {
                val fileLabels = filenames(stream)
                val releaseLabels = descriptions
                    .flatMap { it.lines() }
                val parsedLanguages = parsed?.languages.orEmpty()
                val conflictingFile = fileLabels.any {
                    portuguesePt.containsMatchIn(it) || (subtitleTag.containsMatchIn(it) && portugueseBr.containsMatchIn(it))
                }
                !conflictingFile && (fileLabels.plus(releaseLabels).any {
                    (dubbedTag.containsMatchIn(it) || dualAudioTag.containsMatchIn(it)) && (portugueseBr.containsMatchIn(it) || brazilFlag in it) &&
                        !portuguesePt.containsMatchIn(it) && !subtitleTag.containsMatchIn(it)
                } || (parsedLanguages.any(::isBrazilianPortuguese) &&
                    parsedLanguages.none { portuguesePt.containsMatchIn(it) } &&
                    (fileLabels + releaseLabels).any { (dubbedTag.containsMatchIn(it) || dualAudioTag.containsMatchIn(it)) && !subtitleTag.containsMatchIn(it) }))
            }
            return if (brazilian) CinemaCandidate(stream, language, "pt-BR") else null
        }
        val originalCode = normalizedLanguage(original) ?: return null
        val originalRegion = original?.trim()?.replace('_', '-')?.takeIf { '-' in it }
        if (audio.none { line ->
                !dubbedTag.containsMatchIn(line) && !subtitleTag.containsMatchIn(line) &&
                    (originalTag.containsMatchIn(line) || line.split(',', '/', '+').any { entry ->
                        val tag = entry.trim().replace('_', '-')
                        if (originalRegion != null) tag.equals(originalRegion, ignoreCase = true)
                        else originalCode != "pt" && normalizedLanguage(tag) == originalCode
                    })
            }
        ) return null
        val embedded = descriptions.any { text ->
            embeddedLine.findAll(text).any {
                val label = it.groupValues[1]
                portugueseBr.containsMatchIn(label) && !forcedSubtitleTag.containsMatchIn(label)
            }
        }
        val sidecar = if (embedded) null else stream.subtitles.firstOrNull {
            it.isStreamProvided && isBrazilianPortuguese(it.lang)
        }
        if (!embedded && sidecar == null) return null
        return CinemaCandidate(stream, language, originalCode, embeddedSubtitle = embedded, sidecar = sidecar)
    }

    fun isBrazilianPortuguese(language: String) = portugueseBr.matches(language.trim())

    fun matchesResolved(candidate: CinemaCandidate, target: CinemaTarget, resolved: Stream): Boolean {
        if (!matchesIdentity(resolved, target)) return false
        val tracks = languageCandidate(resolved, target.originalLanguage, candidate.language) ?: return false
        return tracks.audioLanguage == candidate.audioLanguage && tracks.embeddedSubtitle == candidate.embeddedSubtitle &&
            (candidate.sidecar == null || candidate.sidecar in resolved.subtitles)
    }

    private fun normalizedLanguage(value: String?): String? {
        val base = normalizeLanguageCode(value)?.replace('_', '-')?.substringBefore('-') ?: return null
        return when {
            base in isoLanguages -> base
            else -> originalCodes[base]
        }
    }

    private fun filenames(stream: Stream): List<String> {
        val resolve = stream.clientResolve
        return listOfNotNull(stream.behaviorHints?.filename, resolve?.filename, resolve?.stream?.raw?.filename)
            .map { it.substringAfterLast('/').substringAfterLast('\\').take(MAX_METADATA_LENGTH) }.distinct()
    }

    internal fun matchesIdentity(stream: Stream, target: CinemaTarget, resolvedFilename: String? = null): Boolean {
        val resolve = stream.clientResolve
        if (stream.serverTarget?.item?.encode()?.let { it != target.videoId } == true) return false
        val expectedImdb = target.contentId?.substringBefore(':')?.takeIf(imdb::matches)
        if (expectedImdb != null && listOfNotNull(resolve?.mediaId, resolve?.mediaOnlyId).any {
                val candidateId = it.substringBefore(':')
                imdb.matches(candidateId) && !candidateId.equals(expectedImdb, ignoreCase = true)
            }
        ) return false
        val parsed = resolve?.stream?.raw?.parsed
        if (target.episode == null) {
            if (target.season != null || resolve?.episode != null || !parsed?.episodes.isNullOrEmpty()) return false
            val releaseYear = parsed?.year
            return target.year == null || releaseYear == null || releaseYear == target.year
        }
        if (resolve?.season != null && target.season != null && resolve.season != target.season) return false
        if (resolve?.episode != null && resolve.episode != target.episode) return false
        if (!parsed?.seasons.isNullOrEmpty() && target.season != null && parsed?.seasons != listOf(target.season)) return false
        if (!parsed?.episodes.isNullOrEmpty() && parsed?.episodes != listOf(target.episode)) return false
        val fileMatches = (filenames(stream) + listOfNotNull(resolvedFilename?.take(MAX_METADATA_LENGTH))).flatMap { filename ->
            episodeWithSeason.findAll(filename).map { match ->
                val season = match.groupValues[1].ifEmpty { match.groupValues[3] }.toInt()
                val episode = match.groupValues[2].ifEmpty { match.groupValues[4] }.toInt()
                val pack = episodeContinuation.containsMatchIn(filename.substring(match.range.last + 1))
                Triple(season, episode, pack)
            }.toList()
        }
        if (fileMatches.any { (season, episode, pack) -> pack || episode != target.episode || (target.season != null && season != target.season) }) return false
        return stream.serverTarget != null || fileMatches.isNotEmpty() ||
            (resolve != null && resolve.episode == target.episode && resolve.season == target.season) ||
            (parsed != null && parsed.episodes == listOf(target.episode) && parsed.seasons == listOfNotNull(target.season))
    }
}
