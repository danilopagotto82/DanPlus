package com.nuvio.tv.core.assessment

import com.nuvio.tv.core.formatcheck.*
import com.nuvio.tv.domain.model.DebridStreamEncode as Encode
import com.nuvio.tv.domain.model.DebridStreamVisualTag as Visual

/** Actual clip failures may withhold a promotion, never create hardware support or hide a release. */
internal object AssessmentDeepEvidence {
    fun usable(saved: SavedFormatCheck?, fingerprint: String?): Boolean =
        saved?.withTvAnswers == true && fingerprint != null && saved.assessmentFingerprint == fingerprint &&
            saved.results.any { it.verdict != FormatVerdict.NOT_TESTED }

    /** Extracts only codecs verified by real clip playback (never infers Atmos object rendering). */
    fun verifiedAudioPlayback(saved: SavedFormatCheck): com.nuvio.tv.ui.screens.player.AudioCapabilityReport.DirectSupport {
        val rows = saved.results.associateBy { it.clipId }
        fun anyVerified(vararg ids: String) = ids.any { id ->
            rows[id]?.let {
                (it.verdict == FormatVerdict.CONFIRMED || it.verdict == FormatVerdict.PLAYED) &&
                    it.passthrough != false && it.settingNotes.isEmpty()
            } == true
        }
        return com.nuvio.tv.ui.screens.player.AudioCapabilityReport.DirectSupport(
            ac3 = anyVerified("fc46"),
            eac3 = anyVerified("fc36", "fc37", "fc47"),
            trueHd = anyVerified("fc35", "fc43"),
            dts = anyVerified("fc41", "fc45"),
            dtsHd = anyVerified("fc38", "fc39", "fc40")
        )
    }

    fun restrict(capabilities: AssessmentSourceCapabilities, saved: SavedFormatCheck): AssessmentSourceCapabilities {
        val rows = saved.results.associateBy { it.clipId }
        fun allFailed(vararg ids: String) = ids.isNotEmpty() && ids.all { id ->
            rows[id]?.let { it.verdict == FormatVerdict.FAILED && it.settingNotes.isEmpty() } == true
        }
        fun codecs(values: Map<Encode, Boolean?>, failures: Map<Encode, Boolean>) =
            values.mapValues { (codec, support) -> if (failures[codec] == true) false else support }
        val audio = capabilities.hdmiAudio?.let {
            it.copy(
                ac3 = it.ac3 && !allFailed("fc46"),
                eac3 = it.eac3 && !allFailed("fc36", "fc37", "fc47"),
                trueHd = it.trueHd && !allFailed("fc35", "fc43"),
                dts = it.dts && !allFailed("fc41", "fc45"),
                dtsHd = it.dtsHd && !allFailed("fc38", "fc39", "fc40")
            )
        }
        val hdr = capabilities.hdrFormats?.filterNot { visual ->
            when (visual) {
                Visual.DV, Visual.DV_ONLY, Visual.HDR_DV -> allFailed("fc01","fc02","fc03","fc04")
                Visual.HDR10, Visual.HDR_ONLY, Visual.HDR -> allFailed("fc07","fc10")
                Visual.HDR10_PLUS -> allFailed("fc08")
                Visual.HLG -> allFailed("fc09","fc11")
                else -> false
            }
        }?.toSet()
        return capabilities.copy(
            hdrFormats = hdr,
            fullHdCodecs = codecs(capabilities.fullHdCodecs, mapOf(
                Encode.AVC to allFailed("fc13","fc14","fc15"), Encode.AV1 to allFailed("fc24","fc25"))),
            ultraHdCodecs = codecs(capabilities.ultraHdCodecs, mapOf(
                Encode.AVC to allFailed("fc17","fc18"), Encode.HEVC to allFailed("fc22","fc23"),
                Encode.AV1 to allFailed("fc26","fc27"))),
            hdmiAudio = audio
        )
    }
}
