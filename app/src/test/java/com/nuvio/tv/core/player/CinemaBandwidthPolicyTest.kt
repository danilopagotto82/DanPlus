package com.nuvio.tv.core.player

import org.junit.Assert.*
import org.junit.Test

class CinemaBandwidthPolicyTest {
    private data class Source(val name: String, val size: Long?, val duration: Long? = 7_200_000)
    private val remux = Source("4K REMUX", 80_000_000_000L)
    private val web4k = Source("4K WEB-DL", 15_000_000_000L)
    private val web1080 = Source("1080p WEB-DL", 5_000_000_000L)

    @Test fun slowerConnectionKeeps4kWhenFileFits() {
        assertEquals(listOf(web4k, web1080), CinemaBandwidthPolicy.feasibleInQualityOrder(
            listOf(remux, web4k, web1080), 40.0, { it.size }, { it.duration }))
    }

    @Test fun fastConnectionPreservesQualityOrder() {
        val ranked = listOf(remux, web4k, web1080)
        assertEquals(ranked, CinemaBandwidthPolicy.feasibleInQualityOrder(
            ranked, 400.0, { it.size }, { it.duration }))
    }

    @Test fun noMetadataOrMeasurementIsNotProofOfFit() {
        val policy = CinemaBandwidthPolicy
        assertEquals(CinemaBandwidthPolicy.Fit.UNKNOWN, policy.classify(null, 7200000, 40.0))
        assertEquals(CinemaBandwidthPolicy.Fit.UNKNOWN, policy.classify(1000, null, 40.0))
        assertEquals(CinemaBandwidthPolicy.Fit.UNKNOWN, policy.classify(1000, 7200000, Double.NaN))
        assertEquals(CinemaBandwidthPolicy.Fit.UNKNOWN, policy.classify(1000, 7200000, 0.0))
    }

    @Test fun sameSizeShorterEpisodeNeedsMoreBandwidth() {
        val policy = CinemaBandwidthPolicy
        assertEquals(CinemaBandwidthPolicy.Fit.WITHIN_BUDGET, policy.classify(5_000_000_000L, 7_200_000, 40.0))
        assertEquals(CinemaBandwidthPolicy.Fit.ABOVE_BUDGET, policy.classify(5_000_000_000L, 1_200_000, 40.0))
    }

    @Test fun noCandidateFitsDoesNotSilentlySelectUnsafeSource() {
        assertTrue(CinemaBandwidthPolicy.feasibleInQualityOrder(
            listOf(remux, web4k), 5.0, { it.size }, { it.duration }).isEmpty())
    }
}
