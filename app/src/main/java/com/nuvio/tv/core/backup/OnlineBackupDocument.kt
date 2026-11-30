package com.nuvio.tv.core.backup

import com.nuvio.tv.core.debrid.REAL_DEBRID_DEVICE_PREFIX
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.put
import java.io.IOException

internal class OnlineBackupTooLarge : IOException()
internal class OnlineBackupProfilesUnavailable : IOException()
internal class OnlineBackupCredentialUnavailable : IOException()
internal class OnlineBackupExistingSession : IOException()
internal class OnlineBackupRestoreFailed : IOException()
internal class OnlineBackupRollbackFailed : IOException()

/** Online policy is narrower than legacy file import. Only verified user-entered secrets are portable. */
internal object OnlineBackupDocument {
    internal val additionalKeys = listOf(
        BackupStoreSpec(BackupStoreKind.PROTECTED, "danplus_tmdb_key", BackupPart.SECRETS, keyAlias = "danplus_tmdb_key_v1"),
        BackupStoreSpec(BackupStoreKind.PROTECTED, "danplus_wetrakr_client", BackupPart.SECRETS, keyAlias = "danplus_wetrakr_client_v1")
    )
    private val globalKeys = additionalKeys.map { it.name }.toSet() + "danplus_seekr_key"
    private val protectedStores = globalKeys + "scout_ask_keys"
    private val secretKeys = mapOf(
        "addon_preferences" to setOf(
            "installed_addon_urls", "installed_addon_urls_ordered", "installed_addon_enabled_states", "addon_user_set_names"
        ),
        "layout_settings" to setOf("custom_poster_url_pattern"),
        "mdblist_settings" to setOf("mdblist_api_key"),
        "animeskip_settings" to setOf("animeskip_client_id"),
        "debrid_settings" to setOf("torbox_api_key", "premiumize_api_key", "all_debrid_api_key", "real_debrid_api_key")
    )
    private val excludedStores = setOf("app_onboarding", BackupHistory.PENDING)
    private val excludedPluginKeys = setOf("scraper_settings", "plugin_provider_plays", "synced_repos_to_review")
    private val pluginUrls = setOf("repositories", "scrapers")
    private val localSecurity = Regex("(^|_)(pin|parental|security|entitlement|keystore|hardware)(_|$)", RegexOption.IGNORE_CASE)

    fun spec(kind: BackupStoreKind, name: String): BackupStoreSpec? =
        additionalKeys.firstOrNull { it.kind == kind && it.name == name } ?: BackupCatalog.spec(kind, name)

    fun isGlobalKey(name: String): Boolean = name in globalKeys

    fun isRealDebridSession(value: BackupValue?): Boolean =
        (value as? BackupValue.Text)?.value?.trim()?.startsWith("$REAL_DEBRID_DEVICE_PREFIX|", ignoreCase = true) == true

    fun includes(spec: BackupStoreSpec, credentials: Boolean): Boolean = when {
        spec.name in excludedStores -> false
        spec.kind == BackupStoreKind.PROTECTED -> credentials && spec.name in protectedStores
        spec.part == BackupPart.SECRETS -> credentials && spec.name in secretKeys
        else -> spec.part in setOf(BackupPart.PROFILES, BackupPart.SETTINGS, BackupPart.HISTORY)
    }

    fun select(part: BackupPart, entry: BackupEntry, credentials: Boolean): BackupEntry? {
        val spec = spec(entry.kind, entry.store) ?: return null
        if (!includes(spec, credentials) || part == BackupPart.DEVICE) return null
        if (entry.kind == BackupStoreKind.PROTECTED) return entry.takeIf { part == BackupPart.SECRETS }
        if (entry.kind == BackupStoreKind.FILE) return entry.takeIf { part == BackupPart.SETTINGS }
        val values = entry.values.filter { (key, value) ->
            if (part == BackupPart.SECRETS) {
                credentials && key in secretKeys[entry.store].orEmpty() &&
                    when {
                        key == "installed_addon_urls" -> value is BackupValue.Texts
                        key == "real_debrid_api_key" && isRealDebridSession(value) -> false
                        else -> value is BackupValue.Text && value.value.isNotBlank()
                    }
            } else {
                !localSecurity.containsMatchIn(key) && BackupCatalog.partFor(spec, key) == part &&
                    (entry.store != "plugin_settings" || key !in excludedPluginKeys && (credentials || key !in pluginUrls))
            }
        }
        return entry.copy(values = values).takeIf { values.isNotEmpty() }
    }

    fun encode(owner: String, header: BackupHeader, collected: Map<BackupPart, List<BackupEntry>>, credentials: Boolean): String {
        val entries = collected.mapValues { (part, items) -> items.mapNotNull { select(part, it, credentials) } }
            .filterValues { it.isNotEmpty() }
        val document = BackupDocument(header.copy(parts = entries.keys), entries - BackupPart.SECRETS)
        return buildJsonObject {
            put("owner", owner)
            put("document", Json.parseToJsonElement(BackupFormat.encode(document)))
            put("credentials", BackupFormat.encodeEntries(entries[BackupPart.SECRETS].orEmpty()))
        }.toString()
    }

    fun decode(text: String, owner: String): BackupDocument {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: throw BackupFormatException("online document")
        if (root.keys != setOf("owner", "document", "credentials") || root["owner"] != JsonPrimitive(owner)) {
            throw BackupFormatException("online owner")
        }
        val document = BackupFormat.decode(root.getValue("document").toString())
        val secrets = BackupFormat.decodeEntries(root["credentials"])
        // The legacy decoder tolerates unknown fields and drops entries. Online restore requires the entire document.
        if (Json.parseToJsonElement(BackupFormat.encode(document)) != root["document"] ||
            BackupFormat.encodeEntries(secrets) != root["credentials"] ||
            document.sealedSecrets != null || document.header.sections.isNotEmpty()
        ) throw BackupFormatException("online format")
        val entries = if (secrets.isEmpty()) document.entries else document.entries + (BackupPart.SECRETS to secrets)
        if (document.header.parts != entries.keys || entries.values.any { it.isEmpty() }) {
            throw BackupFormatException("online parts")
        }
        if (entries.filterKeys { it != BackupPart.HISTORY }.values.flatten().none { "profiles_json" !in it.values }) {
            throw BackupFormatException("empty online backup")
        }
        val profiles = profileSlots(profileJson(entries))
        if (document.header.createdAtMs <= 0 || document.header.appVersion.isBlank()) {
            throw BackupFormatException("online header")
        }
        entries.forEach { (part, items) ->
            if (items.distinctBy { Triple(it.kind, it.store, it.profileId) }.size != items.size) {
                throw BackupFormatException("duplicate backup store")
            }
            items.forEach { entry ->
                if (select(part, entry, true) != entry) throw BackupFormatException("disallowed backup entry")
                when (entry.kind) {
                    BackupStoreKind.PROTECTED -> {
                        val validSlot = if (isGlobalKey(entry.store)) entry.profileId == 0
                        else entry.profileId in profiles.keys
                        if (!validSlot || entry.values.isNotEmpty() || entry.text.isNullOrBlank()) {
                            throw OnlineBackupCredentialUnavailable()
                        }
                    }
                    BackupStoreKind.FILE -> {
                        require(entry.profileId in profiles.keys && entry.values.isEmpty() &&
                            entry.text?.let { Json.parseToJsonElement(it) } is JsonArray)
                    }
                    BackupStoreKind.PROFILE_STORE -> require(entry.profileId in profiles.keys && entry.text == null)
                    BackupStoreKind.BOX_STORE, BackupStoreKind.PREFS -> require(entry.profileId == null && entry.text == null)
                    BackupStoreKind.SECTION -> throw BackupFormatException("online section")
                }
                if (entry.store == "addon_preferences") validateAddons(entry.values)
                if (entry.store == "profile_local_avatars") {
                    require(entry.values.all { (key, value) ->
                        val slot = key.drop(1).toIntOrNull()
                        slot in profiles.keys && key == "p$slot" && value is BackupValue.Text
                    })
                }
            }
        }
        return document.copy(entries = entries)
    }

    private fun validateAddons(values: Map<String, BackupValue>) {
        for ((key, value) in values) {
            fun parse() = Json.parseToJsonElement((value as BackupValue.Text).value)
            fun text(item: Any?) = item is JsonPrimitive && item.isString
            require(when (key) {
                "installed_addon_urls" -> value is BackupValue.Texts
                "installed_addon_urls_ordered" -> (parse() as? JsonArray)?.all(::text) == true
                "addon_user_set_names" -> (parse() as? JsonObject)?.values?.all(::text) == true
                "installed_addon_enabled_states" -> (parse() as? JsonObject)?.values?.all {
                    it is JsonPrimitive && !it.isString && it.booleanOrNull != null
                } == true
                else -> false
            })
        }
    }

    fun profileJson(entries: Map<BackupPart, List<BackupEntry>>): String? =
        (entries[BackupPart.PROFILES].orEmpty().singleOrNull { it.store == "profile_settings" }
            ?.values?.get("profiles_json") as? BackupValue.Text)?.value

    fun profileSlots(text: String?): Map<Int, String> {
        val array = text?.let { runCatching { Json.parseToJsonElement(it) as? JsonArray }.getOrNull() }
            ?: throw OnlineBackupProfilesUnavailable()
        val profiles = linkedMapOf<Int, String>()
        for (item in array) {
            val profile = item as? JsonObject ?: throw OnlineBackupProfilesUnavailable()
            val id = (profile["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            val remote = (profile["serverProfileId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (id == null || id < 1 || id in profiles || remote.isNullOrBlank() || remote in profiles.values) {
                throw OnlineBackupProfilesUnavailable()
            }
            profiles[id] = remote
        }
        if (profiles.isEmpty()) throw OnlineBackupProfilesUnavailable()
        return profiles
    }

    fun restoreEntries(document: BackupDocument, destination: Map<Int, String>): Map<BackupPart, List<BackupEntry>> {
        val source = profileSlots(profileJson(document.entries))
        if (destination.values.toSet().size != destination.size) throw OnlineBackupProfilesUnavailable()
        val targets = source.mapValues { (_, remote) ->
            destination.entries.singleOrNull { it.value == remote }?.key ?: throw OnlineBackupProfilesUnavailable()
        }
        return document.entries.filterKeys { it != BackupPart.HISTORY }.mapValues { (_, entries) ->
            entries.mapNotNull { entry ->
                if (entry.store == "profile_settings" && "profiles_json" in entry.values) return@mapNotNull null
                if (entry.store == "profile_local_avatars") {
                    return@mapNotNull entry.copy(values = entry.values.mapKeys { (key, _) ->
                        val target = key.takeIf { it.startsWith("p") }?.drop(1)?.toIntOrNull()?.let(targets::get)
                            ?: throw OnlineBackupProfilesUnavailable()
                        "p$target"
                    })
                }
                val legacyAddons = entry.values["installed_addon_urls"] as? BackupValue.Texts
                val values = if (entry.store == "addon_preferences" && legacyAddons != null &&
                    "installed_addon_urls_ordered" !in entry.values
                ) entry.values + ("installed_addon_urls_ordered" to BackupValue.Text(
                    JsonArray(legacyAddons.value.map(::JsonPrimitive)).toString()
                )) else entry.values
                entry.copy(profileId = entry.profileId?.let { if (it == 0) 0 else targets.getValue(it) }, values = values)
            }
        }.filterValues { it.isNotEmpty() }
    }
}
