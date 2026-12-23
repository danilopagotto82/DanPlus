package com.nuvio.tv.core.assessment

import android.annotation.SuppressLint
import android.media.AudioFormat
import com.nuvio.tv.ui.screens.player.AudioCapabilityReport.DirectSupport

/**
 * Conservative evidence for source recommendations, not a playback policy.
 * A vendor direct-output probe alone cannot identify the receiver behind HDMI.
 * Unknown or conflicting claims must not promote an unconfirmed format.
 * Absence here is not proof the format cannot be decoded or played.
 */
@SuppressLint("InlinedApi")
internal object AssessmentHdmiAudioEvidence {
    fun confirmedDirectSupport(
        direct: DirectSupport?,
        deviceEncodings: Set<Int>?,
        plugEncodings: Set<Int>?
    ): DirectSupport? {
        if (direct == null) return null
        val reports = listOfNotNull(deviceEncodings, plugEncodings)
        if (reports.isEmpty()) return null
        fun reported(vararg encodings: Int): Boolean =
            reports.all { report -> encodings.any { it in report } }
        return DirectSupport(
            ac3 = direct.ac3 && reported(AudioFormat.ENCODING_AC3),
            eac3 = direct.eac3 && reported(AudioFormat.ENCODING_E_AC3, AudioFormat.ENCODING_E_AC3_JOC),
            trueHd = direct.trueHd && reported(AudioFormat.ENCODING_DOLBY_TRUEHD),
            dts = direct.dts && reported(AudioFormat.ENCODING_DTS),
            dtsHd = direct.dtsHd && reported(AudioFormat.ENCODING_DTS_HD)
        )
    }
}
