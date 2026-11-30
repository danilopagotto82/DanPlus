package com.nuvio.tv.core.player

/** A network sample is an estimate, not a guarantee of CDN or peak bitrate. */
internal object CinemaBandwidthPolicy {
    enum class Fit { WITHIN_BUDGET, UNKNOWN, ABOVE_BUDGET }

    // Initial conservative policy; calibrate against real playback on Shield and Fire.
    fun budgetMbps(measuredMbps: Double?): Double? =
        measuredMbps?.takeIf { it.isFinite() && it > 0 }?.times(0.5)

    fun averageMbps(sizeBytes: Long?, durationMs: Long?): Double? {
        if (sizeBytes == null || sizeBytes <= 0 || durationMs == null || durationMs <= 0) return null
        return sizeBytes.toDouble() * 8.0 / (durationMs.toDouble() * 1000.0)
    }

    fun classify(sizeBytes: Long?, durationMs: Long?, measuredMbps: Double?): Fit {
        val budget = budgetMbps(measuredMbps) ?: return Fit.UNKNOWN
        val bitrate = averageMbps(sizeBytes, durationMs) ?: return Fit.UNKNOWN
        return if (bitrate <= budget) Fit.WITHIN_BUDGET else Fit.ABOVE_BUDGET
    }

    /** Preserve existing quality order among feasible candidates; no resolution cap.
     * Unknowns are not declared safe. Manual selection remains unaffected.
     */
    fun <T> feasibleInQualityOrder(
        ranked: List<T>, measuredMbps: Double?,
        sizeBytes: (T) -> Long?, durationMs: (T) -> Long?
    ): List<T> = ranked.filter {
        classify(sizeBytes(it), durationMs(it), measuredMbps) == Fit.WITHIN_BUDGET
    }
}
