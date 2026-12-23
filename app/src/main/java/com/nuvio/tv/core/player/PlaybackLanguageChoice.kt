package com.nuvio.tv.core.player

import com.nuvio.tv.data.local.AudioLanguageOption
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.domain.model.DebridStreamLanguage
import com.nuvio.tv.domain.model.DebridStreamPreferences

/**
 * Session-only overlay of existing source and player preferences.
 * No persistence, source discovery, ranking or track-selection logic belongs here.
 */
enum class PlaybackLanguageChoice {
    DEFAULT, DUBBED, SUBTITLED;

    fun sourcePreferences(base: DebridStreamPreferences): DebridStreamPreferences = when (this) {
        DEFAULT -> base
        DUBBED -> base.copy(
            preferredLanguages = listOf(DebridStreamLanguage.PT),
            requiredLanguages = listOf(DebridStreamLanguage.PT),
            excludedLanguages = base.excludedLanguages.filterNot { it == DebridStreamLanguage.PT },
            preferredSubtitleLanguages = emptyList(),
            requiredSubtitleLanguages = emptyList()
        )
        SUBTITLED -> base.copy(
            preferredLanguages = emptyList(),
            requiredLanguages = emptyList(),
            excludedLanguages = emptyList(),
            preferredSubtitleLanguages = listOf("pt-BR", "pt"),
            // Addon metadata cannot prove the absence of embedded subtitles.
            requiredSubtitleLanguages = emptyList()
        )
    }

    companion object {
        fun fromRoute(value: String?): PlaybackLanguageChoice? = entries.firstOrNull { it.name == value }
    }

    val usesSessionTracks: Boolean get() = this != DEFAULT

    fun playerSettings(base: PlayerSettings): PlayerSettings = when (this) {
        DEFAULT -> base
        DUBBED -> base.copy(
            preferredAudioLanguage = "pt-BR",
            secondaryPreferredAudioLanguage = "pt",
            subtitleStyle = base.subtitleStyle.copy(
                preferredLanguage = "pt-BR",
                isPreferredLanguageSystemDefault = false,
                secondaryPreferredLanguage = "pt",
                tertiaryPreferredLanguage = null,
                preferredLanguageBeforeOff = null,
                useForcedSubtitles = true,
                preferAddonSubtitles = false
            )
        )
        SUBTITLED -> base.copy(
            addonSubtitlesEnabled = true,
            preferredAudioLanguage = AudioLanguageOption.ORIGINAL,
            secondaryPreferredAudioLanguage = null,
            subtitleStyle = base.subtitleStyle.copy(
                preferredLanguage = "pt-BR",
                isPreferredLanguageSystemDefault = false,
                secondaryPreferredLanguage = "pt",
                tertiaryPreferredLanguage = null,
                preferredLanguageBeforeOff = null,
                useForcedSubtitles = false,
                preferAddonSubtitles = false
            )
        )
    }
}
