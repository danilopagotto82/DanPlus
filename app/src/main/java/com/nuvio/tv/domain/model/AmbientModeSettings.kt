package com.nuvio.tv.domain.model

data class AmbientModeSettings(
    val enabled: Boolean = DEFAULT_ENABLED,
    val timeoutMinutes: Int = DEFAULT_TIMEOUT_MINUTES,
    val catalogKeys: List<String> = emptyList(),
    val trailersEnabled: Boolean = false,
    val trailerVolumePercent: Int = 0
) {
    companion object {
        const val DEFAULT_ENABLED = false
        const val DEFAULT_TIMEOUT_MINUTES = 5
        const val MAX_CATALOGS = 3
        val TIMEOUT_OPTIONS_MINUTES = listOf(1, 2, 5, 10, 15, 30)
        val TRAILER_VOLUME_OPTIONS = listOf(0, 10, 25, 50, 75, 100)
    }
}
