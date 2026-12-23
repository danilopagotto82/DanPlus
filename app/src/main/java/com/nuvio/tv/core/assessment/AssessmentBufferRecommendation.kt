package com.nuvio.tv.core.assessment

/** A preference recommendation, not a prediction of actual buffering times. */
internal object AssessmentBufferRecommendation {
    fun estimatedTotalMbps(bitrateMbps: Double?, scope: AssessmentBitrateScope): Double? {
        if (scope == AssessmentBitrateScope.UNKNOWN) return null
        val bitrate = bitrateMbps?.takeIf { it.isFinite() && it > 0 } ?: return null
        return (bitrate * if (scope == AssessmentBitrateScope.VIDEO_TRACK) 1.25 else 1.0)
            .takeIf { it.isFinite() && it > 0 }
    }

    fun choose(
        stability: Double?, measuredMbps: Double?, bitrateMbps: Double?,
        bitrateScope: AssessmentBitrateScope, profiles: List<IntentProfileOption>
    ): ProfileKind? {
        val cov = stability?.takeIf { it.isFinite() && it >= 0 } ?: return null
        val speed = measuredMbps?.takeIf { it.isFinite() && it > 0 } ?: return null
        val estimatedTotal = estimatedTotalMbps(bitrateMbps, bitrateScope) ?: return null
        val ratio = speed / estimatedTotal
        if (ratio < 1.0) return null // Larger buffers cannot fix sustained insufficient throughput.
        val preferred = if (cov > 0.25 || ratio < 2.0) ProfileKind.STALL_RESISTANT else ProfileKind.BALANCED
        val option = profiles.firstOrNull { it.kind == preferred } ?: return null
        if (option.minCappedFromMs == null && option.minBufferMs >= maxOf(option.initialBufferMs, option.rebufferMs)) return preferred
        val balanced = profiles.firstOrNull { it.kind == ProfileKind.BALANCED }
        return ProfileKind.BALANCED.takeIf {
            balanced != null && balanced.minCappedFromMs == null && balanced.minBufferMs >= maxOf(balanced.initialBufferMs, balanced.rebufferMs)
        }
    }

    /**
     * Conservative stability gate (CI-AURA-02/03): never fabricates a stability-derived profile
     * when fewer than 2 qualifying stability passes were observed.
     */
    fun chooseWithStabilityFallback(
        stability: Double?,
        stabilityPassCount: Int,
        measuredMbps: Double?,
        bitrateMbps: Double?,
        bitrateScope: AssessmentBitrateScope,
        profiles: List<IntentProfileOption>
    ): ProfileKind? {
        if (stability == null || stabilityPassCount < 2) return null
        return choose(stability, measuredMbps, bitrateMbps, bitrateScope, profiles)
    }
}
