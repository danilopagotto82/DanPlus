package com.nuvio.tv.core.scout.ask

import android.content.Context
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.profile.ProfileScopedCredentialStore
import com.nuvio.tv.core.profile.ProtectedProfilePreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

data class AskKeys(val active: AskProvider? = null, val configs: Map<AskProvider, AskConfig> = emptyMap()) {
    val activeConfig: AskConfig? get() = active?.let(configs::get)
}

internal object AskKeysCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(keys: AskKeys): String = buildJsonObject {
        keys.active?.let { put("active", it.id) }
        putJsonObject("configs") {
            keys.configs.forEach { (provider, config) ->
                putJsonObject(provider.id) {
                    put("key", config.key)
                    put("model", config.model)
                    put("baseUrl", config.baseUrl)
                }
            }
        }
    }.toString()

    fun decode(raw: String?): AskKeys {
        if (raw.isNullOrBlank()) return AskKeys()
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return AskKeys()
        val configs = (root["configs"] as? JsonObject).orEmpty().mapNotNull { (id, value) ->
            val provider = AskProvider.fromId(id) ?: return@mapNotNull null
            val obj = value as? JsonObject ?: return@mapNotNull null
            val key = obj.text("key") ?: return@mapNotNull null
            provider to AskConfig(provider, key, obj.text("model").orEmpty(), obj.text("baseUrl").orEmpty())
        }.toMap()
        return AskKeys(AskProvider.fromId(root.text("active"))?.takeIf(configs::containsKey), configs)
    }

    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
}

internal data class AskKeyOwner(val profileId: Int, val revision: Long, val stableId: String?, val historyGeneration: Long)

/** AI keys stay encrypted on this box. No sync service reads this store. */
@Singleton
class AskKeyVault @Inject constructor(
    @ApplicationContext context: Context,
    private val profileManager: dagger.Lazy<ProfileManager>
) : ProfileScopedCredentialStore {
    private val protected = ProtectedProfilePreferences(context, "scout_ask_keys", "scout_ask_keys_v1")
    private val changes = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val keys: Flow<AskKeys> get() = profileManager.get().activeProfileId.flatMapLatest { id ->
        changes.map { read(id) }
    }

    fun current(profileId: Int = profileManager.get().activeProfileId.value): AskKeys = read(profileId)

    internal fun refreshAfterLocalCopy() {
        changes.update { it + 1 }
    }

    internal fun captureOwner(): AskKeyOwner? {
        val manager = profileManager.get()
        if (!manager.activeProfileReady.value) return null
        val id = manager.activeProfileId.value
        val revision = manager.profileSelectionRevision.value
        val profile = manager.activeProfile?.takeIf { it.id == id } ?: return null
        return AskKeyOwner(id, revision, profile.serverProfileId, manager.profileHistoryGenerationChanges.value)
            .takeIf { ownerCurrent(it) }
    }

    internal fun ownerCurrent(owner: AskKeyOwner): Boolean {
        val manager = profileManager.get()
        return manager.activeProfileReady.value && manager.activeProfileId.value == owner.profileId &&
            manager.profileSelectionRevision.value == owner.revision &&
            manager.profileHistoryGenerationChanges.value == owner.historyGeneration &&
            manager.activeProfile?.let { it.id == owner.profileId && it.serverProfileId == owner.stableId } == true
    }

    internal fun ownerChanges(owner: AskKeyOwner): Flow<Boolean> {
        val manager = profileManager.get()
        return combine(manager.activeProfileId, manager.profileSelectionRevision, manager.activeProfileReady,
            manager.profiles, manager.profileHistoryGenerationChanges) { _, _, _, _, _ -> ownerCurrent(owner) }
    }

    @Synchronized internal fun save(owner: AskKeyOwner, config: AskConfig): Boolean {
        if (!ownerCurrent(owner) || config.provider == AskProvider.OTHER || config.key.isBlank() ||
            config.key.length > 1024 || config.key.any { it.code !in 33..126 }) return false
        val id = owner.profileId
        val keys = read(id)
        if (!ownerCurrent(owner)) return false
        protected.write(id, AskKeysCodec.encode(AskKeys(config.provider, keys.configs + (config.provider to config))))
        changes.update { it + 1 }
        return ownerCurrent(owner)
    }

    @Synchronized internal fun select(owner: AskKeyOwner, provider: AskProvider): Boolean {
        if (!ownerCurrent(owner)) return false
        val id = owner.profileId
        val keys = read(id)
        if (provider !in keys.configs || !ownerCurrent(owner)) return false
        protected.write(id, AskKeysCodec.encode(keys.copy(active = provider)))
        changes.update { it + 1 }
        return ownerCurrent(owner)
    }

    @Synchronized internal fun remove(owner: AskKeyOwner, provider: AskProvider): Boolean {
        if (!ownerCurrent(owner)) return false
        val id = owner.profileId
        val keys = read(id)
        val left = keys.configs - provider
        // No silent provider change on deletion.
        val active = keys.active?.takeIf { it != provider }
        if (!ownerCurrent(owner)) return false
        protected.write(id, if (left.isEmpty()) null else AskKeysCodec.encode(AskKeys(active, left)))
        changes.update { it + 1 }
        return ownerCurrent(owner)
    }

    private fun read(profileId: Int): AskKeys = AskKeysCodec.decode(protected.read(profileId))

    @Synchronized override fun removeProfile(profileId: Int) {
        protected.write(profileId, null)
        changes.value++
    }

    @Synchronized override fun clearAllProfiles() {
        protected.clear()
        changes.value++
    }
}
