package com.nuvio.tv.core.backup

import com.nuvio.tv.core.scout.ask.AskConfig
import com.nuvio.tv.core.scout.ask.AskKeysCodec
import com.nuvio.tv.core.scout.ask.AskProvider
import kotlinx.serialization.json.Json

/** A transfer selects individual credentials, including individual Ask providers. */
internal enum class PortableKey(val store: String, val field: String? = null, val ask: AskProvider? = null) {
    TORBOX("debrid_settings", "torbox_api_key"),
    PREMIUMIZE("debrid_settings", "premiumize_api_key"),
    ALLDEBRID("debrid_settings", "all_debrid_api_key"),
    REAL_DEBRID("debrid_settings", "real_debrid_api_key"),
    MDBLIST("mdblist_settings", "mdblist_api_key"),
    ANISKIP("animeskip_settings", "animeskip_client_id"),
    GEMINI("scout_ask_keys", ask = AskProvider.GEMINI),
    GROQ("scout_ask_keys", ask = AskProvider.GROQ),
    CHATGPT("scout_ask_keys", ask = AskProvider.CHATGPT),
    CLAUDE("scout_ask_keys", ask = AskProvider.CLAUDE),
    SEEKR("danplus_seekr_key"),
    TMDB("danplus_tmdb_key"),
    WETRAKR_CLIENT("danplus_wetrakr_client");

    val kind get() = if (field == null) BackupStoreKind.PROTECTED else BackupStoreKind.PROFILE_STORE
    val global get() = BackupCatalog.spec(kind, store)?.global == true
    val transferable get() = !BackupCatalog.localOnlyStore(store)

    companion object {
        fun field(store: String, field: String) = entries.firstOrNull { it.store == store && it.field == field }

        fun available(entry: BackupEntry): Set<PortableKey> = entries.filterTo(linkedSetOf()) { key ->
            if (!key.transferable || entry.kind != key.kind || entry.store != key.store) false
            else if (key.field != null) key.usable(entry.values[key.field])
            else if (key.ask != null) !AskKeysCodec.decode(entry.text).configs[key.ask]?.key.isNullOrBlank()
            else !entry.text.isNullOrBlank()
        }
    }

    fun usable(value: BackupValue?): Boolean =
        value is BackupValue.Text && value.value.isNotBlank() &&
            (this != REAL_DEBRID || !OnlineBackupDocument.isRealDebridSession(value))
}

/** The active Ask provider, model, endpoint and every unselected provider stay as configured on the destination. */
internal fun mergeAskKeys(source: String, destination: String?, selected: Set<PortableKey>, replace: Boolean): String? {
    val incoming = strictAskKeys(source)
    val current = destination?.let(::strictAskKeys) ?: AskKeysCodec.decode(null)
    val configs = current.configs.toMutableMap()
    for (provider in selected.mapNotNull(PortableKey::ask)) {
        val key = incoming.configs[provider]?.key?.takeIf { it.isNotBlank() } ?: continue
        val old = configs[provider]
        if (replace || old?.key.isNullOrBlank()) {
            configs[provider] = old?.copy(key = key) ?: AskConfig(provider, key)
        }
    }
    return if (configs == current.configs) null else AskKeysCodec.encode(current.copy(configs = configs))
}

internal fun strictAskKeys(raw: String) = AskKeysCodec.decode(raw).also {
    if (!runCatching {
            Json.parseToJsonElement(AskKeysCodec.encode(it)) == Json.parseToJsonElement(raw)
        }.getOrDefault(false)
    ) throw OnlineBackupCredentialUnavailable()
}

internal data class OnlineRestoreSelection(
    val profiles: Set<String>,
    val keys: Set<PortableKey>,
    val settings: Boolean,
    val extras: Boolean
)

internal data class KeyShareResult(
    val changed: Int,
    val skipped: Int,
    val failedTargets: Int,
    val quarantined: Boolean = false,
    val accountChanged: Boolean = false
)

internal fun canShareKey(key: PortableKey, incoming: BackupValue?, existing: BackupValue?, replace: Boolean): Boolean =
    key.usable(incoming) && incoming != existing &&
        (key != PortableKey.REAL_DEBRID || !OnlineBackupDocument.isRealDebridSession(existing)) &&
        (existing == null || existing is BackupValue.Text && (replace || existing.value.isBlank()))

internal fun keyShareTargets(
    localProfiles: Map<Int, String>,
    source: Pair<Int, String?>,
    destinations: List<Pair<Int, String?>>
): Set<Int> {
    val targets = destinations.toMap()
    fun matches(slot: Int, id: String?) = id != null && localProfiles[slot] == id
    if (!matches(source.first, source.second) || targets.isEmpty() || targets.size != destinations.size ||
        source.first in targets || !targets.all { (slot, id) -> matches(slot, id) }
    ) throw OnlineBackupProfilesUnavailable()
    return targets.keys
}
