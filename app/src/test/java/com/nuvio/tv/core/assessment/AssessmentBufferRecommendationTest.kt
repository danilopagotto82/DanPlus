package com.nuvio.tv.core.assessment

import org.junit.Assert.*
import org.junit.Test

class AssessmentBufferRecommendationTest {
    private fun option(kind: ProfileKind, min: Int, capped: Int? = null) =
        IntentProfileOption(kind, "", "", 3000, 5000, min, capped)
    private val profiles = listOf(option(ProfileKind.BALANCED, 20000), option(ProfileKind.STALL_RESISTANT, 30000))

    @Test fun stableWithHeadroom() {
        assertEquals(ProfileKind.BALANCED, AssessmentBufferRecommendation.choose(.1, 190.0, 50.0,
            AssessmentBitrateScope.VIDEO_TRACK, profiles))
    }
    @Test fun lowHeadroomOrVariationFavorsReserve() {
        assertEquals(ProfileKind.STALL_RESISTANT, AssessmentBufferRecommendation.choose(.35, 190.0, 50.0,
            AssessmentBitrateScope.FILE_AVERAGE, profiles))
        assertEquals(ProfileKind.STALL_RESISTANT, AssessmentBufferRecommendation.choose(.1, 80.0, 50.0,
            AssessmentBitrateScope.VIDEO_TRACK, profiles))
    }
    @Test fun noEvidenceOrInsufficientThroughputDoesNotSuggest() {
        assertNull(AssessmentBufferRecommendation.choose(null, 190.0, 50.0, AssessmentBitrateScope.FILE_AVERAGE, profiles))
        assertNull(AssessmentBufferRecommendation.choose(.1, 51.0, 50.0, AssessmentBitrateScope.VIDEO_TRACK, profiles))
        assertNull(AssessmentBufferRecommendation.choose(.1, 190.0, null, AssessmentBitrateScope.UNKNOWN, profiles))
    }
    @Test fun noSafeProfileWhenBothAreCapped() {
        val limited = listOf(option(ProfileKind.BALANCED, 10000, 20000), option(ProfileKind.STALL_RESISTANT, 10000, 30000))
        assertNull(AssessmentBufferRecommendation.choose(.4, 190.0, 50.0, AssessmentBitrateScope.FILE_AVERAGE, limited))
    }
    @Test fun totalBitrateRejectsUnknownAndOverflow() {
        assertNull(AssessmentBufferRecommendation.estimatedTotalMbps(50.0, AssessmentBitrateScope.UNKNOWN))
        assertNull(AssessmentBufferRecommendation.estimatedTotalMbps(Double.MAX_VALUE, AssessmentBitrateScope.VIDEO_TRACK))
        assertEquals(62.5, AssessmentBufferRecommendation.estimatedTotalMbps(50.0, AssessmentBitrateScope.VIDEO_TRACK)!!, 0.0001)
    }
    @Test fun memoryCappedReserveDoesNotBecomeBestChoice() {
        val limited = listOf(option(ProfileKind.BALANCED, 20000), option(ProfileKind.STALL_RESISTANT, 20000, 30000))
        assertEquals(ProfileKind.BALANCED, AssessmentBufferRecommendation.choose(.4, 190.0, 50.0,
            AssessmentBitrateScope.FILE_AVERAGE, limited))
    }
}
