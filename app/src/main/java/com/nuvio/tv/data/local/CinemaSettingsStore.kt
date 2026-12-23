package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.player.CINEMA_AUTOMATIC_HOMOLOGATED
import com.nuvio.tv.core.player.automaticEntry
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

    internal suspend fun automaticEntryPreferences(profileId: Int, homologated: Boolean = CINEMA_AUTOMATIC_HOMOLOGATED): CinemaPreferences? =
        if (!homologated) null else preferences(profileId).first().automaticEntry(homologated)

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

    /** No implicit opt-in and no whole-store replacement. Caller must hold a current assessment. */
    internal suspend fun applyAssessedPreset(
        proposal: com.nuvio.tv.core.player.CinemaPresetProposal, confirmed: Boolean,
        currentOwner: () -> Pair<Int, Long>?, assessmentCurrent: () -> Boolean
    ): Boolean {
        fun current() = currentOwner() == (proposal.profileId to proposal.profileRevision) && assessmentCurrent()
        if (!confirmed || !current() || proposal.before == proposal.after) return false
        var applied = false
        store(proposal.profileId).edit { prefs ->
            if (!current() || read(prefs) != proposal.before) return@edit
            // Only these three fields belong to the proposed technical preset.
            prefs[quality] = proposal.after.quality.name
            prefs[limitToFullHd] = proposal.after.limitToFullHd
            prefs[allowRemux] = proposal.after.allowRemux
            check(current()) { "Cinema assessment scope changed" }
            applied = true
        }
        return applied
    }

    /** Same-session undo; compare the technical fields and leave later personal changes intact. */
    internal suspend fun revertAssessedPreset(
        proposal: com.nuvio.tv.core.player.CinemaPresetProposal, confirmed: Boolean,
        currentOwner: () -> Pair<Int, Long>?
    ): Boolean {
        fun current() = currentOwner() == (proposal.profileId to proposal.profileRevision)
        if (!confirmed || !current() || proposal.before == proposal.after) return false
        var reverted = false
        store(proposal.profileId).edit { prefs ->
            val live = read(prefs)
            if (!current() || live.quality != proposal.after.quality ||
                live.limitToFullHd != proposal.after.limitToFullHd || live.allowRemux != proposal.after.allowRemux) return@edit
            prefs[quality] = proposal.before.quality.name
            prefs[limitToFullHd] = proposal.before.limitToFullHd
            prefs[allowRemux] = proposal.before.allowRemux
            check(current()) { "Cinema undo scope changed" }
            reverted = true
        }
        return reverted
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
