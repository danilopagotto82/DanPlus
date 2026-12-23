package com.nuvio.tv.core.assessment

import com.nuvio.tv.core.formatcheck.*
import com.nuvio.tv.domain.model.DebridStreamEncode as Encode
import com.nuvio.tv.domain.model.DebridStreamResolution as Resolution
import com.nuvio.tv.ui.screens.player.AudioCapabilityReport.DirectSupport
import org.junit.Assert.*
import org.junit.Test

class AssessmentDeepEvidenceTest {
    private val caps = AssessmentSourceCapabilities(Resolution.P2160, null,
        mapOf(Encode.AVC to true, Encode.AV1 to null),
        mapOf(Encode.HEVC to true, Encode.AV1 to false),
        DirectSupport(true,true,true,true,true))
    private fun evidence(vararg rows: ClipResult) = SavedFormatCheck(1L,true,"hdmi",rows.toList(),"a".repeat(64))
    private fun fail(id: String) = ClipResult(id,FormatVerdict.FAILED)
    @Test fun fingerprintAndFullModeAreRequired() {
        val saved = evidence(fail("fc22"))
        assertTrue(AssessmentDeepEvidence.usable(saved,"a".repeat(64)))
        assertFalse(AssessmentDeepEvidence.usable(saved,"b".repeat(64)))
        assertFalse(AssessmentDeepEvidence.usable(saved.copy(withTvAnswers=false),"a".repeat(64)))
        assertFalse(AssessmentDeepEvidence.usable(saved.copy(assessmentFingerprint=null),null))
    }
    @Test fun partialFailureDoesNotWithholdCodec() {
        val result = AssessmentDeepEvidence.restrict(caps,evidence(fail("fc22")))
        assertEquals(true,result.ultraHdCodecs[Encode.HEVC])
        assertEquals(false,result.ultraHdCodecs[Encode.AV1])
        assertNull(result.fullHdCodecs[Encode.AV1])
    }
    @Test fun repeatedRelevantFailuresCanWithholdButInterruptedCannot() {
        assertEquals(false,AssessmentDeepEvidence.restrict(caps,evidence(fail("fc22"),fail("fc23"))).ultraHdCodecs[Encode.HEVC])
        assertEquals(true,AssessmentDeepEvidence.restrict(caps,evidence(fail("fc22"),
            fail("fc23").copy(settingNotes=listOf(FormatSettingNote.CLOSED_APP_LAST_RUN)))).ultraHdCodecs[Encode.HEVC])
    }
}
