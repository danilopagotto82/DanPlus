package com.nuvio.tv.core.ordemcerta

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.ratinglimit.RatingLimitGate
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.domain.repository.CatalogRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

internal const val OC_ANONYMOUS_CANDIDATE = "https://ordem-certa-danplus-lab.danilopagotto2013.workers.dev/addon/oc/v1/manifest.json"
// Verified LAB anonymous HTTPS handoff 2026-12-16; Combined/release gates remain separate.
internal object OcAnonymousRelease {
    val officialManifest: String? = OC_ANONYMOUS_CANDIDATE
}
internal fun ocAnonymousManifestUrl(text: String): HttpUrl? = text.trim().toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() &&
        it.query == null && it.fragment == null && it.host.contains('.') &&
        !it.host.matches(Regex("[0-9.]+")) && it.encodedPath == "/addon/oc/v1/manifest.json"
}
internal fun ocAnonymousReadUrl(url: HttpUrl, manifest: HttpUrl): Boolean {
    if (!url.isHttps || url.host != manifest.host || url.port != manifest.port ||
        url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return false
    val path = manifest.encodedPath.removeSuffix("/manifest.json")
    if (url.encodedPath == manifest.encodedPath) return url.query == null
    if (url.encodedPath.matches(Regex(Regex.escape(path) + "/catalog/all/oc\\.family\\.[a-f0-9]{64}\\.r[0-9]+:[a-z0-9_:-]{1,200}(/skip=[0-9]{1,8})?\\.json"))) return url.query == null
    if (url.encodedPath != "$path/lookup") return false
    return runCatching {
        val p = url.queryParameterNames.associateWith { url.queryParameterValues(it).single() ?: error("missing") }
        val q = OcQuery(OcKind.LOOKUP, provider = p["provider"], type = p["type"], id = p["id"],
            season = p["season"]?.toInt(), episode = p["episode"]?.toInt())
        val v = requireNotNull(p["version"])
        v.matches(Regex("[a-f0-9]{64}")) && p == q.parameters(p.getValue("offset").toInt(), p.getValue("limit").toInt(), v)
    }.getOrDefault(false)
}
internal data class OcAddonConfig(val enabled: Boolean = false, val address: String = OC_ANONYMOUS_CANDIDATE)
internal data class OcAddonOwner(val profile: OcFamilyProfile, val serverProfileId: String?) {
    val id get() = profile.id
}
internal data class OcDisplayPrefs(
    val recommended: Boolean = true, val single: Boolean = true, val multiple: Boolean = true,
    val alternatives: Boolean = true, val release: Boolean = true
) {
    fun visibleShelves(shelves: List<OcShelf>): List<OcShelf> {
        val visible = shelves.filter { shelf ->
            when (shelf.id.substringBefore(':')) {
                "recommended" -> recommended
                "single" -> single
                "multiple" -> multiple
                "alternatives" -> alternatives
                "release" -> release
                else -> true
            }
        }
        // The user's filters must never strand an otherwise valid catalog on an empty page.
        return visible.ifEmpty { shelves }
    }
}
internal data class OcCoverChoice(val variantId: String, val entryId: String)
internal data class OcPersonalization(
    val covers: Map<String, OcCoverChoice> = emptyMap(),
    val mainJourneys: Map<String, String> = emptyMap()
)
private fun ocPersonalId(value: String): Boolean =
    value.length in 1..256 && value.none { it.isISOControl() }

internal data class OcAddonLoadProgress(val message: String, val completed: Int? = null,
    val total: Int? = null, val title: String? = null) {
    val fraction: Float? get() = if (completed != null && total != null && total > 0)
        (completed.toFloat() / total).coerceIn(0f, 1f) else null
}
internal data class OcScanSummary(val completed: Int, val total: Int, val previous: Int?, val updatedAt: Long)
internal data class OcAddonStatus(val owner: OcAddonOwner? = null, val ready: Boolean = false,
    val message: String = "", val progress: OcAddonLoadProgress? = null)
internal data class OcAnonymousRead(val manifest: HttpUrl, val repository: CatalogRepository,
    val current: () -> Boolean, val onInvalidated: () -> Unit, val onSnapshotChanged: () -> Unit)

@Singleton
internal class OcAddonSettings @Inject constructor(private val factory: ProfileDataStoreFactory,
    private val profiles: ProfileManager, private val limits: RatingLimitGate) {
    private val enabled = booleanPreferencesKey("enabled")
    private val address = stringPreferencesKey("manifest")
    private val showRecommended = booleanPreferencesKey("show_recommended")
    private val showSingle = booleanPreferencesKey("show_single")
    private val showMultiple = booleanPreferencesKey("show_multiple")
    private val showAlternatives = booleanPreferencesKey("show_alternatives")
    private val showRelease = booleanPreferencesKey("show_release")
    private val currentConfig = java.util.concurrent.atomic.AtomicReference<Pair<OcAddonOwner,OcAddonConfig>?>(null)
    private val refresh = MutableStateFlow(0L)
    val refreshRequests = refresh.asStateFlow()
    private val state = MutableStateFlow(OcAddonStatus())
    val status = state.asStateFlow()
    fun owner(): OcAddonOwner? = profiles.activeProfile?.takeIf {
        profiles.activeProfileReady.value && limits.limitFor(it.id) == null
    }?.let { OcAddonOwner(OcFamilyProfile(it.id.toString(), profiles.profileSelectionRevision.value,
        profiles.profileHistoryGenerationChanges.value), it.serverProfileId) }
    fun observe(owner: OcAddonOwner) = flow {
        if (owner() != owner) { emit(OcAddonConfig()); return@flow }
        emitAll(factory.get(owner.id.toInt(), "ordem_certa_addon").data.map {
            OcAddonConfig(it[enabled] ?: false, it[address] ?: OC_ANONYMOUS_CANDIDATE)
        })
    }.onEach { if (owner() == owner) currentConfig.set(owner to it) }
    private val scanDone = androidx.datastore.preferences.core.intPreferencesKey("scan_done")
    private val scanTotal = androidx.datastore.preferences.core.intPreferencesKey("scan_total")
    private val scanPrevious = androidx.datastore.preferences.core.intPreferencesKey("scan_previous")
    private val scanTime = androidx.datastore.preferences.core.longPreferencesKey("scan_time")
    fun observeScanSummary(owner: OcAddonOwner) = flow {
        if (owner() != owner) { emit(null); return@flow }
        emitAll(factory.get(owner.id.toInt(), "ordem_certa_addon").data.map { prefs ->
            val done = prefs[scanDone]
            val total = prefs[scanTotal]
            val time = prefs[scanTime]
            if (owner() == owner && done != null && total != null && done == total && time != null)
                OcScanSummary(done, total, prefs[scanPrevious], time) else null
        })
    }
    suspend fun recordCompletedScan(owner: OcAddonOwner, config: OcAddonConfig, progress: OcAddonLoadProgress, isCurrent: () -> Boolean) {
        val done = progress.completed ?: return
        val total = progress.total ?: return
        if (done != total || total < 0) return
        profiles.selectionMutex.withLock {
            if (!current(owner, config) || !isCurrent()) return@withLock
            factory.get(owner.id.toInt(), "ordem_certa_addon").edit { prefs ->
                if (!current(owner, config) || !isCurrent()) return@edit
                prefs[scanDone]?.takeIf { it != done }?.let { prefs[scanPrevious] = it }
                prefs[scanDone] = done
                prefs[scanTotal] = total
                prefs[scanTime] = System.currentTimeMillis()
            }
        }
    }
    fun observeDisplay(owner: OcAddonOwner) = flow {
        if (owner() != owner) { emit(OcDisplayPrefs()); return@flow }
        emitAll(factory.get(owner.id.toInt(), "ordem_certa_addon").data.map {
            OcDisplayPrefs(it[showRecommended] ?: true, it[showSingle] ?: true,
                it[showMultiple] ?: true, it[showAlternatives] ?: true, it[showRelease] ?: true)
        })
    }
    suspend fun saveDisplay(owner: OcAddonOwner, prefs: OcDisplayPrefs): Boolean =
        profiles.selectionMutex.withLock {
            if (owner() != owner || !(prefs.recommended || prefs.single || prefs.multiple)) return@withLock false
            factory.get(owner.id.toInt(), "ordem_certa_addon").edit {
                it[showRecommended] = prefs.recommended
                it[showSingle] = prefs.single
                it[showMultiple] = prefs.multiple
                it[showAlternatives] = prefs.alternatives
                it[showRelease] = prefs.release
            }
            // Presentation only: do not invalidate a manifest, restart its reader or change authorization.
            true
        }
    fun observePersonalization(owner: OcAddonOwner) = flow {
        if (owner() != owner) { emit(OcPersonalization()); return@flow }
        emitAll(factory.get(owner.id.toInt(), "ordem_certa_addon").data.map { prefs ->
            val covers = mutableMapOf<String, OcCoverChoice>()
            val mains = mutableMapOf<String, String>()
            prefs.asMap().forEach { (key, raw) ->
                val value = raw as? String ?: return@forEach
                when {
                    key.name.startsWith("personal_cover:") -> {
                        val group = key.name.removePrefix("personal_cover:")
                        val parts = value.split('\n')
                        if (ocPersonalId(group) && parts.size == 2 && parts.all(::ocPersonalId))
                            covers[group] = OcCoverChoice(parts[0], parts[1])
                    }
                    key.name.startsWith("personal_main:") -> {
                        val group = key.name.removePrefix("personal_main:")
                        if (ocPersonalId(group) && ocPersonalId(value)) mains[group] = value
                    }
                }
            }
            if (owner() == owner) OcPersonalization(covers, mains) else OcPersonalization()
        })
    }
    suspend fun saveCover(owner: OcAddonOwner, universeId: String, choice: OcCoverChoice?): Boolean =
        profiles.selectionMutex.withLock {
            if (owner() != owner || !ocPersonalId(universeId) ||
                (choice != null && (!ocPersonalId(choice.variantId) || !ocPersonalId(choice.entryId)))) return@withLock false
            val key = stringPreferencesKey("personal_cover:$universeId")
            factory.get(owner.id.toInt(), "ordem_certa_addon").edit {
                if (choice == null) it.remove(key)
                else it[key] = choice.variantId + "\n" + choice.entryId
            }
            true
        }
    suspend fun saveMainJourney(owner: OcAddonOwner, universeId: String, choice: String?): Boolean =
        profiles.selectionMutex.withLock {
            if (owner() != owner || !ocPersonalId(universeId) ||
                (choice != null && !ocPersonalId(choice))) return@withLock false
            val key = stringPreferencesKey("personal_main:$universeId")
            factory.get(owner.id.toInt(), "ordem_certa_addon").edit {
                if (choice == null) it.remove(key) else it[key] = choice
            }
            true
        }
    fun current(owner: OcAddonOwner, config: OcAddonConfig) =
        owner() == owner && currentConfig.get() == (owner to config) && config.enabled
    fun retry(owner: OcAddonOwner) {
        if (owner() == owner) { clear(owner); refresh.value += 1L }
    }
    fun publish(owner: OcAddonOwner, ready: Boolean, message: String, progress: OcAddonLoadProgress? = null) {
        if (owner() == owner) state.value = OcAddonStatus(owner, ready, message, progress)
    }
    fun clear(owner: OcAddonOwner) {
        if (state.value.owner == owner) state.value = OcAddonStatus()
    }
    suspend fun save(owner: OcAddonOwner, config: OcAddonConfig): Boolean {
        val url = ocAnonymousManifestUrl(config.address) ?: return false
        return profiles.selectionMutex.withLock {
            if (owner() != owner) return@withLock false
            val id = owner.id.toInt()
            val canonical = config.copy(address = url.toString())
            if (currentConfig.get() == (owner to canonical)) return@withLock true
            currentConfig.set(null); clear(owner)
            factory.get(id, "ordem_certa_addon").edit {
                if ((it[address] ?: OC_ANONYMOUS_CANDIDATE) != canonical.address) {
                    it.remove(scanDone); it.remove(scanTotal); it.remove(scanPrevious); it.remove(scanTime)
                }
                it[enabled] = canonical.enabled; it[address] = canonical.address
            }
            currentConfig.set(owner to canonical)
            true
        }
    }
}
