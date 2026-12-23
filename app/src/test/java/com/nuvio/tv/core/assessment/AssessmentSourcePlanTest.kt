package com.nuvio.tv.core.assessment

import com.nuvio.tv.domain.model.DebridStreamEncode as Encode
import com.nuvio.tv.domain.model.DebridStreamResolution as Resolution
import com.nuvio.tv.domain.model.DebridStreamPreferences
import org.junit.Assert.*
import org.junit.Test

class AssessmentSourcePlanTest {
    private val base = DebridStreamPreferences(preferredReleaseGroups = listOf("approved-group"))
    private fun caps(resolution: Resolution?, fullHd: Boolean? = null, ultraHd: Boolean? = null) =
        AssessmentSourceCapabilities(resolution, null, mapOf(Encode.HEVC to fullHd), mapOf(Encode.HEVC to ultraHd), null)

    @Test fun fullHdIsPromotedWithoutChangingReleaseGroupsOrRequiredQuality() {
        val plan = assessSourcePreferences(base, caps(Resolution.P1080, true, false), AssessmentSourceHeadroom.UNKNOWN)
        assertEquals(Resolution.P1080, plan.recommended.preferredResolutions.first())
        assertEquals(base.preferredReleaseGroups, plan.recommended.preferredReleaseGroups)
        assertEquals(base.requiredQualities, plan.recommended.requiredQualities)
        assertEquals(base.excludedEncodes, plan.recommended.excludedEncodes)
        assertEquals(base, plan.restore(plan.recommended))
    }

    @Test fun known4kWithHeadroomIsPromoted() {
        val original = base.copy(preferredResolutions = listOf(Resolution.P1080, Resolution.P2160))
        val plan = assessSourcePreferences(original, caps(Resolution.P2160, true, true), AssessmentSourceHeadroom.ENOUGH)
        assertEquals(Resolution.P2160, plan.recommended.preferredResolutions.first())
        assertEquals(Resolution.P2160, plan.evaluatedResolution)
    }

    @Test fun limited4kUsesKnownFullHd() {
        val plan = assessSourcePreferences(base, caps(Resolution.P2160, true, true), AssessmentSourceHeadroom.LIMITED)
        assertEquals(Resolution.P1080, plan.recommended.preferredResolutions.first())
    }

    @Test fun unknownCapabilitiesKeepExistingConfiguration() {
        val plan = assessSourcePreferences(base, caps(null), AssessmentSourceHeadroom.UNKNOWN)
        assertEquals(base, plan.recommended)
        assertTrue(plan.fields.isEmpty())
        assertNull(plan.evaluatedResolution)
    }

    @Test fun restorePreservesUnrelatedEditsAndSelectionCanBeDeclined() {
        val plan = assessSourcePreferences(base, caps(Resolution.P1080, true, false), AssessmentSourceHeadroom.UNKNOWN)
        val edited = plan.recommended.copy(preferredReleaseGroups = listOf("new-group"))
        assertEquals(base.copy(preferredReleaseGroups = listOf("new-group")), plan.restore(edited))
        assertEquals(base, plan.select(emptySet()).recommended)
    }

    @Test fun alreadyPreferredResolutionIsEvaluatedWithoutMutation() {
        val original = base.copy(preferredResolutions = listOf(Resolution.P1080, Resolution.P2160))
        val plan = assessSourcePreferences(original, caps(Resolution.P1080), AssessmentSourceHeadroom.UNKNOWN)
        assertTrue(AssessmentSourceField.RESOLUTION in plan.evaluatedFields)
        assertEquals(Resolution.P1080, plan.evaluatedResolution)
        assertFalse(AssessmentSourceField.RESOLUTION in plan.fields)
        assertFalse(AssessmentSourceField.AUDIO_FORMAT in plan.evaluatedFields)
    }
}