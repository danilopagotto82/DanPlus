package com.nuvio.tv.core.assessment

import com.nuvio.tv.data.local.PlayerSettings
import org.junit.Assert.*
import org.junit.Test

class AssessmentAudioPresetTest {
    @Test fun explicitStereoHdmiOnly() {
        val original = AssessmentAudioPreset.capture(PlayerSettings())
        val pcm = AssessmentAudioPreset.recommend(AssessmentAudioTopology.TV_STEREO, true, original)!!
        assertFalse(pcm.ac3 || pcm.eac3 || pcm.trueHd || pcm.dts || pcm.dtsHd)
        assertEquals("CH_2_0", pcm.channels.name)
        assertEquals("DECODE_PCM", pcm.handling.name)
        assertNull(AssessmentAudioPreset.recommend(AssessmentAudioTopology.TV_STEREO, false, original))
        assertNull(AssessmentAudioPreset.recommend(AssessmentAudioTopology.TV_STEREO, true, pcm))
        listOf(AssessmentAudioTopology.TV, AssessmentAudioTopology.SOUNDBAR, AssessmentAudioTopology.RECEIVER,
            AssessmentAudioTopology.UNKNOWN).forEach { assertNull(AssessmentAudioPreset.recommend(it, true, original)) }
    }

    @Test fun snapshotRoundTrip() {
        val original = AssessmentAudioPreset.capture(PlayerSettings())
        assertEquals(original, AssessmentAudioPreset.read(original.json()))
    }
}
