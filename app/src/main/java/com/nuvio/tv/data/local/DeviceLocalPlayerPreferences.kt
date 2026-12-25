package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import com.nuvio.tv.core.backup.editWithRestore as edit
import com.nuvio.tv.core.backup.restoreAwareCorruptionFallback
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.nuvio.tv.ui.screens.player.AspectMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Device-local player preferences that are NOT tied to any profile.
 * These values stay on the device and are never synced across devices or profiles.
 *
 * Currently stores:
 *  - aspectMode  (player aspect ratio mode)
 *  - transparentLetterbox  (true-black bars; device compositor behavior)
 *  - tunneledSurfaceFill  (ExoPlayer surface fill while tunneling; does not affect aspectMode)
 *  - playerStatsHudButtonEnabled  (whether stats overlay button is available in stream info)
 *  - playerStatsHudActive  (whether playback stats HUD is turned on by the user)
 *  - remoteButtons  (jobs given to remote keys while a video plays; each box has its own remote)
 *  - releaseDecoderOnBackground  (free the hardware decoder when the app leaves the foreground)
 */
@Singleton
class DeviceLocalPlayerPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler(::restoreAwareCorruptionFallback)
    ) {
        context.preferencesDataStoreFile("device_local_player_prefs")
    }

    internal val backupStore: DataStore<Preferences> get() = store

    private val aspectModeKey = stringPreferencesKey("aspect_mode")
    private val transparentLetterboxKey = booleanPreferencesKey("transparent_letterbox")
    private val tunneledSurfaceFillKey = booleanPreferencesKey("tunneled_surface_fill")
    private val playerStatsHudButtonEnabledKey = booleanPreferencesKey("player_stats_hud_enabled")
    private val playerStatsHudActiveKey = booleanPreferencesKey("player_stats_hud_active")
    private val releaseDecoderOnBackgroundKey = booleanPreferencesKey("release_decoder_on_background")
    private val permanentPlaybackLanguageKey = stringPreferencesKey("permanent_playback_language")
    private val resumeRewindSecondsKey = androidx.datastore.preferences.core.intPreferencesKey("resume_rewind_seconds")
    private val doubleBackToExitPlayerKey = booleanPreferencesKey("double_back_to_exit_player")
    private val nightModeLfeReductionKey = booleanPreferencesKey("night_mode_lfe_reduction")
    private val tunnelFrameReportDecodersKey = stringSetPreferencesKey("tunnel_frame_report_decoders")
    private val remoteButtonsKey = stringPreferencesKey("remote_buttons")
    private val assessmentInstallationKey = stringPreferencesKey("assessment_installation_v1")
    internal val assessmentInstallation: Flow<com.nuvio.tv.core.assessment.AssessmentAudioInstallation?> =
        store.data.map { prefs -> prefs[assessmentInstallationKey]?.let {
            com.nuvio.tv.core.assessment.AssessmentAudioInstallation.decode(it)
        } }
    internal suspend fun setAssessmentInstallation(value: com.nuvio.tv.core.assessment.AssessmentAudioInstallation) {
        store.edit { it[assessmentInstallationKey] = value.encode() }
    }
    internal fun assessmentIncludeSources(profileId: Int): Flow<Boolean> =
        store.data.map { it[booleanPreferencesKey("assessment_include_sources_$profileId")] ?: false }
    internal suspend fun setAssessmentIncludeSources(profileId: Int, enabled: Boolean) {
        store.edit { it[booleanPreferencesKey("assessment_include_sources_$profileId")] = enabled }
    }

    val remoteButtons: Flow<RemoteButtonMap> = store.data.map { prefs ->
        RemoteButtonMap.decode(prefs[remoteButtonsKey])
    }

    suspend fun setRemoteButtons(map: RemoteButtonMap) {
        store.edit { prefs ->
            if (map == RemoteButtonMap.DEFAULT) prefs.remove(remoteButtonsKey) else prefs[remoteButtonsKey] = map.encode()
        }
    }

    /** Video decoders (with the firmware) seen reporting tunnelled frames on this box. */
    val tunnelFrameReportDecoders: Flow<Set<String>> = store.data.map { prefs ->
        prefs[tunnelFrameReportDecodersKey] ?: emptySet()
    }

    suspend fun addTunnelFrameReportDecoder(key: String) {
        store.edit { prefs ->
            prefs[tunnelFrameReportDecodersKey] = (prefs[tunnelFrameReportDecodersKey] ?: emptySet()) + key
        }
    }

    val aspectMode: Flow<AspectMode> = store.data.map { prefs ->
        prefs[aspectModeKey]?.let {
            runCatching { AspectMode.valueOf(it) }.getOrDefault(AspectMode.ORIGINAL)
        } ?: AspectMode.ORIGINAL
    }

    suspend fun setAspectMode(mode: AspectMode) {
        store.edit { prefs ->
            prefs[aspectModeKey] = mode.name
        }
    }

    val transparentLetterbox: Flow<Boolean> = store.data.map { prefs ->
        prefs[transparentLetterboxKey] ?: com.nuvio.tv.core.player.LetterboxRenderPolicy.defaultTransparentLetterbox()
    }

    suspend fun setTransparentLetterbox(enabled: Boolean) {
        store.edit { prefs ->
            prefs[transparentLetterboxKey] = enabled
        }
    }

    val tunneledSurfaceFill: Flow<Boolean> = store.data.map { prefs ->
        prefs[tunneledSurfaceFillKey] ?: false
    }

    suspend fun setTunneledSurfaceFill(fill: Boolean) {
        store.edit { prefs ->
            prefs[tunneledSurfaceFillKey] = fill
        }
    }

    val playerStatsHudButtonEnabled: Flow<Boolean> = store.data.map { prefs ->
        prefs[playerStatsHudButtonEnabledKey] ?: false
    }

    /**
     * Alias for [playerStatsHudButtonEnabled] for backward compatibility with settings UI.
     */
    val playerStatsHudEnabled: Flow<Boolean> = playerStatsHudButtonEnabled

    val playerStatsHudActive: Flow<Boolean> = store.data.map { prefs ->
        prefs[playerStatsHudActiveKey] ?: false
    }

    suspend fun setPlayerStatsHudButtonEnabled(enabled: Boolean) {
        store.edit { prefs ->
            prefs[playerStatsHudButtonEnabledKey] = enabled
            if (!enabled) {
                // Disabling advanced setting option will disable HUD regardless of previous state
                prefs[playerStatsHudActiveKey] = false
            }
        }
    }

    /**
     * Alias for [setPlayerStatsHudButtonEnabled] for backward compatibility with settings UI.
     */
    suspend fun setPlayerStatsHudEnabled(enabled: Boolean) {
        setPlayerStatsHudButtonEnabled(enabled)
    }

    suspend fun setPlayerStatsHudActive(active: Boolean) {
        store.edit { prefs ->
            prefs[playerStatsHudActiveKey] = active
        }
    }

    val releaseDecoderOnBackground: Flow<Boolean> = store.data.map { prefs ->
        prefs[releaseDecoderOnBackgroundKey] ?: false
    }

    suspend fun setReleaseDecoderOnBackground(enabled: Boolean) {
        store.edit { prefs ->
            prefs[releaseDecoderOnBackgroundKey] = enabled
        }
    }

    /**
     * Device-local permanent playback language choice (never synced between TVs).
     * Values: [PERMANENT_LANGUAGE_ASK] (default), [PERMANENT_LANGUAGE_DUBBED], [PERMANENT_LANGUAGE_SUBTITLED].
     */
    val permanentPlaybackLanguage: Flow<String> = store.data.map { prefs ->
        normalizePermanentLanguage(prefs[permanentPlaybackLanguageKey])
    }

    suspend fun setPermanentPlaybackLanguage(mode: String) {
        val normalized = normalizePermanentLanguage(mode)
        store.edit { prefs ->
            prefs[permanentPlaybackLanguageKey] = normalized
        }
    }

    val resumeRewindSeconds: Flow<Int> = store.data.map { prefs ->
        normalizeResumeRewindSeconds(prefs[resumeRewindSecondsKey] ?: 0)
    }

    suspend fun setResumeRewindSeconds(seconds: Int) {
        store.edit { prefs ->
            prefs[resumeRewindSecondsKey] = normalizeResumeRewindSeconds(seconds)
        }
    }

    val doubleBackToExitPlayer: Flow<Boolean> = store.data.map { prefs ->
        prefs[doubleBackToExitPlayerKey] ?: false
    }

    suspend fun setDoubleBackToExitPlayer(enabled: Boolean) {
        store.edit { prefs ->
            prefs[doubleBackToExitPlayerKey] = enabled
        }
    }

    /**
     * DP-NOV-01 (delta): Separate LFE/bass reduction toggle inside Night Mode
     * (useful for AVR like Denon and soundbars like Samsung HW-Q600F).
     */
    val nightModeLfeReduction: Flow<Boolean> = store.data.map { prefs ->
        prefs[nightModeLfeReductionKey] ?: false
    }

    suspend fun setNightModeLfeReduction(enabled: Boolean) {
        store.edit { prefs ->
            prefs[nightModeLfeReductionKey] = enabled
        }
    }

    companion object {
        const val PERMANENT_LANGUAGE_ASK = "ASK"
        const val PERMANENT_LANGUAGE_DUBBED = "DUBBED"
        const val PERMANENT_LANGUAGE_SUBTITLED = "SUBTITLED"
        const val RESUME_REWIND_MIN_PAUSE_MS = 30_000L
        const val DOUBLE_BACK_EXIT_WINDOW_MS = 2_500L
        val RESUME_REWIND_OPTIONS_SECONDS = listOf(0, 3, 5, 10, 15, 30)

        fun normalizeResumeRewindSeconds(raw: Int): Int =
            if (raw in RESUME_REWIND_OPTIONS_SECONDS) raw else 0

        fun computeResumeRewindPositionMs(
            currentPositionMs: Long,
            pausedDurationMs: Long,
            rewindSeconds: Int
        ): Long? {
            val safeRewind = normalizeResumeRewindSeconds(rewindSeconds)
            if (safeRewind <= 0 || pausedDurationMs < RESUME_REWIND_MIN_PAUSE_MS) return null
            return (currentPositionMs - safeRewind * 1_000L).coerceAtLeast(0L)
        }

        fun shouldExitOnBackPress(
            doubleBackEnabled: Boolean,
            lastBackPressElapsedMs: Long,
            nowElapsedMs: Long
        ): Boolean = !doubleBackEnabled ||
            (lastBackPressElapsedMs > 0L && (nowElapsedMs - lastBackPressElapsedMs) <= DOUBLE_BACK_EXIT_WINDOW_MS)

        @Volatile
        private var pendingOneShotLanguage: String? = null

        fun normalizePermanentLanguage(raw: String?): String = when (raw?.trim()?.uppercase()) {
            PERMANENT_LANGUAGE_DUBBED -> PERMANENT_LANGUAGE_DUBBED
            PERMANENT_LANGUAGE_SUBTITLED -> PERMANENT_LANGUAGE_SUBTITLED
            else -> PERMANENT_LANGUAGE_ASK
        }

        fun alternatePermanentLanguage(current: String): String? = when (normalizePermanentLanguage(current)) {
            PERMANENT_LANGUAGE_DUBBED -> PERMANENT_LANGUAGE_SUBTITLED
            PERMANENT_LANGUAGE_SUBTITLED -> PERMANENT_LANGUAGE_DUBBED
            else -> null
        }

        fun setOneShotLanguageOverride(mode: String?) {
            pendingOneShotLanguage = mode?.let(::normalizePermanentLanguage)
                ?.takeUnless { it == PERMANENT_LANGUAGE_ASK }
        }

        fun consumeOneShotLanguageOverride(): String? {
            val value = pendingOneShotLanguage
            pendingOneShotLanguage = null
            return value
        }
    }
}
