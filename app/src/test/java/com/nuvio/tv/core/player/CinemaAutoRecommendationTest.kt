package com.nuvio.tv.core.player

import org.junit.Assert.*
import org.junit.Test

class CinemaAutoRecommendationTest {
    private val tv = CinemaDevice(maxHeight = 2160, metered = false)
    private fun sample(speed: Double, latency: Long = 25, failures: Int = 0) =
        CinemaAutoRecommendation.NetworkSample(speed, latency, failures, completed = true)

    @Test fun fastUnmeteredConnectionAllowsMaximumAndRemux() {
        val result = CinemaAutoRecommendation.recommend(tv, sample(400.0), CinemaLanguage.DUBBED)
        assertTrue(result.enabled)
        assertEquals(CinemaQuality.MAXIMUM, result.quality)
        assertEquals(CinemaLanguage.DUBBED, result.language)
        assertEquals(CinemaFallback.ASK, result.fallback)
        assertTrue(result.allowRemux)
        assertFalse(result.limitToFullHd)
    }

    @Test fun mediumConnectionUsesBalancedWithoutRemux() {
        val result = CinemaAutoRecommendation.recommend(tv, sample(60.0), null)
        assertEquals(CinemaQuality.BALANCED, result.quality)
        assertFalse(result.allowRemux)
        assertFalse(result.limitToFullHd)
        assertNull(result.language)
    }

    @Test fun slowOrMeteredConnectionPrefersEconomyAndFullHdCap() {
        for (result in listOf(
            CinemaAutoRecommendation.recommend(tv, sample(10.0), null),
            CinemaAutoRecommendation.recommend(tv.copy(metered = true), sample(400.0), null)
        )) {
            assertEquals(CinemaQuality.ECONOMY, result.quality)
            assertTrue(result.limitToFullHd)
            assertFalse(result.allowRemux)
        }
    }

    @Test fun uncertainMeasurementsNeverEnableRemux() {
        val samples = listOf(null, sample(Double.NaN), sample(400.0, failures = 1),
            sample(400.0, latency = 300), sample(400.0).copy(completed = false))
        for (value in samples) {
            val result = CinemaAutoRecommendation.recommend(tv, value, null)
            assertEquals(CinemaQuality.BALANCED, result.quality)
            assertFalse(result.allowRemux)
            assertTrue(result.limitToFullHd)
        }
    }

    @Test fun unknownDisplayDoesNotPermitAutomatic4k() {
        val result = CinemaAutoRecommendation.recommend(tv.copy(maxHeight = null), sample(300.0), null)
        assertTrue(result.limitToFullHd)
    }
}
