package com.nuvio.tv.core.backup

import com.nuvio.tv.core.sync.localOnlyPlayerProfileSettingsKeys
import com.nuvio.tv.core.sync.DeviceSourcePreferenceScope
import com.nuvio.tv.data.local.CINEMA_SETTINGS_STORE

/**
 * A store a backup reads. [part] is where its keys go unless a key is a secret (always kept sealed),
 * a box-specific setting, or bookkeeping that is never copied.
 */
data class BackupStoreSpec(
    val kind: BackupStoreKind,
    val name: String,
    val part: BackupPart,
    val deviceKeys: Set<String> = emptySet(),
    val partByKey: Map<String, BackupPart> = emptyMap(),
    val skipKeys: Set<String> = emptySet(),
    /** Sync positions: never copied, and removed when the part is restored so the next sign-in pulls everything. */
    val resetKeys: Set<String> = emptySet(),
    /** PROTECTED only: the key the owner encrypts with. */
    val keyAlias: String? = null,
    /** FILE only: the file name in front of `_<profile>.json`. */
    val filePrefix: String? = null,
    /** PROTECTED only: credentials shared by all profiles live in slot zero. */
    val global: Boolean = false
)

object BackupCatalog {
    private val legacySessionStores = setOf(
        "trakt_auth_store", "wetrakr_auth", "mdblist_auth", "nuvio_simkl_auth", "real_debrid_tokens",
        "media_servers", "floppy_auth", "server_configuration"
    )
    private val sessionFields = Regex("(^|_)(token|session|password|cookie|client_secret|service_role)(_|$)", RegexOption.IGNORE_CASE)

    /** Keep legacy descriptors for journal recovery, but never transfer AI credentials. */
    internal fun localOnlyStore(name: String): Boolean =
        name == "scout_ask_keys" || name == com.nuvio.tv.data.local.PLAYBACK_DIAGNOSTICS_FEATURE

    internal fun newRestoreAllowed(entry: BackupEntry): Boolean =
        !localOnlyStore(entry.store) && !(entry.store == "collections" &&
            entry.values.keys.any { it in com.nuvio.tv.data.local.CollectionLocalVersioning.keyNames ||
                it in setOf("special_highlight_profile", "special_highlight_revision", "special_highlight_mutation") })

    /** Keep the legacy descriptors for old files, while new exports omit stored sessions. */
    internal fun localExport(part: BackupPart, entry: BackupEntry): BackupEntry? {
        if (entry.store in legacySessionStores || localOnlyStore(entry.store)) return null
        if (entry.isCinemaSettings) return entry.copy(values = portableCinemaValues(entry.values))
            .takeIf { part == BackupPart.SETTINGS && it.values.isNotEmpty() }
        if (part != BackupPart.SECRETS || entry.values.isEmpty()) return entry
        val values = entry.values.filter { (key, value) ->
            !sessionFields.containsMatchIn(key) &&
                (key != "real_debrid_api_key" || !OnlineBackupDocument.isRealDebridSession(value))
        }
        return entry.copy(values = values).takeIf { values.isNotEmpty() }
    }

    private val secretKeyPattern = Regex(
        "(api_?key|token|secret|password|passwd|cookie|session|client_?id|credential|addon_urls?|poster_url_pattern|^custom_url$|_auth$|^auth_)"
    )

    private val neverCopiedPattern = Regex("^(migration_|last_playback_diagnostics|enable_buffer_logs|assessment_revert|audio_rejection)")

    private val playerDeviceKeys: Set<String> by lazy { localOnlyPlayerProfileSettingsKeys }
    private val cinemaPortableKeys = setOf("enabled", "quality", "language", "fallback", "selection_mode")

    val stores: List<BackupStoreSpec> = listOf(
        profile("theme_settings"),
        profile("layout_settings"),
        profile("experience_settings", skipKeys = setOf("essential_chosen")),
        profile("player_settings", skipKeys = setOf(com.nuvio.tv.core.player.ImportedSubtitleFonts.SELECTION_KEY)),
        profile(CINEMA_SETTINGS_STORE),
        profile("stream_badge_settings"),
        profile("plugin_settings"),
        profile("trailer_settings", deviceKeys = setOf("trailer_allow_4k")),
        profile("tmdb_settings"),
        profile("mdblist_settings"),
        profile("trakt_settings"),
        profile("debrid_settings"),
        profile("track_preference"),
        profile("calendar_settings"),
        profile("ambient_mode_settings"),
        profile("title_artwork"),
        profile("discover_selection"),
        profile("collections", skipKeys = setOf("special_highlight_profile", "special_highlight_revision", "special_highlight_mutation") +
            com.nuvio.tv.data.local.CollectionLocalVersioning.keyNames),
        profile("scout"),
        profile("scout_mixes"),
        profile("scout_ask"),
        profile("animeskip_settings"),
        profile("wetrakr_settings"),
        BackupStoreSpec(BackupStoreKind.PROFILE_STORE, "addon_preferences", BackupPart.SECRETS),
        BackupStoreSpec(BackupStoreKind.PROFILE_STORE, "trakt_auth_store", BackupPart.SECRETS),
        BackupStoreSpec(BackupStoreKind.PROFILE_STORE, "audio_delay_route_preference", BackupPart.DEVICE),

        history(BackupHistory.LIBRARY, "library_delta_cursor", "library_delta_initialized"),
        history(
            BackupHistory.PROGRESS_STATE,
            "last_successful_push_ms", "watch_progress_delta_cursor", "watch_progress_delta_initialized"
        ),
        history(BackupHistory.PROGRESS_RECENT),
        history(BackupHistory.PROGRESS_ARCHIVE),
        history(BackupHistory.PENDING),
        history(
            BackupHistory.WATCHED,
            "last_successful_watched_push_ms", "watched_items_delta_cursor", "watched_items_delta_initialized"
        ),

        BackupStoreSpec(
            BackupStoreKind.BOX_STORE, "profile_settings", BackupPart.SETTINGS,
            partByKey = mapOf("profiles_json" to BackupPart.PROFILES),
            skipKeys = setOf("active_profile_id", "profile_has_ever_selected")
        ),
        BackupStoreSpec(BackupStoreKind.BOX_STORE, "app_onboarding", BackupPart.SETTINGS),
        BackupStoreSpec(BackupStoreKind.BOX_STORE, "appearance_v2", BackupPart.SETTINGS),
        BackupStoreSpec(
            BackupStoreKind.BOX_STORE, "device_ui_preferences_v2", BackupPart.SETTINGS,
            deviceKeys = setOf("schema_version", "ui_scale_mode", "manual_ui_scale_percent",
                "auto_scale_fine_tune_percent", "automatic_quality_tier", "quality_assessment_key")
        ),
        BackupStoreSpec(BackupStoreKind.BOX_STORE, "seek_thumbnails", BackupPart.SETTINGS),
        BackupStoreSpec(BackupStoreKind.BOX_STORE, "torrent_settings", BackupPart.SETTINGS, deviceKeys = setOf("cache_size")),
        BackupStoreSpec(BackupStoreKind.BOX_STORE, "ui_scale_prefs", BackupPart.DEVICE),
        BackupStoreSpec(BackupStoreKind.BOX_STORE, "device_local_player_prefs", BackupPart.DEVICE),

        BackupStoreSpec(BackupStoreKind.PREFS, "profile_local_avatars", BackupPart.PROFILES),
        BackupStoreSpec(BackupStoreKind.PREFS, "network_dns", BackupPart.SETTINGS),
        BackupStoreSpec(BackupStoreKind.PREFS, "nuvio_tv_autosync", BackupPart.SETTINGS),
        BackupStoreSpec(BackupStoreKind.PREFS, "app_icon", BackupPart.SETTINGS),
        BackupStoreSpec(BackupStoreKind.PREFS, "app_locale", BackupPart.SETTINGS),
        BackupStoreSpec(BackupStoreKind.PREFS, "server_configuration", BackupPart.SECRETS),
        BackupStoreSpec(BackupStoreKind.PREFS, "image_performance", BackupPart.DEVICE),
        BackupStoreSpec(BackupStoreKind.PREFS, "watch_party_friends", BackupPart.SECRETS),
        BackupStoreSpec(BackupStoreKind.PREFS, "real_debrid_tokens", BackupPart.SECRETS),
        BackupStoreSpec(BackupStoreKind.PREFS, "nuvio_simkl_auth", BackupPart.SECRETS),
        BackupStoreSpec(BackupStoreKind.PREFS, BackupSupporter.STORE, BackupPart.SECRETS),

        BackupStoreSpec(BackupStoreKind.PROTECTED, "media_servers", BackupPart.SECRETS, keyAlias = "com.nuvio.tv.mediaservers.v1"),
        BackupStoreSpec(BackupStoreKind.PROTECTED, "floppy_auth", BackupPart.SECRETS, keyAlias = "com.nuvio.tv.floppy.credentials.v1"),
        BackupStoreSpec(BackupStoreKind.PROTECTED, "mdblist_auth", BackupPart.SECRETS, keyAlias = "com.nuvio.tv.mdblist.credentials.v1"),
        BackupStoreSpec(BackupStoreKind.PROTECTED, "wetrakr_auth", BackupPart.SECRETS, keyAlias = "com.nuvio.tv.wetrakr.credentials.v1"),
        globalKey("danplus_seekr_key"),
        globalKey("danplus_tmdb_key"),
        globalKey("danplus_wetrakr_client"),
        BackupStoreSpec(BackupStoreKind.PROTECTED, "scout_ask_keys", BackupPart.SECRETS, keyAlias = "scout_ask_keys_v1"),

        BackupStoreSpec(BackupStoreKind.FILE, "scout_taste", BackupPart.SETTINGS, filePrefix = "scout/taste")
    )

    fun spec(kind: BackupStoreKind, name: String): BackupStoreSpec? =
        stores.firstOrNull { it.kind == kind && it.name == name }

    internal fun validProtectedSlot(spec: BackupStoreSpec, slot: Int?): Boolean =
        if (spec.global) slot == 0 else slot != null && slot >= 1

    private fun globalKey(name: String) =
        BackupStoreSpec(BackupStoreKind.PROTECTED, name, BackupPart.SECRETS, keyAlias = "${name}_v1", global = true)

    /** Where one key of [spec] belongs, or null when it is never copied. */
    fun partFor(spec: BackupStoreSpec, key: String): BackupPart? {
        if (localOnlyStore(spec.name)) return null
        if (spec.kind == BackupStoreKind.PROFILE_STORE && spec.name == CINEMA_SETTINGS_STORE) {
            // The manual file can be unsealed. Keep title associations and device settings local.
            return if (key in cinemaPortableKeys) BackupPart.SETTINGS else null
        }
        if (key in spec.skipKeys || key in spec.resetKeys || neverCopiedPattern.containsMatchIn(key)) return null
        spec.partByKey[key]?.let { return it }
        if (spec.part == BackupPart.SECRETS || secretKeyPattern.containsMatchIn(key.lowercase())) return BackupPart.SECRETS
        if (key in spec.deviceKeys) return BackupPart.DEVICE
        if (spec.name == "player_settings" && key in playerDeviceKeys) return BackupPart.DEVICE
        if (spec.kind == BackupStoreKind.PROFILE_STORE && key in DeviceSourcePreferenceScope.keys(spec.name)) return BackupPart.DEVICE
        return spec.part
    }

    /** `layout_settings` is profile 1, `layout_settings_p3` is profile 3. */
    fun profileStoreFileName(name: String, profileId: Int): String =
        if (profileId == 1) name else "${name}_p$profileId"

    fun profileIdOf(name: String, fileName: String): Int? = when {
        fileName == name -> 1
        fileName.startsWith("${name}_p") -> fileName.removePrefix("${name}_p").toIntOrNull()?.takeIf { it > 1 }
        else -> null
    }

    /** Splits the values of one store into the parts they belong to. */
    fun split(spec: BackupStoreSpec, values: Map<String, BackupValue>): Map<BackupPart, Map<String, BackupValue>> {
        val result = linkedMapOf<BackupPart, MutableMap<String, BackupValue>>()
        values.forEach { (key, value) ->
            val part = partFor(spec, key) ?: return@forEach
            result.getOrPut(part) { linkedMapOf() }[key] = value
        }
        return result
    }

    internal fun exportProfileStore(spec: BackupStoreSpec, values: Map<String, BackupValue>) =
        split(spec, values).mapValues { (part, kept) ->
            if (part == BackupPart.HISTORY) BackupHistory.scrub(kept) else kept
        }

    private fun history(name: String, vararg resetKeys: String) =
        BackupStoreSpec(BackupStoreKind.PROFILE_STORE, name, BackupPart.HISTORY, resetKeys = resetKeys.toSet())

    private fun profile(name: String, deviceKeys: Set<String> = emptySet(), skipKeys: Set<String> = emptySet()) =
        BackupStoreSpec(BackupStoreKind.PROFILE_STORE, name, BackupPart.SETTINGS, deviceKeys = deviceKeys, skipKeys = skipKeys)
}
