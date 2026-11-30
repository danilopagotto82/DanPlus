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
        val speed = reliableSpeed(sample)
        val reliable = speed != null
        val unmetered = device.metered == false
        val largeFiles = reliable && unmetered && (speed ?: 0.0) >= 200.0
        val highQuality = reliable && unmetered && (speed ?: 0.0) >= 120.0
        val economy = device.metered == true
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
            // A lightweight 4K file can fit even a modest connection.
            limitToFullHd = device.resolutionCeiling <= 1080 || !unmetered,
            allowRemux = quality == CinemaQuality.MAXIMUM && largeFiles,
            selectionMode = CinemaSelectionMode.AUTOMATIC
        )
    }

    fun reliableSpeed(sample: NetworkSample?): Double? {
        if (sample == null || !sample.completed || sample.failedWorkers != 0 ||
            sample.latencyMs == null || sample.latencyMs !in 1L..100L) return null
        return sample.mbps?.takeIf { it.isFinite() && it > 0 }
    }

    fun effective(settings: CinemaPreferences, device: CinemaDevice, sample: NetworkSample?): CinemaPreferences =
        if (settings.selectionMode == CinemaSelectionMode.AUTOMATIC)
            recommend(device, sample, settings.language).copy(enabled = settings.enabled, fallback = settings.fallback)
        else settings
}
