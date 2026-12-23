package com.nuvio.tv.core.assessment

import android.media.AudioFormat
import com.nuvio.tv.ui.screens.player.AudioCapabilityReport.DirectSupport
import org.junit.Assert.*
import org.junit.Test

class AssessmentHdmiAudioEvidenceTest {
    private val box = DirectSupport(true, true, false, true, true)
    private val pcm = setOf(AudioFormat.ENCODING_PCM_16BIT)

    @Test fun pcmOnlyTvDoesNotPromoteBoxFormats() {
        assertEquals(DirectSupport(false, false, false, false, false),
            AssessmentHdmiAudioEvidence.confirmedDirectSupport(box, pcm, pcm))
    }

    @Test fun confirmedReceiverSupportsOnlyIntersection() {
        val sink = pcm + setOf(AudioFormat.ENCODING_AC3, AudioFormat.ENCODING_DOLBY_TRUEHD,
            AudioFormat.ENCODING_DTS_HD)
        assertEquals(DirectSupport(true, false, false, false, true),
            AssessmentHdmiAudioEvidence.confirmedDirectSupport(box, sink, sink))
    }

    @Test fun conflictingReportsDoNotPromoteDtsHd() {
        val sink = pcm + AudioFormat.ENCODING_DTS_HD
        assertFalse(AssessmentHdmiAudioEvidence.confirmedDirectSupport(box, sink, pcm)!!.dtsHd)
    }

    @Test fun noEvidenceDoesNotInventSupport() {
        assertNull(AssessmentHdmiAudioEvidence.confirmedDirectSupport(box, null, null))
        assertNull(AssessmentHdmiAudioEvidence.confirmedDirectSupport(null, pcm, pcm))
    }
}
