package com.nuvio.tv.core.backup

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.player.thumbnail.SeekrPreviews
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.profile.ProtectedProfilePreferences
import com.nuvio.tv.core.scout.ask.AskKeyVault
import com.nuvio.tv.core.sync.ProfileSettingsSyncStateStore
import com.nuvio.tv.data.local.ContinueWatchingSnapshotStorage
import com.nuvio.tv.data.local.ProfileDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.backupProfilesStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock

/** Reads every store in [BackupCatalog] into a backup, and writes a backup's chosen parts back. */
@Singleton
class BackupStores @Inject internal constructor(
    @param:ApplicationContext private val context: Context,
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager,
    private val authManager: AuthManager,
    private val restoreLocal: AndroidOnlineRestoreLocal,
    private val askKeyVault: AskKeyVault,
    private val syncStateStore: ProfileSettingsSyncStateStore,
    private val profileDataStore: ProfileDataStore,
    private val snapshotStorage: ContinueWatchingSnapshotStorage
) {
    suspend fun collect(): Map<BackupPart, List<BackupEntry>> =
        collect(profileManager.profiles.value.map { it.id }.ifEmpty { listOf(1) }, null)

    internal suspend fun <T> withStableOnlineProfiles(owner: String, action: suspend (Map<Int, String>) -> T): T =
        snapshotStorage.lifecycleMutex.withLock {
            profileDataStore.withStableBackupProfiles {
                OnlineRestoreWindow.exclusive {
                    val raw = context.backupProfilesStore().data.first()[stringPreferencesKey("profiles_json")]
                    val slots = OnlineBackupDocument.profileSlots(raw)
                    restoreLocal.verifyBinding(RestoreBinding(owner, slots))
                    action(slots)
                }
            }
        }

    internal suspend fun collectIndividualOnline(slot: Int, credentials: Boolean): Map<BackupPart, List<BackupEntry>> =
        collect(listOf(slot), credentials, individual = true)

    internal fun deviceProfileNames(): Map<String,String> = profileManager.profiles.value.mapNotNull { profile ->
        profile.serverProfileId?.takeIf { it.isNotBlank() }?.let { it to profile.name }
    }.toMap()

    internal suspend fun collectDevice(profiles: Set<Int>): List<BackupEntry> {
        return BackupCatalog.stores.filter(DeviceBackupDocument::includes).flatMap { spec ->
            when (spec.kind) {
                BackupStoreKind.PROFILE_STORE -> profiles.mapNotNull { profile ->
                    val values = factory.get(profile, spec.name).data.first().toBackupValues()
                    require(BackupCatalog.profileStoreFileName(spec.name,profile) !in factory.corruptedFileNames)
                    DeviceBackupDocument.select(BackupEntry(spec.kind,spec.name,profile,values), profiles)
                }
                BackupStoreKind.BOX_STORE -> {
                    val store = checkNotNull(restoreLocal.boxStore(spec.name))
                    listOfNotNull(DeviceBackupDocument.select(
                        BackupEntry(spec.kind,spec.name,values=store.data.first().toBackupValues()), profiles))
                }
                else -> emptyList()
            }
        }
    }

    internal fun validateOnlineCredentials(entries: List<BackupEntry>) {
        entries.filter { it.kind == BackupStoreKind.PROTECTED }.forEach { entry ->
            val text = entry.text ?: throw OnlineBackupCredentialUnavailable()
            val valid = when (entry.store) {
                "danplus_seekr_key" -> SeekrPreviews.hasValidFormat(text)
                "danplus_wetrakr_client" -> text.isNotEmpty() && text.length <= 256 && text.none(Char::isWhitespace)
                "scout_ask_keys" -> strictAskKeys(text).configs.values.any { it.key.isNotBlank() }
                else -> text.isNotBlank()
            }
            if (!valid) throw OnlineBackupCredentialUnavailable()
        }
    }

    private suspend fun collect(profileIds: Collection<Int>, onlineCredentials: Boolean?,
        individual: Boolean = false): Map<BackupPart, List<BackupEntry>> {
        val result = linkedMapOf<BackupPart, MutableList<BackupEntry>>()
        fun add(part: BackupPart, entry: BackupEntry) {
            val kept = if (onlineCredentials == null) BackupCatalog.localExport(part, entry) else entry
            if (kept != null) result.getOrPut(part) { mutableListOf() } += kept
        }

        val specs = BackupCatalog.stores.filter { !BackupCatalog.localOnlyStore(it.name) &&
            (!individual || IndividualBackupDocument.includes(it)) &&
            (onlineCredentials == null || OnlineBackupDocument.includes(it, onlineCredentials)) }
        specs.forEach { spec ->
            when (spec.kind) {
                BackupStoreKind.PROFILE_STORE -> profileIds.forEach { profileId ->
                    if (!dataStoreFileExists(BackupCatalog.profileStoreFileName(spec.name, profileId))) return@forEach
                    val values = factory.get(profileId, spec.name).data.first().toBackupValues()
                    BackupCatalog.exportProfileStore(spec, values).forEach { (part, partValues) ->
                        add(part, BackupEntry(spec.kind, spec.name, profileId, partValues))
                    }
                }
                BackupStoreKind.BOX_STORE -> {
                    val store = restoreLocal.boxStore(spec.name) ?: return@forEach
                    if (!dataStoreFileExists(spec.name)) return@forEach
                    BackupCatalog.split(spec, store.data.first().toBackupValues()).forEach { (part, partValues) ->
                        add(part, BackupEntry(spec.kind, spec.name, null, partValues))
                    }
                }
                BackupStoreKind.PREFS -> {
                    val values = context.getSharedPreferences(spec.name, Context.MODE_PRIVATE).all
                        .mapNotNull { (key, raw) -> BackupValue.of(raw)?.let { key to it } }.toMap()
                    BackupCatalog.split(spec, values).forEach { (part, partValues) ->
                        add(part, BackupEntry(spec.kind, spec.name, null, partValues))
                    }
                }
                BackupStoreKind.PROTECTED -> {
                    val alias = spec.keyAlias ?: return@forEach
                    val raw = context.getSharedPreferences(spec.name, Context.MODE_PRIVATE)
                    val protected = ProtectedProfilePreferences(context, spec.name, alias)
                    val slots = if (spec.global) listOf(0) else if (onlineCredentials == null) {
                        raw.all.keys.mapNotNull { key ->
                            key.removePrefix("profile.").toIntOrNull()?.takeIf { it >= 1 && key == "profile.$it" }
                        }.sorted()
                    } else profileIds
                    slots.forEach { profileId ->
                        val text = (if (onlineCredentials == null) runCatching { protected.read(profileId) }.getOrNull()
                        else readOnlineCredential(protected, profileId)) ?: return@forEach
                        add(spec.part, BackupEntry(spec.kind, spec.name, profileId, text = text))
                    }
                }
                BackupStoreKind.FILE -> profileIds.forEach { profileId ->
                    val file = profileFile(spec, profileId) ?: return@forEach
                    if (!file.isFile) return@forEach
                    val text = if (onlineCredentials != null) file.readText()
                        else runCatching { file.readText() }.getOrNull() ?: return@forEach
                    add(spec.part, BackupEntry(spec.kind, spec.name, profileId, text = text))
                }
                BackupStoreKind.SECTION -> Unit
            }
        }
        return result
    }

    fun header(
        parts: Set<BackupPart>,
        nowMs: Long = System.currentTimeMillis(),
        sections: Map<String, Boolean> = emptyMap()
    ) = BackupHeader(
        createdAtMs = nowMs,
        appVersion = BuildConfig.VERSION_NAME,
        device = currentDevice(),
        profileNames = profileManager.profiles.value.map { it.name },
        parts = parts,
        sections = sections
    )

    val isSignedIn: Boolean get() = authManager.isAuthenticated

    fun currentDevice() = BackupDevice(Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty(), Build.VERSION.SDK_INT)

    /**
     * Writes [entries] for the chosen [parts]. Keys of a part the backup does not have are removed, so the
     * part ends up exactly as saved; keys of other parts stay as they are.
     */
    suspend fun apply(entries: Map<BackupPart, List<BackupEntry>>, parts: Set<BackupPart>): BackupApplyResult =
        OnlineRestoreWindow.edit { applyLegacy(entries, parts) }

    private suspend fun applyLegacy(entries: Map<BackupPart, List<BackupEntry>>, parts: Set<BackupPart>): BackupApplyResult {
        val signedIn = authManager.isAuthenticated
        val actor = authManager.currentUserId
        val (cinemaEntries, otherSettings) = entries[BackupPart.SETTINGS].orEmpty().partition { it.isCinemaSettings }
        val restoredProfiles = mutableSetOf<Int>()
        var written = 0
        var failed = 0
        parts.forEach { part ->
            if (part == BackupPart.HISTORY && signedIn) return@forEach
            val partEntries = if (part == BackupPart.SETTINGS) otherSettings else entries[part].orEmpty()
            partEntries.forEach { entry ->
                try {
                    if (!BackupCatalog.newRestoreAllowed(entry)) failed++
                    else if (write(part, entry, signedIn, restoredProfiles)) written++
                } catch (error: Exception) {
                    failed++
                }
            }
        }
        if (BackupPart.SETTINGS in parts && cinemaEntries.isNotEmpty()) {
            val sourceProfiles = entries[BackupPart.PROFILES].orEmpty().firstOrNull {
                it.kind == BackupStoreKind.BOX_STORE && it.store == "profile_settings"
            }?.values?.get("profiles_json") as? BackupValue.Text
            val targets = runCatching {
                val localProfiles = context.backupProfilesStore().data.first()[stringPreferencesKey("profiles_json")]
                BackupRestoreChecks.cinemaRestoreTargets(sourceProfiles?.value, localProfiles, signedIn)
            }.getOrDefault(emptyMap())
            for (entry in cinemaEntries) {
                val target = entry.profileId?.let { targets[it] }
                if (target == null || authManager.currentUserId != actor || authManager.isAuthenticated != signedIn) {
                    failed++
                    continue
                }
                val portable = portableCinemaValues(entry.values)
                // A legacy technical-only entry is not a successful portable restore.
                if (portable != entry.values) failed++
                if (portable.isEmpty()) continue
                try {
                    if (write(BackupPart.SETTINGS, entry.copy(profileId = target, values = portable), signedIn, restoredProfiles)) written++
                    else failed++
                } catch (_: Exception) {
                    failed++
                }
            }
        }
        if (!signedIn && BackupPart.HISTORY in parts) {
            BackupHistory.storesToEmpty(entries[BackupPart.HISTORY].orEmpty()).forEach { (name, profileId) ->
                val spec = BackupCatalog.spec(BackupStoreKind.PROFILE_STORE, name) ?: return@forEach
                if (!dataStoreFileExists(BackupCatalog.profileStoreFileName(name, profileId))) return@forEach
                try {
                    factory.get(profileId, name).edit { prefs ->
                        prefs.replacePart(spec, BackupPart.HISTORY, emptyMap())
                        spec.resetKeys.forEach { prefs.remove(stringPreferencesKey(it)) }
                    }
                } catch (error: Exception) {
                    failed++
                }
            }
        }
        if (signedIn && (BackupPart.SETTINGS in parts || BackupPart.SECRETS in parts)) {
            val userId = authManager.currentUserId
            restoredProfiles.forEach { profileId -> runCatching { syncStateStore.markPending(profileId, userId) } }
        }
        return BackupApplyResult(written, failed)
    }

    internal suspend fun applyOnline(
        binding: RestoreBinding,
        entries: Map<BackupPart, List<BackupEntry>>,
        keys: Set<PortableKey>,
        current: () -> Unit
    ) {
        require(entries.values.flatten().all(BackupCatalog::newRestoreAllowed))
        require(keys.none { BackupCatalog.localOnlyStore(it.store) })
        val planned = entries.values.flatten().groupBy { Triple(it.kind, it.store, it.profileId) }.values.mapNotNull { group ->
            val entry = group.first().copy(values = group.flatMap { it.values.entries }.associate { it.toPair() })
            if (entry.store == "debrid_settings" && "real_debrid_api_key" in entry.values) {
                val store = factory.get(checkNotNull(entry.profileId), entry.store)
                if (OnlineBackupDocument.isRealDebridSession(store.data.first().toBackupValues()["real_debrid_api_key"])) {
                    throw OnlineBackupExistingSession()
                }
            }
            if (entry.store == "scout_ask_keys") {
                val slot = checkNotNull(entry.profileId)
                val old = readOnlineCredential(protected(entry.store), slot)
                val merged = mergeAskKeys(checkNotNull(entry.text), old, keys, replace = true) ?: return@mapNotNull null
                entry.copy(text = merged)
            } else entry
        }
        if (planned.isEmpty()) throw OnlineBackupEmptySelection()
        restoreLocal.apply(binding, planned, current)
    }

    internal suspend fun shareKeys(
        owner: String,
        source: com.nuvio.tv.domain.model.UserProfile,
        destinations: List<com.nuvio.tv.domain.model.UserProfile>,
        selected: Set<PortableKey>,
        visualGroups: Set<VisualShareGroup>,
        replace: Boolean,
        trackCommit: suspend (Int, suspend () -> Unit) -> Unit,
        current: () -> Unit
    ): KeyShareResult = withStableOnlineProfiles(owner) { slots ->
        current()
        val targets = keyShareTargets(slots, source.id to source.serverProfileId,
            destinations.map { it.id to it.serverProfileId })
        require((selected.isNotEmpty() || visualGroups.isNotEmpty()) && selected.none(PortableKey::global))
        require(selected.none { BackupCatalog.localOnlyStore(it.store) })
        val binding = RestoreBinding(owner, slots)
        val fieldGroups = selected.filter { it.field != null }.groupBy(PortableKey::store)
        val sourceFields = fieldGroups.keys.associateWith { factory.get(source.id, it).data.first().toBackupValues() }
        val visualSource = visualGroups.associateWith { group ->
            factory.get(source.id, group.store).data.first().toBackupValues().also {
                require(BackupCatalog.profileStoreFileName(group.store, source.id) !in factory.corruptedFileNames)
            }
        }
        val askKeys = selected.filterTo(mutableSetOf()) { it.ask != null }
        val askSource = if (askKeys.isEmpty()) null else readOnlineCredential(protected("scout_ask_keys"), source.id)
        var changed = 0
        var skipped = 0
        var failed = 0
        for (target in targets) {
            try {
                current()
                var copied = 0
                val entries = fieldGroups.mapNotNull { (name, keys) ->
                    val local = factory.get(target, name).data.first().toBackupValues()
                    val chosen = keys.mapNotNull { key ->
                        val field = checkNotNull(key.field)
                        val incoming = sourceFields.getValue(name)[field]
                        val existing = local[field]
                        if (canShareKey(key, incoming, existing, replace)) field to checkNotNull(incoming) else null
                    }.toMap()
                    copied += chosen.size
                    BackupEntry(BackupStoreKind.PROFILE_STORE, name, target, chosen).takeIf { chosen.isNotEmpty() }
                }.toMutableList()
                if (askSource != null) {
                    val existing = readOnlineCredential(protected("scout_ask_keys"), target)
                    val merged = mergeAskKeys(askSource, existing, askKeys, replace)
                    if (merged != null) {
                        val before = existing?.let(::strictAskKeys)?.configs.orEmpty()
                        copied += strictAskKeys(merged).configs.count { (provider, config) -> before[provider] != config }
                        entries += BackupEntry(BackupStoreKind.PROTECTED, "scout_ask_keys", target, text = merged)
                    }
                }
                val expectedVisual = mutableListOf<BackupEntry>()
                for (group in visualGroups) {
                    current()
                    val local = factory.get(target, group.store).data.first().toBackupValues()
                    require(BackupCatalog.profileStoreFileName(group.store, target) !in factory.corruptedFileNames)
                    val sourceValues = visualSource.getValue(group)
                    // Source must still match the snapshot; do not copy a changed draft.
                    check(factory.get(source.id, group.store).data.first().toBackupValues() == sourceValues)
                    val chosen = ProfileVisualSharePolicy.changes(group, sourceValues, local, replace)
                    if (chosen.isEmpty()) continue
                    require(ProfileVisualPayloadValidation.valid(chosen)) { "Invalid visual configuration" }
                    val entry = BackupEntry(BackupStoreKind.PROFILE_STORE, group.store, target, chosen)
                    expectedVisual += entry.copy(values = local.filterKeys { it in chosen })
                    entries += entry
                    copied++
                }
                if (entries.isNotEmpty()) trackCommit(target) { restoreLocal.apply(binding, entries, current, expectedVisual) }
                if (entries.any { it.store == "scout_ask_keys" }) askKeyVault.refreshAfterLocalCopy()
                changed += copied
                skipped += selected.size + visualGroups.size - copied
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: OnlineBackupRollbackFailed) {
                return@withStableOnlineProfiles KeyShareResult(changed, skipped, failed + 1, quarantined = true)
            } catch (_: OnlineBackupDenied) {
                return@withStableOnlineProfiles KeyShareResult(changed, skipped, failed, accountChanged = true)
            } catch (_: Exception) {
                failed++
            }
        }
        KeyShareResult(changed, skipped, failed)
    }

    private suspend fun write(
        part: BackupPart,
        entry: BackupEntry,
        signedIn: Boolean,
        restoredProfiles: MutableSet<Int>
    ): Boolean {
        require(BackupCatalog.newRestoreAllowed(entry))
        val spec = BackupCatalog.spec(entry.kind, entry.store) ?: return false
        when (entry.kind) {
            BackupStoreKind.PROFILE_STORE -> {
                val profileId = entry.profileId ?: return false
                factory.get(profileId, spec.name).edit { prefs ->
                    prefs.replacePart(spec, part, entry.values)
                    if (part == spec.part) spec.resetKeys.forEach { prefs.remove(stringPreferencesKey(it)) }
                }
                if (part != BackupPart.HISTORY && !entry.isCinemaSettings) restoredProfiles += profileId
            }
            BackupStoreKind.BOX_STORE -> {
                val values = if (signedIn && spec.name == "profile_settings") {
                    entry.values - "profiles_json"
                } else entry.values
                if (part == BackupPart.PROFILES && values.isEmpty()) return false
                val store = restoreLocal.boxStore(spec.name) ?: return false
                store.edit { prefs -> prefs.replacePart(spec, part, values) }
            }
            BackupStoreKind.PREFS -> {
                val prefs = context.getSharedPreferences(spec.name, Context.MODE_PRIVATE)
                val editor = prefs.edit()
                prefs.all.keys.filter { BackupCatalog.partFor(spec, it) == part && it !in entry.values }
                    .forEach(editor::remove)
                entry.values.forEach(editor::putBackupValue)
                if (!editor.commit()) throw IOException("could not save ${spec.name}")
            }
            BackupStoreKind.PROTECTED -> {
                val profileId = entry.profileId ?: return false
                if (!BackupCatalog.validProtectedSlot(spec, profileId)) return false
                protected(entry.store).write(profileId, entry.text)
            }
            BackupStoreKind.FILE -> {
                val profileId = entry.profileId ?: return false
                val file = profileFile(spec, profileId) ?: return false
                BackupRestoreChecks.writeWhole(file, entry.text ?: return false)
            }
            BackupStoreKind.SECTION -> return false
        }
        return true
    }

    private fun protected(name: String): ProtectedProfilePreferences {
        val spec = checkNotNull(BackupCatalog.spec(BackupStoreKind.PROTECTED, name))
        return ProtectedProfilePreferences(context, name, checkNotNull(spec.keyAlias))
    }

    private fun readOnlineCredential(protected: ProtectedProfilePreferences, slot: Int): String? =
        try {
            protected.readForBackup(slot)
        } catch (_: Exception) {
            throw OnlineBackupCredentialUnavailable()
        }

    private fun dataStoreFileExists(fileName: String): Boolean =
        File(File(context.filesDir, "datastore"), "$fileName.preferences_pb").isFile

    private fun profileFile(spec: BackupStoreSpec, profileId: Int): File? =
        spec.filePrefix?.let { File(context.filesDir, "${it}_$profileId.json") }
}

internal fun android.content.SharedPreferences.Editor.putBackupValue(key: String, value: BackupValue?) {
    when (value) {
        null -> remove(key)
        is BackupValue.Text -> putString(key, value.value)
        is BackupValue.Flag -> putBoolean(key, value.value)
        is BackupValue.Whole -> putInt(key, value.value)
        is BackupValue.Big -> putLong(key, value.value)
        is BackupValue.Real -> putFloat(key, value.value)
        is BackupValue.Precise -> putFloat(key, value.value.toFloat())
        is BackupValue.Texts -> putStringSet(key, value.value)
    }
}
