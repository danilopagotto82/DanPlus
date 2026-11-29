package com.nuvio.tv.core.player

internal enum class CinemaQuality { MAXIMUM, BALANCED, ECONOMY }
internal enum class CinemaLanguage { DUBBED, SUBTITLED }
internal enum class CinemaFallback { MANUAL, ASK, AUTOMATIC }
internal enum class CinemaRemember { PLAYBACK, SERIES, PROFILE }

internal data class CinemaPreferences(
    val enabled: Boolean = false,
    val quality: CinemaQuality = CinemaQuality.BALANCED,
    val language: CinemaLanguage? = null,
    val fallback: CinemaFallback = CinemaFallback.MANUAL,
    val limitToFullHd: Boolean = false,
    val allowRemux: Boolean = false
)
