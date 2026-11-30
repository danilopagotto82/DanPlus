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

    @Test fun slowUnmeteredPreservesQualityWhileMeteredPrefersEconomy() {
        val slow = CinemaAutoRecommendation.recommend(tv, sample(10.0), null)
        val metered = CinemaAutoRecommendation.recommend(tv.copy(metered = true), sample(400.0), null)
        assertEquals(CinemaQuality.BALANCED, slow.quality)
        assertFalse(slow.limitToFullHd)
        assertEquals(CinemaQuality.ECONOMY, metered.quality)
        assertTrue(metered.limitToFullHd)
        assertFalse(slow.allowRemux)
        assertFalse(metered.allowRemux)
    }

    @Test fun uncertainMeasurementsNeverEnableRemux() {
        val samples = listOf(null, sample(Double.NaN), sample(400.0, failures = 1),
            sample(400.0, latency = 300), sample(400.0).copy(completed = false))
        for (value in samples) {
            val result = CinemaAutoRecommendation.recommend(tv, value, null)
            assertEquals(CinemaQuality.BALANCED, result.quality)
            assertFalse(result.allowRemux)
            assertFalse(result.limitToFullHd)
        }
    }

    @Test fun advancedModePreservesAllManualChoices() {
        val settings = CinemaPreferences(enabled = true, quality = CinemaQuality.MAXIMUM,
            fallback = CinemaFallback.MANUAL, allowRemux = true, limitToFullHd = true)
        assertEquals(settings, CinemaAutoRecommendation.effective(settings, tv, sample(10.0)))
        val automatic = settings.copy(selectionMode = CinemaSelectionMode.AUTOMATIC)
        assertEquals(CinemaFallback.MANUAL, CinemaAutoRecommendation.effective(automatic, tv, sample(60.0)).fallback)
    }

    @Test fun unknownDisplayDoesNotPermitAutomatic4k() {
        val result = CinemaAutoRecommendation.recommend(tv.copy(maxHeight = null), sample(300.0), null)
        assertTrue(result.limitToFullHd)
    }
}
