package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.player.CinemaFallback
import com.nuvio.tv.core.player.CinemaLanguage
import com.nuvio.tv.core.player.CinemaPreferences
import com.nuvio.tv.core.player.CinemaQuality
import com.nuvio.tv.core.player.CinemaSelectionMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

internal const val CINEMA_SETTINGS_STORE = "cinema_inteligente"

@Singleton
class CinemaSettingsStore @Inject constructor(private val factory: ProfileDataStoreFactory) {
    private fun store(profileId: Int) = factory.get(profileId, CINEMA_SETTINGS_STORE)

    internal fun preferences(profileId: Int) = store(profileId).data.map(::read)

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun enabledFor(profiles: Flow<Int>) =
        profiles.flatMapLatest { profileId -> preferences(profileId).map { it.enabled } }

    internal suspend fun seriesLanguage(profileId: Int, seriesId: String): CinemaLanguage? {
        val name = store(profileId).data.first()[seriesLanguageKey(seriesId)]
        return CinemaLanguage.entries.find { it.name == name }
    }

    internal suspend fun rememberSeriesLanguage(profileId: Int, seriesId: String, selected: CinemaLanguage) {
        store(profileId).edit { if (it[enabled] == true) it[seriesLanguageKey(seriesId)] = selected.name }
    }

    internal suspend fun save(profileId: Int, settings: CinemaPreferences) {
        store(profileId).edit {
            it[enabled] = settings.enabled
            it[quality] = settings.quality.name
            it[fallback] = settings.fallback.name
            it[limitToFullHd] = settings.limitToFullHd
            it[allowRemux] = settings.allowRemux
            it[selectionMode] = settings.selectionMode.name
            val selectedLanguage = settings.language
            if (selectedLanguage == null) it.remove(language) else it[language] = selectedLanguage.name
        }
    }

    internal suspend fun rememberLanguage(profileId: Int, selected: CinemaLanguage) {
        store(profileId).edit { if (it[enabled] == true) it[language] = selected.name }
    }

    private companion object {
        val enabled = booleanPreferencesKey("enabled")
        val quality = stringPreferencesKey("quality")
        val language = stringPreferencesKey("language")
        val fallback = stringPreferencesKey("fallback")
        val limitToFullHd = booleanPreferencesKey("limit_to_full_hd")
        val allowRemux = booleanPreferencesKey("allow_remux")
        val selectionMode = stringPreferencesKey("selection_mode")
        fun seriesLanguageKey(id: String) = stringPreferencesKey("series_language|$id")

        fun read(prefs: Preferences) = CinemaPreferences(
            enabled = prefs[enabled] == true,
            quality = CinemaQuality.entries.find { it.name == prefs[quality] } ?: CinemaQuality.BALANCED,
            language = CinemaLanguage.entries.find { it.name == prefs[language] },
            fallback = CinemaFallback.entries.find { it.name == prefs[fallback] } ?: CinemaFallback.MANUAL,
            limitToFullHd = prefs[limitToFullHd] == true,
            allowRemux = prefs[allowRemux] == true,
            selectionMode = CinemaSelectionMode.entries.find { it.name == prefs[selectionMode] } ?: CinemaSelectionMode.ADVANCED
        )
    }
}
