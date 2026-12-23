package com.nuvio.tv.core.assessment

import com.nuvio.tv.data.local.DeniedCodecHandling
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.SurroundChannelTarget
import com.nuvio.tv.data.local.SurroundFormatMode
import org.json.JSONObject

enum class AssessmentAudioTopology { UNKNOWN, TV, TV_STEREO, SOUNDBAR, RECEIVER }

/** Explicit, reviewable changes to the existing Exo surround policy, not a new audio engine. */
data class AssessmentAudioPreset(
    val mode: SurroundFormatMode, val channels: SurroundChannelTarget,
    val handling: DeniedCodecHandling, val systemPassthrough: Boolean,
    val dtsHdTv: Boolean, val arcSoundbar: Boolean,
    val ac3: Boolean, val eac3: Boolean, val trueHd: Boolean, val dts: Boolean, val dtsHd: Boolean
) {
    internal fun json() = JSONObject().apply {
        put("mode", mode.name); put("channels", channels.name); put("handling", handling.name)
        put("systemPassthrough", systemPassthrough); put("dtsHdTv", dtsHdTv)
        put("arcSoundbar", arcSoundbar); put("ac3", ac3); put("eac3", eac3)
        put("trueHd", trueHd); put("dts", dts); put("dtsHd", dtsHd)
    }
    companion object {
        internal val PCM_STEREO = AssessmentAudioPreset(SurroundFormatMode.MANUAL,
            SurroundChannelTarget.CH_2_0, DeniedCodecHandling.DECODE_PCM,
            false, false, false, false, false, false, false, false)

        internal fun capture(s: PlayerSettings) = AssessmentAudioPreset(
            s.surroundFormatMode, s.surroundChannelTarget, s.deniedCodecHandling,
            s.useSystemPassthrough, s.dtsHdTvPassthrough, s.surroundTvArcSoundbar,
            s.allowAc3Passthrough, s.allowEac3Passthrough, s.allowTruehdPassthrough,
            s.allowDtsPassthrough, s.allowDtshdPassthrough)

        internal fun read(j: JSONObject) = AssessmentAudioPreset(
            SurroundFormatMode.valueOf(j.getString("mode")),
            SurroundChannelTarget.valueOf(j.getString("channels")),
            DeniedCodecHandling.valueOf(j.getString("handling")),
            j.getBoolean("systemPassthrough"), j.getBoolean("dtsHdTv"), j.getBoolean("arcSoundbar"),
            j.getBoolean("ac3"), j.getBoolean("eac3"), j.getBoolean("trueHd"),
            j.getBoolean("dts"), j.getBoolean("dtsHd"))
        internal fun recommend(topology: AssessmentAudioTopology, hdmi: Boolean, current: AssessmentAudioPreset): AssessmentAudioPreset? =
            PCM_STEREO.takeIf { topology == AssessmentAudioTopology.TV_STEREO && hdmi && current != it }
    }
}
