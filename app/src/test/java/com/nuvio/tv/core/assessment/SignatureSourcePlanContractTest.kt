package com.nuvio.tv.core.assessment

import com.nuvio.tv.domain.model.DebridStreamEncode as Encode
import com.nuvio.tv.domain.model.DebridStreamQuality as Quality
import com.nuvio.tv.domain.model.DebridStreamResolution as Resolution
import com.nuvio.tv.domain.model.DebridStreamPreferences
import org.junit.Assert.*
import org.junit.Test

class SignatureSourcePlanContractTest {
    private val caps = AssessmentSourceCapabilities(Resolution.P2160, null,
        mapOf(Encode.HEVC to true), mapOf(Encode.HEVC to true), null)

    @Test fun essentialCapsUpperResolutionsAndRestoresOwnedFields() {
        val before = DebridStreamPreferences(
            excludedResolutions = listOf(Resolution.P576),
            preferredReleaseGroups = listOf("manual-group"), preferConfirmedCache = false)
        val plan = requireNotNull(signatureSourcePlan(before, caps, SignatureQuality.ESSENTIAL))
        assertTrue(plan.recommended.requiredResolutions.all { it.value in 1..1080 })
        assertTrue(Resolution.P480 in plan.recommended.requiredResolutions)
        assertFalse(Resolution.P576 in plan.recommended.requiredResolutions)
        assertEquals(Quality.WEB_DL, plan.recommended.preferredQualities.first())
        assertTrue(Quality.BLURAY_REMUX in plan.recommended.excludedQualities)
        assertTrue(plan.recommended.excludedQualities.containsAll(before.excludedQualities))
        assertTrue(plan.recommended.preferConfirmedCache)
        assertEquals(before, plan.restore(plan.recommended))
        val edited = plan.recommended.copy(preferredReleaseGroups = listOf("new-manual-group"))
        assertEquals(before.copy(preferredReleaseGroups = listOf("new-manual-group")), plan.restore(edited))
    }

    @Test fun ultraKeepsOtherQualityExclusions() {
        val before = DebridStreamPreferences()
        val plan = requireNotNull(signatureSourcePlan(before, caps, SignatureQuality.ULTRA))
        assertEquals(Quality.BLURAY_REMUX, plan.recommended.preferredQualities.first())
        assertTrue(Resolution.P2160 in plan.recommended.requiredResolutions)
        assertTrue(plan.recommended.excludedQualities.containsAll(before.excludedQualities))
        assertEquals(before, plan.restore(plan.recommended))
    }

    @Test fun cinema4kPrefersWebDlWithoutExcludingRemux() {
        val before = DebridStreamPreferences()
        val plan = requireNotNull(signatureSourcePlan(before, caps, SignatureQuality.CINEMA))
        assertEquals(Quality.WEB_DL, plan.recommended.preferredQualities.first())
        assertFalse(Quality.BLURAY_REMUX in plan.recommended.excludedQualities)
        assertTrue(Resolution.P2160 in plan.recommended.requiredResolutions)
        assertEquals(before, plan.restore(plan.recommended))
    }

    @Test fun incompatibleRequiredQualityDoesNotProduceAPlan() {
        val before = DebridStreamPreferences(requiredQualities = listOf(Quality.BLURAY_REMUX))
        assertNull(signatureSourcePlan(before, caps, SignatureQuality.ESSENTIAL))
    }
}
