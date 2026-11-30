package com.nuvio.tv.core.player

internal enum class CinemaSelectionMode { ADVANCED, AUTOMATIC }
internal enum class CinemaQuality { MAXIMUM, BALANCED, ECONOMY }
internal enum class CinemaLanguage { DUBBED, SUBTITLED }
internal enum class CinemaFallback { MANUAL, ASK, AUTOMATIC }
internal enum class CinemaRemember { PLAYBACK, SERIES, PROFILE }

internal fun CinemaLanguage.alternative() = when (this) {
    CinemaLanguage.DUBBED -> CinemaLanguage.SUBTITLED
    CinemaLanguage.SUBTITLED -> CinemaLanguage.DUBBED
}

internal data class CinemaPlaybackIntent(val language: CinemaLanguage, val profileRevision: Long) {
    fun encode() = "$profileRevision:${language.name}"

    fun owns(profileId: Int, activeProfileId: Int, activeRevision: Long) =
        profileId == activeProfileId && profileRevision == activeRevision

    companion object {
        fun decode(value: String?): CinemaPlaybackIntent? {
            val revision = value?.substringBefore(':')?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val language = CinemaLanguage.entries.firstOrNull { it.name == value.substringAfter(':') } ?: return null
            return CinemaPlaybackIntent(language, revision)
        }
    }
}

internal data class CinemaPreferences(
    val enabled: Boolean = false,
    val quality: CinemaQuality = CinemaQuality.BALANCED,
    val language: CinemaLanguage? = null,
    val fallback: CinemaFallback = CinemaFallback.MANUAL,
    val limitToFullHd: Boolean = false,
    val allowRemux: Boolean = false,
    val selectionMode: CinemaSelectionMode = CinemaSelectionMode.ADVANCED
)
