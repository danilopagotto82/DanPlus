package com.nuvio.tv.core.assessment

import com.nuvio.tv.domain.model.DebridStreamAudioTag as Audio
import com.nuvio.tv.domain.model.DebridStreamEncode as Encode
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamResolution as Resolution
import com.nuvio.tv.domain.model.DebridStreamVisualTag as Visual
import com.nuvio.tv.ui.screens.player.AudioCapabilityReport

enum class AssessmentSourceField { RESOLUTION, VIDEO_FORMAT, VIDEO_CODEC, AUDIO_FORMAT, RESOLUTION_LIMIT, QUALITY, CACHE }

data class AssessmentSourcePlan internal constructor(
    internal val before: DebridStreamPreferences,
    internal val recommended: DebridStreamPreferences,
    val evaluatedFields: Set<AssessmentSourceField> = emptySet(),
    internal val evaluatedResolution: Resolution? = null
) {
    val fields: Set<AssessmentSourceField>
        get() = AssessmentSourceField.entries.filterTo(linkedSetOf()) { order(before, it) != order(recommended, it) }

    fun currentLabels(field: AssessmentSourceField): List<String> = order(before, field)
    fun recommendedLabels(field: AssessmentSourceField): List<String> = order(recommended, field)

    internal fun select(fields: Set<AssessmentSourceField>): AssessmentSourcePlan =
        copy(recommended = merge(before, recommended, fields))

    internal fun restore(current: DebridStreamPreferences): DebridStreamPreferences = merge(current, before, fields)

    private fun order(prefs: DebridStreamPreferences, field: AssessmentSourceField): List<String> = when (field) {
        AssessmentSourceField.RESOLUTION -> prefs.preferredResolutions.map { it.label }
        AssessmentSourceField.VIDEO_FORMAT -> prefs.preferredVisualTags.map { it.label }
        AssessmentSourceField.VIDEO_CODEC -> prefs.preferredEncodes.map { it.label }
        AssessmentSourceField.AUDIO_FORMAT -> prefs.preferredAudioTags.map { it.label }
        AssessmentSourceField.RESOLUTION_LIMIT -> prefs.requiredResolutions.map { it.name }
        AssessmentSourceField.QUALITY -> prefs.preferredQualities.map { "prefer:${it.name}" } +
            prefs.excludedQualities.map { "exclude:${it.name}" }
        AssessmentSourceField.CACHE -> listOf(prefs.preferConfirmedCache.toString())
    }

    private fun merge(
        current: DebridStreamPreferences, values: DebridStreamPreferences, fields: Set<AssessmentSourceField>
    ): DebridStreamPreferences = current.copy(
        preferredResolutions = values.preferredResolutions.takeIf { AssessmentSourceField.RESOLUTION in fields }
            ?: current.preferredResolutions,
        preferredVisualTags = values.preferredVisualTags.takeIf { AssessmentSourceField.VIDEO_FORMAT in fields }
            ?: current.preferredVisualTags,
        preferredEncodes = values.preferredEncodes.takeIf { AssessmentSourceField.VIDEO_CODEC in fields }
            ?: current.preferredEncodes,
        preferredAudioTags = values.preferredAudioTags.takeIf { AssessmentSourceField.AUDIO_FORMAT in fields }
            ?: current.preferredAudioTags,
        requiredResolutions = values.requiredResolutions.takeIf { AssessmentSourceField.RESOLUTION_LIMIT in fields }
            ?: current.requiredResolutions,
        preferredQualities = values.preferredQualities.takeIf { AssessmentSourceField.QUALITY in fields }
            ?: current.preferredQualities,
        excludedQualities = values.excludedQualities.takeIf { AssessmentSourceField.QUALITY in fields }
            ?: current.excludedQualities,
        preferConfirmedCache = values.preferConfirmedCache.takeIf { AssessmentSourceField.CACHE in fields }
            ?: current.preferConfirmedCache
    )
}

internal data class AssessmentSourceCapabilities(
    val displayResolution: Resolution?,
    val hdrFormats: Set<Visual>?,
    val fullHdCodecs: Map<Encode, Boolean?>,
    val ultraHdCodecs: Map<Encode, Boolean?>,
    val hdmiAudio: AudioCapabilityReport.DirectSupport?
)

internal enum class AssessmentSourceHeadroom { ENOUGH, LIMITED, UNKNOWN }

internal fun assessSourcePreferences(
    base: DebridStreamPreferences,
    capabilities: AssessmentSourceCapabilities,
    ultraHdHeadroom: AssessmentSourceHeadroom,
    preferStereoPcm: Boolean = false,
    promoteGenericAtmos: Boolean = false
): AssessmentSourcePlan {
    val fullHdAvailable = capabilities.fullHdCodecs.any { (codec, supported) ->
        supported == true && codec !in base.excludedEncodes &&
            (base.requiredEncodes.isEmpty() || codec in base.requiredEncodes)
    }
    val allowedUltraHd = capabilities.ultraHdCodecs.filterKeys {
        it !in base.excludedEncodes && (base.requiredEncodes.isEmpty() || it in base.requiredEncodes)
    }
    val resolution = when {
        capabilities.displayResolution == Resolution.P1080 -> Resolution.P1080
        capabilities.displayResolution == Resolution.P2160 && fullHdAvailable &&
            (ultraHdHeadroom == AssessmentSourceHeadroom.LIMITED ||
                (allowedUltraHd.isNotEmpty() && allowedUltraHd.values.all { it == false })) -> Resolution.P1080
        capabilities.displayResolution == Resolution.P2160 &&
            ultraHdHeadroom == AssessmentSourceHeadroom.ENOUGH && allowedUltraHd.values.any { it == true } -> Resolution.P2160
        else -> null
    }?.takeIf {
        it !in base.excludedResolutions && (base.requiredResolutions.isEmpty() || it in base.requiredResolutions)
    }

    val supportedCodecs = when (resolution ?: capabilities.displayResolution) {
        Resolution.P1080 -> capabilities.fullHdCodecs
        Resolution.P2160 -> capabilities.ultraHdCodecs
        else -> emptyMap()
    }
    val audio = capabilities.hdmiAudio
    val supportedAudio = if (preferStereoPcm) setOf(Audio.AAC, Audio.DD, Audio.DD_PLUS) else buildSet {
        if (audio?.trueHd == true) add(Audio.TRUEHD)
        if (promoteGenericAtmos && audio?.trueHd == true && audio.eac3) add(Audio.ATMOS)
        if (audio?.dtsHd == true) addAll(listOf(Audio.DTS_HD_MA, Audio.DTS_HD))
        if (audio?.dts == true) add(Audio.DTS)
        if (audio?.eac3 == true) add(Audio.DD_PLUS)
        if (audio?.ac3 == true) add(Audio.DD)
    }
    val visualFormats = capabilities.hdrFormats.orEmpty()
    val preferred = base.copy(
        preferredResolutions = base.preferredResolutions.promote { it == resolution },
        preferredVisualTags = base.preferredVisualTags.promote {
            it in visualFormats && it !in base.excludedVisualTags &&
                (base.requiredVisualTags.isEmpty() || it in base.requiredVisualTags)
        },
        preferredEncodes = base.preferredEncodes.promote {
            supportedCodecs[it] == true && it !in base.excludedEncodes &&
                (base.requiredEncodes.isEmpty() || it in base.requiredEncodes)
        },
        preferredAudioTags = base.preferredAudioTags.promote {
            it in supportedAudio && it !in base.excludedAudioTags &&
                (base.requiredAudioTags.isEmpty() || it in base.requiredAudioTags)
        }
    )
    val evaluated = buildSet {
        if (resolution != null && resolution in base.preferredResolutions) add(AssessmentSourceField.RESOLUTION)
        if (base.preferredVisualTags.any {
                it in visualFormats && it !in base.excludedVisualTags &&
                    (base.requiredVisualTags.isEmpty() || it in base.requiredVisualTags)
            }) add(AssessmentSourceField.VIDEO_FORMAT)
        if (base.preferredEncodes.any {
                supportedCodecs[it] == true && it !in base.excludedEncodes &&
                    (base.requiredEncodes.isEmpty() || it in base.requiredEncodes)
            }) add(AssessmentSourceField.VIDEO_CODEC)
        if (base.preferredAudioTags.any {
                it in supportedAudio && it !in base.excludedAudioTags &&
                    (base.requiredAudioTags.isEmpty() || it in base.requiredAudioTags)
            }) add(AssessmentSourceField.AUDIO_FORMAT)
    }
    return AssessmentSourcePlan(base, preferred, evaluated,
        resolution.takeIf { AssessmentSourceField.RESOLUTION in evaluated })
}

private fun <T> List<T>.promote(matches: (T) -> Boolean): List<T> {
    val (preferred, others) = partition(matches)
    return preferred + others
}
