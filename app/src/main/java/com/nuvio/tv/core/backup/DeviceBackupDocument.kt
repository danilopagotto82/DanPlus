package com.nuvio.tv.core.backup

import com.nuvio.tv.core.sync.DeviceSourcePreferenceScope
import com.nuvio.tv.core.sync.localOnlyPlayerProfileSettingsKeys
import com.nuvio.tv.data.local.CINEMA_SETTINGS_STORE
import kotlinx.serialization.json.*
import java.util.UUID

/** A device snapshot is not a portable account backup. Identity is never restored. */
internal data class DeviceBackupIdentity(val installation: String, val name: String, val device: BackupDevice) {
    init {
        require(runCatching { UUID.fromString(installation).toString() == installation }.getOrDefault(false))
        require(validLabel(name, 120) && validLabel(device.manufacturer, 80) && validLabel(device.model, 120))
        require(device.sdk in 1..100)
    }
    fun matchesHardware(other: DeviceBackupIdentity): Boolean =
        device.manufacturer.equals(other.device.manufacturer, true) &&
            device.model.equals(other.device.model, true) && device.sdk == other.device.sdk
    companion object {
        fun validLabel(value: String, max: Int): Boolean =
            value.isNotBlank() && value.length <= max && value.none { it.isISOControl() } && value == value.trim()
    }
}

internal data class DeviceBackupSnapshot(
    val owner: String, val identity: DeviceBackupIdentity,
    val profiles: Map<Int, String>, val entries: List<BackupEntry>
)

internal object DeviceBackupDocument {
    private val playerKeys = (localOnlyPlayerProfileSettingsKeys + DeviceSourcePreferenceScope.playerKeys)
        .filterNot { it.startsWith("tunnel_dead_audio_") ||
            it == com.nuvio.tv.core.player.ImportedSubtitleFonts.SELECTION_KEY }.toSet()
    private val cinemaKeys = setOf("quality", "fallback", "selection_mode", "limit_to_full_hd", "allow_remux")
    private val boxKeys = setOf("aspect_mode", "transparent_letterbox", "tunneled_surface_fill",
        "player_stats_hud_enabled", "player_stats_hud_active", "release_decoder_on_background",
        "remote_buttons", "assessment_installation_v1")
    // Even identical model/SDK does not establish the same HDMI chain.
    private val audioRouteKeys = setOf(
        "downmix_enabled", "audio_output_channels", "maintain_original_audio_on_downmix",
        "downmix_normalization_enabled", "tunneling_enabled", "force_optical_passthrough",
        "allow_ac3_passthrough", "allow_eac3_passthrough", "allow_truehd_passthrough",
        "allow_dts_passthrough", "allow_dtshd_passthrough", "allow_dts_hd_passthrough",
        "denied_codec_handling", "mat_passthrough_enabled", "use_system_passthrough",
        "dts_hd_tv_passthrough", "surround_format_mode", "surround_channel_target", "surround_tv_arc_soundbar"
    )
    private const val profilePrefix = "assessment_include_sources_"
    private val thumbKeys = setOf("seek_thumbnails_mode", "seek_thumbnails_prepare",
        "seek_thumbnails_before_play", "seek_thumbnails_enabled", "seek_thumbnails_4k_mode")

    fun includes(spec: BackupStoreSpec): Boolean = when (spec.kind) {
        BackupStoreKind.PROFILE_STORE -> spec.name in setOf("player_settings", "debrid_settings", CINEMA_SETTINGS_STORE)
        BackupStoreKind.BOX_STORE -> spec.name in setOf("device_local_player_prefs", "seek_thumbnails")
        else -> false
    }

    fun allowed(entry: BackupEntry, key: String, value: BackupValue, profiles: Set<Int>): Boolean {
        val spec = BackupCatalog.spec(entry.kind, entry.store) ?: return false
        if (!includes(spec) || entry.text != null) return false
        if (entry.kind == BackupStoreKind.PROFILE_STORE && entry.profileId !in profiles) return false
        if (entry.kind == BackupStoreKind.BOX_STORE && entry.profileId != null) return false
        return when (entry.store) {
            "player_settings" -> key in playerKeys && BackupCatalog.partFor(spec, key) == BackupPart.DEVICE
            "debrid_settings" -> key in DeviceSourcePreferenceScope.debridKeys && value is BackupValue.Text
            CINEMA_SETTINGS_STORE -> key in cinemaKeys && when (key) {
                "limit_to_full_hd", "allow_remux" -> value is BackupValue.Flag
                "quality" -> value is BackupValue.Text && com.nuvio.tv.core.player.CinemaQuality.entries.any { it.name == value.value }
                "fallback" -> value is BackupValue.Text && com.nuvio.tv.core.player.CinemaFallback.entries.any { it.name == value.value }
                "selection_mode" -> value is BackupValue.Text && com.nuvio.tv.core.player.CinemaSelectionMode.entries.any { it.name == value.value }
                else -> false
            }
            "device_local_player_prefs" -> if (key.startsWith(profilePrefix)) {
                key.removePrefix(profilePrefix).toIntOrNull() in profiles && value is BackupValue.Flag
            } else key in boxKeys && when(key) {
                "aspect_mode", "remote_buttons", "assessment_installation_v1" -> value is BackupValue.Text
                else -> value is BackupValue.Flag
            }
            "seek_thumbnails" -> key in thumbKeys && (value is BackupValue.Text || value is BackupValue.Flag)
            else -> false
        }
    }

    fun select(entry: BackupEntry, profiles: Set<Int>): BackupEntry? =
        entry.copy(values = entry.values.filter { (k, v) -> allowed(entry, k, v, profiles) })
            .takeIf { it.values.isNotEmpty() }

    fun encode(snapshot: DeviceBackupSnapshot): String {
        validate(snapshot)
        return buildJsonObject {
            put("format", "danplus-device-settings")
            put("version", 1)
            put("owner", snapshot.owner)
            put("installation", snapshot.identity.installation)
            put("name", snapshot.identity.name)
            put("manufacturer", snapshot.identity.device.manufacturer)
            put("model", snapshot.identity.device.model)
            put("sdk", snapshot.identity.device.sdk)
            put("profiles", buildJsonObject { snapshot.profiles.forEach { (slot,id) -> put(slot.toString(), id) } })
            put("entries", BackupFormat.encodeEntries(snapshot.entries))
        }.toString()
    }

    fun decode(raw: String, owner: String, installation: String): DeviceBackupSnapshot {
        val obj = Json.parseToJsonElement(raw) as JsonObject
        require(obj["format"] == JsonPrimitive("danplus-device-settings") && obj["version"] == JsonPrimitive(1))
        require(obj["owner"] == JsonPrimitive(owner) && obj["installation"] == JsonPrimitive(installation))
        fun str(k: String) = (obj.getValue(k) as JsonPrimitive).also { require(it.isString) }.content
        val identity = DeviceBackupIdentity(installation, str("name"),
            BackupDevice(str("manufacturer"), str("model"), (obj.getValue("sdk") as JsonPrimitive).int))
        val profiles = (obj.getValue("profiles") as JsonObject).map { (slot, id) ->
            slot.toInt() to (id as JsonPrimitive).also { require(it.isString) }.content
        }.toMap()
        val snapshot = DeviceBackupSnapshot(owner, identity, profiles, BackupFormat.decodeEntries(obj["entries"]))
        require(Json.parseToJsonElement(encode(snapshot)) == obj)
        return snapshot
    }

    private fun validate(snapshot: DeviceBackupSnapshot) {
        require(snapshot.owner.isNotBlank() && snapshot.profiles.isNotEmpty() &&
            snapshot.profiles.keys.all { it > 0 } &&
            snapshot.profiles.values.none { it.isBlank() } &&
            snapshot.profiles.values.toSet().size == snapshot.profiles.size)
        require(snapshot.entries.isNotEmpty() &&
            snapshot.entries.distinctBy { Triple(it.kind, it.store, it.profileId) }.size == snapshot.entries.size)
        require(snapshot.entries.all { select(it, snapshot.profiles.keys) == it })
    }

    /** Restore is always explicit; different hardware is never a source of hardware settings. */
    fun restoreEntries(snapshot: DeviceBackupSnapshot, destination: DeviceBackupIdentity,
                       currentProfiles: Map<Int, String>, selected: Set<String>): List<BackupEntry> {
        validate(snapshot)
        require(snapshot.identity.matchesHardware(destination))
        require(selected.isNotEmpty() && snapshot.profiles.values.containsAll(selected) &&
            currentProfiles.values.containsAll(selected) && currentProfiles.values.toSet().size == currentProfiles.size)
        val mapped = snapshot.profiles.filterValues { it in selected }.mapValues { (_, stable) ->
            currentProfiles.entries.single { it.value == stable }.key
        }
        return snapshot.entries.mapNotNull { entry ->
            if (entry.profileId != null) {
                val target = mapped[entry.profileId] ?: return@mapNotNull null
                val otherInstallation = snapshot.identity.installation != destination.installation
                // Same model is not evidence of the same display, network, audio chain or assessment.
                // Preserve the archived Cinema choices, but never apply them to another installation.
                if (entry.store == CINEMA_SETTINGS_STORE && otherInstallation) return@mapNotNull null
                val values = if (entry.store == "player_settings" && otherInstallation)
                    entry.values.filterKeys { it !in audioRouteKeys } else entry.values
                entry.copy(profileId = target, values = values).takeIf { it.values.isNotEmpty() }
            } else {
                val values = entry.values.mapNotNull { (key, value) ->
                    if (entry.store == "device_local_player_prefs" && key.startsWith(profilePrefix)) {
                        val slot = key.removePrefix(profilePrefix).toIntOrNull()?.let(mapped::get)
                        slot?.let { "$profilePrefix$it" to value }
                    } else if (entry.store == "device_local_player_prefs" && key == "assessment_installation_v1" &&
                        snapshot.identity.installation != destination.installation) {
                        null // An identical model does not prove an identical audio chain.
                    } else key to value
                }.toMap()
                entry.copy(values = values).takeIf { values.isNotEmpty() }
            }
        }
    }
}
