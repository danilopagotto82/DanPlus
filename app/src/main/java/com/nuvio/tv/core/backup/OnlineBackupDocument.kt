package com.nuvio.tv.core.backup

import com.nuvio.tv.core.debrid.REAL_DEBRID_DEVICE_PREFIX
import com.nuvio.tv.core.sync.DeviceSourcePreferenceScope
import com.nuvio.tv.core.party.PartyAvatars
import com.nuvio.tv.core.scout.ask.AskKeysCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.URI

internal class OnlineBackupTooLarge : IOException()
internal class OnlineBackupProfilesUnavailable : IOException()
internal class OnlineBackupCredentialUnavailable : IOException()
internal class OnlineBackupExistingSession : IOException()
internal class OnlineBackupRestoreFailed : IOException()
internal class OnlineBackupRollbackFailed : IOException()
internal class OnlineBackupSectionsUnsupported : IOException()
internal class OnlineBackupEmptySelection : IOException()

/** Online policy is narrower than legacy file import. Only verified user-entered secrets are portable. */
internal object OnlineBackupDocument {
    private val secretKeys = mapOf(
        "addon_preferences" to setOf(
            "installed_addon_urls", "installed_addon_urls_ordered", "installed_addon_enabled_states", "addon_user_set_names"
        ),
        "layout_settings" to setOf("custom_poster_url_pattern")
    )
    private val excludedStores = setOf("app_onboarding", "app_icon", "network_dns", BackupHistory.PENDING)
    private val excludedPluginKeys = setOf(
        "scraper_settings", "plugin_provider_plays", "synced_repos_to_review", "repositories", "scrapers"
    )
    private val localSecurity = Regex("(^|_)(pin|parental|security|entitlement|keystore|hardware)(_|$)", RegexOption.IGNORE_CASE)

    /** Historical account backups carried technical settings. Accept the format but never apply those values. */
    private fun isDeviceOnly(store: String, key: String): Boolean = when (store) {
        "cinema_inteligente" -> key in setOf("quality", "fallback", "selection_mode", "limit_to_full_hd", "allow_remux")
        "seek_thumbnails" -> key in setOf("seek_thumbnails_mode", "seek_thumbnails_prepare", "seek_thumbnails_before_play",
            "seek_thumbnails_enabled", "seek_thumbnails_4k_mode")
        else -> key in DeviceSourcePreferenceScope.keys(store)
    }

    fun isRealDebridSession(value: BackupValue?): Boolean =
        (value as? BackupValue.Text)?.value?.trim()?.startsWith("$REAL_DEBRID_DEVICE_PREFIX|", ignoreCase = true) == true

    fun includes(spec: BackupStoreSpec, credentials: Boolean): Boolean = when {
        spec.name in excludedStores || BackupCatalog.localOnlyStore(spec.name) -> false
        spec.kind == BackupStoreKind.PROTECTED -> credentials && spec.global
        spec.part == BackupPart.SECRETS -> credentials && spec.name in secretKeys
        else -> spec.part in setOf(BackupPart.PROFILES, BackupPart.SETTINGS, BackupPart.HISTORY)
    }

    fun select(part: BackupPart, entry: BackupEntry, credentials: Boolean): BackupEntry? {
        val spec = BackupCatalog.spec(entry.kind, entry.store) ?: return null
        if (!includes(spec, credentials) || part == BackupPart.DEVICE) return null
        if (entry.kind == BackupStoreKind.PROTECTED) return entry.takeIf { part == BackupPart.SECRETS }
        if (entry.kind == BackupStoreKind.FILE) return entry.takeIf { part == BackupPart.SETTINGS }
        val values = entry.values.filter { (key, value) ->
            if (part == BackupPart.SECRETS) {
                credentials && (key in secretKeys[entry.store].orEmpty() ||
                    PortableKey.field(entry.store, key) != null) &&
                    when {
                        key == "installed_addon_urls" -> value is BackupValue.Texts
                        key == "real_debrid_api_key" && isRealDebridSession(value) -> false
                        else -> value is BackupValue.Text && value.value.isNotBlank()
                    }
            } else {
                !localSecurity.containsMatchIn(key) && !isDeviceOnly(entry.store, key) && BackupCatalog.partFor(spec, key) == part &&
                    (entry.store != "plugin_settings" || key !in excludedPluginKeys) &&
                    (part != BackupPart.HISTORY || "_pending_" !in key) &&
                    (entry.store != "scout" || key !in setOf("discovery_history_v1", "send_to_trackers") &&
                        listOf("out:", "sent:", "pulled:").none(key::startsWith))
            }
        }
        return entry.copy(values = values).takeIf { values.isNotEmpty() }
    }

    fun encode(owner: String, header: BackupHeader, collected: Map<BackupPart, List<BackupEntry>>, credentials: Boolean): String {
        if (header.sections.isNotEmpty() || collected.values.flatten().any { it.kind == BackupStoreKind.SECTION }) {
            throw OnlineBackupSectionsUnsupported()
        }
        val entries = collected.mapValues { (part, items) -> items.mapNotNull {
            select(part, it, credentials)?.let(::portableContent)
        } }
            .filterValues { it.isNotEmpty() }
        val document = BackupDocument(header.copy(parts = entries.keys), entries - BackupPart.SECRETS)
        return buildJsonObject {
            put("owner", owner)
            put("document", Json.parseToJsonElement(BackupFormat.encode(document)))
            put("credentials", BackupFormat.encodeEntries(entries[BackupPart.SECRETS].orEmpty()))
        }.toString()
    }

    private fun portableContent(entry: BackupEntry): BackupEntry? {
        if (entry.store == "scout_ask_keys") {
            val keys = strictAskKeys(checkNotNull(entry.text))
            val supported = PortableKey.entries.mapNotNull(PortableKey::ask).toSet()
            val configs = keys.configs.filter { (provider, config) -> provider in supported && config.key.isNotBlank() }
                .mapValues { (_, config) -> config.copy(model = "", baseUrl = "") }
            if (configs.isEmpty()) return null
            return entry.copy(text = AskKeysCodec.encode(keys.copy(active = keys.active?.takeIf(configs::containsKey), configs = configs)))
        }
        val raw = (entry.values["profiles_json"] as? BackupValue.Text)?.takeIf { entry.store == "profile_settings" }
            ?: return entry
        profileSlots(raw.value)
        val profiles = (Json.parseToJsonElement(raw.value) as JsonArray).map {
            val profile = it as JsonObject
            JsonObject(profile.filterKeys { name -> name in setOf("id", "serverProfileId", "name") })
        }
        return entry.copy(values = entry.values + ("profiles_json" to BackupValue.Text(JsonArray(profiles).toString())))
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
            items.forEach entryLoop@ { entry ->
                // Validate only the shape of legacy local-only credentials, then discard.
                if (BackupCatalog.localOnlyStore(entry.store)) {
                    require(part == BackupPart.SECRETS && entry.kind == BackupStoreKind.PROTECTED &&
                        entry.profileId in profiles.keys && entry.values.isEmpty() && !entry.text.isNullOrBlank())
                    return@entryLoop
                }
                // Old online backups contained source preferences in SETTINGS. They remain
                // readable, but those technical keys must never overwrite another device.
                val portable = withoutLegacyDeviceSourceKeys(part, entry)
                if (portable.values.isNotEmpty() || portable.text != null) {
                    if (select(part, portable, true) != portable) throw BackupFormatException("disallowed backup entry")
                } else if (portable == entry) throw BackupFormatException("disallowed backup entry")
                when (entry.kind) {
                    BackupStoreKind.PROTECTED -> {
                        val spec = checkNotNull(BackupCatalog.spec(entry.kind, entry.store))
                        val validSlot = BackupCatalog.validProtectedSlot(spec, entry.profileId) &&
                            (spec.global || entry.profileId in profiles.keys)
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
                        slot in profiles.keys && key == "p$slot" && value is BackupValue.Text && PartyAvatars.isBundled(value.value)
                    })
                }
            }
        }
        val portableEntries = entries.mapValues { (part, items) ->
            items.filterNot { BackupCatalog.localOnlyStore(it.store) }.map { withoutLegacyDeviceSourceKeys(part, it) }
                .filter { it.values.isNotEmpty() || it.text != null }
        }.filterValues { it.isNotEmpty() }
        if (portableEntries.filterKeys { it != BackupPart.HISTORY }.values.flatten().none { "profiles_json" !in it.values }) {
            throw BackupFormatException("empty portable online backup")
        }
        return document.copy(header = document.header.copy(parts = portableEntries.keys), entries = portableEntries)
    }

    private fun withoutLegacyDeviceSourceKeys(part: BackupPart, entry: BackupEntry): BackupEntry {
        if (part != BackupPart.SETTINGS || entry.kind !in setOf(BackupStoreKind.PROFILE_STORE, BackupStoreKind.BOX_STORE)) return entry
        return entry.copy(values = entry.values.filterKeys { !isDeviceOnly(entry.store, it) })
    }

    private fun validateAddons(values: Map<String, BackupValue>) {
        fun validUrl(value: String): Boolean = runCatching {
            val uri = URI(value)
            uri.scheme?.lowercase() in setOf("http", "https") && uri.host != null && uri.userInfo == null
        }.getOrDefault(false)
        val order = (values["installed_addon_urls_ordered"] as? BackupValue.Text)?.let {
            (Json.parseToJsonElement(it.value) as? JsonArray)?.map { item ->
                (item as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
            }
        }
        for ((key, value) in values) {
            fun parse() = Json.parseToJsonElement((value as BackupValue.Text).value)
            fun text(item: Any?) = item is JsonPrimitive && item.isString
            require(when (key) {
                "installed_addon_urls" -> value is BackupValue.Texts && value.value.all(::validUrl)
                "installed_addon_urls_ordered" -> order != null && order.distinct().size == order.size &&
                    order.all { it != null && validUrl(it) }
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

    fun profileNames(document: BackupDocument): Map<String, String> {
        val text = checkNotNull(profileJson(document.entries))
        val slots = profileSlots(text)
        return (Json.parseToJsonElement(text) as JsonArray).mapIndexed { index, item ->
            val profile = item as JsonObject
            val slot = (profile.getValue("id") as JsonPrimitive).intOrNull
            slots.getValue(checkNotNull(slot)) to
                ((profile["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: document.header.profileNames.getOrNull(index).orEmpty())
        }.toMap()
    }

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

    fun restoreEntries(
        document: BackupDocument,
        destination: Map<Int, String>,
        selection: OnlineRestoreSelection? = null
    ): Map<BackupPart, List<BackupEntry>> {
        val source = profileSlots(profileJson(document.entries))
        if (destination.values.toSet().size != destination.size) throw OnlineBackupProfilesUnavailable()
        val selectedProfiles = selection?.profiles ?: source.values.toSet()
        if (!source.values.containsAll(selectedProfiles)) throw OnlineBackupProfilesUnavailable()
        val targets = source.filterValues { it in selectedProfiles }.mapValues { (_, remote) ->
            destination.entries.singleOrNull { it.value == remote }?.key ?: throw OnlineBackupProfilesUnavailable()
        }
        return document.entries.filterKeys { it != BackupPart.HISTORY }.mapNotNull { (part, entries) ->
            val selected = entries.mapNotNull { original ->
                if (!BackupCatalog.newRestoreAllowed(original)) return@mapNotNull null
                val entry = if (selection == null) original else when {
                    part != BackupPart.SECRETS -> original.takeIf { selection.settings }
                    original.store == "addon_preferences" || original.store == "layout_settings" ->
                        original.takeIf { selection.extras }
                    original.kind == BackupStoreKind.PROTECTED ->
                        original.takeIf { PortableKey.available(it).any(selection.keys::contains) }
                    else -> original.copy(values = original.values.filterKeys {
                        PortableKey.field(original.store, it) in selection.keys
                    }).takeIf { it.values.isNotEmpty() }
                } ?: return@mapNotNull null
                if (entry.store == "profile_settings" && "profiles_json" in entry.values) return@mapNotNull null
                if (entry.profileId != null && entry.profileId != 0 && entry.profileId !in targets) return@mapNotNull null
                if (entry.store == "profile_local_avatars") {
                    return@mapNotNull entry.copy(values = entry.values.mapNotNull { (key, value) ->
                        val target = key.drop(1).toIntOrNull()?.let(targets::get)
                        target?.let { "p$it" to value }
                    }.toMap()).takeIf { it.values.isNotEmpty() }
                }
                val legacyAddons = entry.values["installed_addon_urls"] as? BackupValue.Texts
                val values = if (entry.store == "addon_preferences" && legacyAddons != null &&
                    "installed_addon_urls_ordered" !in entry.values
                ) entry.values + ("installed_addon_urls_ordered" to BackupValue.Text(
                    JsonArray(legacyAddons.value.map(::JsonPrimitive)).toString()
                )) else entry.values
                entry.copy(profileId = entry.profileId?.let { if (it == 0) 0 else targets.getValue(it) }, values = values)
            }
            if (selected.isEmpty()) null else part to selected
        }.toMap()
    }
}


/** Profile-specific cloud backup. Global settings and other profiles never enter this document. */
internal data class IndividualBackupScope(val owner: String, val profile: String, val slot: Int, val name: String) {
    init {
        val uuid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        require(uuid.matches(owner) && uuid.matches(profile) && slot > 0)
    }
}
internal object IndividualBackupDocument {
    fun includes(spec: BackupStoreSpec): Boolean =
        spec.kind in setOf(BackupStoreKind.PROFILE_STORE, BackupStoreKind.FILE) &&
            spec.part != BackupPart.HISTORY && !BackupCatalog.localOnlyStore(spec.name)
    private fun owned(entry: BackupEntry, slot: Int): Boolean =
        entry.profileId == slot && BackupCatalog.spec(entry.kind, entry.store)?.let(::includes) == true &&
            BackupCatalog.newRestoreAllowed(entry)

    fun encode(scope: IndividualBackupScope, header: BackupHeader,
        collected: Map<BackupPart, List<BackupEntry>>, credentials: Boolean): String {
        require(collected.values.flatten().all { owned(it, scope.slot) })
        val profile = JsonArray(listOf(buildJsonObject {
            put("id", scope.slot)
            put("serverProfileId", scope.profile)
            put("name", scope.name)
        })).toString()
        val identity = BackupEntry(BackupStoreKind.BOX_STORE, "profile_settings",
            values = mapOf("profiles_json" to BackupValue.Text(profile)))
        val entries = collected.filterKeys { it == BackupPart.SETTINGS || it == BackupPart.SECRETS } +
            (BackupPart.PROFILES to listOf(identity))
        return OnlineBackupDocument.encode(scope.owner,
            header.copy(profileNames = listOf(scope.name)), entries, credentials).also { decode(it, scope) }
    }
    fun decode(text: String, scope: IndividualBackupScope): BackupDocument =
        OnlineBackupDocument.decode(text, scope.owner).also { validate(it, scope) }
    fun validate(document: BackupDocument, scope: IndividualBackupScope) {
        val source = OnlineBackupDocument.profileSlots(OnlineBackupDocument.profileJson(document.entries))
        require(source.size == 1 && source.values.single() == scope.profile)
        require(document.header.profileNames.size == 1)
        val identity = document.entries[BackupPart.PROFILES].orEmpty().single()
        require(identity.kind == BackupStoreKind.BOX_STORE && identity.store == "profile_settings" &&
            identity.profileId == null && identity.text == null && identity.values.keys == setOf("profiles_json"))
        require(document.entries.keys.all { it in setOf(BackupPart.PROFILES, BackupPart.SETTINGS, BackupPart.SECRETS) })
        require(document.entries.filterKeys { it != BackupPart.PROFILES }.values.flatten().all { owned(it, source.keys.single()) })
        BackupRestoreChecks.validateOnline(document.entries)
    }
    fun restoreEntries(document: BackupDocument, scope: IndividualBackupScope,
        selection: OnlineRestoreSelection): Map<BackupPart, List<BackupEntry>> {
        validate(document, scope)
        require(selection.profiles == setOf(scope.profile) && selection.keys.none(PortableKey::global))
        return OnlineBackupDocument.restoreEntries(document, mapOf(scope.slot to scope.profile), selection)
            .also { entries -> require(entries.values.flatten().all { owned(it, scope.slot) }) }
    }
}
