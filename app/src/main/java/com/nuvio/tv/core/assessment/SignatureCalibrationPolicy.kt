package com.nuvio.tv.core.assessment

/** Estimated link capacity is not a measured stream speed. No playback or network request here. */
internal enum class SignatureQuality(val ceiling: Int, val remux: Boolean, val bitrateEstimateMbps: Double) {
    BASIC(720, false, 10.0), ESSENTIAL(1080, false, 20.0),
    CINEMA(2160, false, 45.0), ULTRA(2160, true, 100.0)
}
internal data class SignatureCapabilities(
    val fullHd: Boolean, val ultraHd: Boolean, val hevc4k: Boolean,
    val ramBytes: Long, val validatedNetwork: Boolean, val estimatedMbps: Int?,
    val knownShield: Boolean
)
internal fun signatureQuality(c: SignatureCapabilities): SignatureQuality {
    val mbps = c.estimatedMbps
    val gib = 1024L * 1024L * 1024L
    if (!c.fullHd && !c.ultraHd) return SignatureQuality.BASIC
    if (c.validatedNetwork && mbps != null && mbps < 20) return SignatureQuality.BASIC
    if (!c.validatedNetwork || (mbps != null && mbps < 65) || !c.ultraHd || c.ramBytes < 1500L * 1024 * 1024)
        return if (c.fullHd) SignatureQuality.ESSENTIAL else SignatureQuality.BASIC
    if (c.hevc4k && c.ramBytes >= 5 * gib / 2) {
        if (c.knownShield && (mbps == null || mbps >= 90)) return SignatureQuality.ULTRA
        if (!c.knownShield && mbps != null && mbps >= 150) return SignatureQuality.ULTRA
    }
    return SignatureQuality.CINEMA
}
