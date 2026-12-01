package com.nuvio.tv.core.player

import com.nuvio.tv.data.local.AudioLanguageOption
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.domain.model.DebridStreamLanguage
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamQuality
import org.junit.Assert.*
import org.junit.Test

class PlaybackLanguageChoiceTest {
    @Test fun defaultReturnsIdenticalObjects() {
        val source = DebridStreamPreferences()
        val player = PlayerSettings()
        assertSame(source, PlaybackLanguageChoice.DEFAULT.sourcePreferences(source))
        assertSame(player, PlaybackLanguageChoice.DEFAULT.playerSettings(player))
    }

    @Test fun dubbedRequiresPortugueseWithoutChangingQualityOrGroups() {
        val base = DebridStreamPreferences(
            preferredQualities = listOf(DebridStreamQuality.BLURAY_REMUX),
            preferredReleaseGroups = listOf("group"),
            excludedLanguages = listOf(DebridStreamLanguage.PT, DebridStreamLanguage.EN)
        )
        val effective = PlaybackLanguageChoice.DUBBED.sourcePreferences(base)
        assertEquals(listOf(DebridStreamLanguage.PT), effective.requiredLanguages)
        assertEquals(listOf(DebridStreamLanguage.PT), effective.preferredLanguages)
        assertEquals(listOf(DebridStreamLanguage.EN), effective.excludedLanguages)
        assertEquals(base, effective.copy(
            requiredLanguages = base.requiredLanguages,
            preferredLanguages = base.preferredLanguages,
            excludedLanguages = base.excludedLanguages
        ))
    }

    @Test fun dubbedUsesNativeForcedSubtitlePreference() {
        val base = PlayerSettings()
        val effective = PlaybackLanguageChoice.DUBBED.playerSettings(base)
        assertEquals("pt-BR", effective.preferredAudioLanguage)
        assertEquals("pt", effective.secondaryPreferredAudioLanguage)
        assertTrue(effective.subtitleStyle.useForcedSubtitles)
        assertFalse(effective.subtitleStyle.preferAddonSubtitles)
        assertEquals(base, effective.copy(
            preferredAudioLanguage = base.preferredAudioLanguage,
            secondaryPreferredAudioLanguage = base.secondaryPreferredAudioLanguage,
            subtitleStyle = base.subtitleStyle
        ))
    }

    @Test fun subtitledDoesNotRequireAdvertisedSubtitleOrDubbedSource() {
        val base = DebridStreamPreferences(
            requiredLanguages = listOf(DebridStreamLanguage.PT),
            requiredSubtitleLanguages = listOf("en"),
            requiredQualities = listOf(DebridStreamQuality.BLURAY_REMUX)
        )
        val effective = PlaybackLanguageChoice.SUBTITLED.sourcePreferences(base)
        assertTrue(effective.requiredLanguages.isEmpty())
        assertTrue(effective.requiredSubtitleLanguages.isEmpty())
        assertEquals(listOf("pt-BR", "pt"), effective.preferredSubtitleLanguages)
        assertEquals(base.requiredQualities, effective.requiredQualities)
        assertEquals(base.preferredReleaseGroups, effective.preferredReleaseGroups)
    }

    @Test fun subtitledUsesOriginalAudioAndEmbeddedFirst() {
        val base = PlayerSettings()
        val effective = PlaybackLanguageChoice.SUBTITLED.playerSettings(base)
        assertEquals(AudioLanguageOption.ORIGINAL, effective.preferredAudioLanguage)
        assertNull(effective.secondaryPreferredAudioLanguage)
        assertEquals("pt-BR", effective.subtitleStyle.preferredLanguage)
        assertEquals("pt", effective.subtitleStyle.secondaryPreferredLanguage)
        assertFalse(effective.subtitleStyle.useForcedSubtitles)
        assertFalse(effective.subtitleStyle.preferAddonSubtitles)
    }

    @Test fun sessionsDoNotMutateTheirBase() {
        val base = PlayerSettings(preferredAudioLanguage = "ja")
        val a = PlaybackLanguageChoice.DUBBED.playerSettings(base)
        val b = PlaybackLanguageChoice.SUBTITLED.playerSettings(base)
        assertEquals("pt-BR", a.preferredAudioLanguage)
        assertEquals(AudioLanguageOption.ORIGINAL, b.preferredAudioLanguage)
        assertEquals("ja", base.preferredAudioLanguage)
        assertSame(base, PlaybackLanguageChoice.DEFAULT.playerSettings(base))
    }
}
