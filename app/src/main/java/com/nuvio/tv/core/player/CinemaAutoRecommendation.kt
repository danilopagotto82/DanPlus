package com.nuvio.tv.core.player

/**
 * Conservative initial recommendations, not a guarantee of source throughput.
 * Hardware compatibility filters still apply at playback time.
 * Only used after explicit opt-in; never overwrite an advanced user's settings.
 */
internal object CinemaAutoRecommendation {
    data class NetworkSample(
        val mbps: Double?,
        val latencyMs: Long?,
        val failedWorkers: Int,
        val completed: Boolean
    )

    fun recommend(device: CinemaDevice, sample: NetworkSample?, language: CinemaLanguage?): CinemaPreferences {
        val speed = sample?.mbps?.takeIf { it.isFinite() && it > 0 }
        val reliable = sample?.completed == true && speed != null &&
            sample.latencyMs != null && sample.latencyMs in 1L..100L && sample.failedWorkers == 0
        val unmetered = device.metered == false
        val largeFiles = reliable && unmetered && (speed ?: 0.0) >= 200.0
        val highQuality = reliable && unmetered && (speed ?: 0.0) >= 120.0
        val economy = device.metered == true || (speed != null && speed < 15.0)
        val quality = when {
            economy -> CinemaQuality.ECONOMY
            highQuality -> CinemaQuality.MAXIMUM
            else -> CinemaQuality.BALANCED
        }
        return CinemaPreferences(
            enabled = true,
            quality = quality,
            language = language,
            // The user must approve a different language; no silent substitution.
            fallback = CinemaFallback.ASK,
            limitToFullHd = device.resolutionCeiling <= 1080 || !reliable ||
                !unmetered || (speed ?: 0.0) < 25.0,
            allowRemux = quality == CinemaQuality.MAXIMUM && largeFiles
        )
    }
}
