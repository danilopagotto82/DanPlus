package com.nuvio.tv.core.backup

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.player.thumbnail.backupSeekThumbnailStore
import com.nuvio.tv.core.player.thumbnail.SeekrPreviews
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.profile.ProtectedProfilePreferences
import com.nuvio.tv.core.scout.ask.AskKeysCodec
import com.nuvio.tv.core.sync.ProfileSettingsSyncStateStore
import com.nuvio.tv.core.torrent.backupTorrentStore
import com.nuvio.tv.data.local.DeviceLocalPlayerPreferences
import com.nuvio.tv.data.local.ContinueWatchingSnapshotStorage
import com.nuvio.tv.data.local.ProfileDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.backupAppearanceStore
import com.nuvio.tv.data.local.backupDeviceUiStore
import com.nuvio.tv.data.local.backupOnboardingStore
import com.nuvio.tv.data.local.backupProfilesStore
import com.nuvio.tv.data.local.backupUiScaleStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock

/** Reads every store in [BackupCatalog] into a backup, and writes a backup's chosen parts back. */
@Singleton
class BackupStores @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager,
    private val authManager: AuthManager,
    private val deviceLocalPlayerPreferences: DeviceLocalPlayerPreferences,
    private val syncStateStore: ProfileSettingsSyncStateStore,
    private val profileDataStore: ProfileDataStore,
    private val snapshotStorage: ContinueWatchingSnapshotStorage
) {
    suspend fun collect(): Map<BackupPart, List<BackupEntry>> =
        collect(profileManager.profiles.value.map { it.id }.ifEmpty { listOf(1) }, null)

    internal suspend fun <T> withStableOnlineProfiles(action: suspend (Map<Int, String>) -> T): T =
        snapshotStorage.lifecycleMutex.withLock {
            profileDataStore.withStableBackupProfiles {
                val raw = context.backupProfilesStore().data.first()[stringPreferencesKey("profiles_json")]
                action(OnlineBackupDocument.profileSlots(raw))
            }
        }

    internal suspend fun collectOnline(profiles: Set<Int>, credentials: Boolean): Map<BackupPart, List<BackupEntry>> =
        collect(profiles, credentials)

    internal fun validateOnlineCredentials(entries: List<BackupEntry>) {
        val json = kotlinx.serialization.json.Json
        entries.filter { it.kind == BackupStoreKind.PROTECTED }.forEach { entry ->
            val text = entry.text ?: throw OnlineBackupCredentialUnavailable()
            val valid = when (entry.store) {
                "danplus_seekr_key" -> SeekrPreviews.hasValidFormat(text)
                "danplus_wetrakr_client" -> text.isNotEmpty() && text.length <= 256 && text.none(Char::isWhitespace)
                "scout_ask_keys" -> {
                    val keys = AskKeysCodec.decode(text)
                    keys.configs.isNotEmpty() && keys.configs.values.none { it.key.isBlank() } && runCatching {
                        json.parseToJsonElement(AskKeysCodec.encode(keys)) == json.parseToJsonElement(text)
                    }.getOrDefault(false)
                }
                else -> text.isNotBlank()
            }
            if (!valid) throw OnlineBackupCredentialUnavailable()
        }
    }

    private suspend fun collect(profileIds: Collection<Int>, onlineCredentials: Boolean?): Map<BackupPart, List<BackupEntry>> {
        val result = linkedMapOf<BackupPart, MutableList<BackupEntry>>()
        fun add(part: BackupPart, entry: BackupEntry) { result.getOrPut(part) { mutableListOf() } += entry }

        val specs = if (onlineCredentials == null) BackupCatalog.stores else
            (BackupCatalog.stores + OnlineBackupDocument.additionalKeys).filter { OnlineBackupDocument.includes(it, onlineCredentials) }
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
                    val store = boxStore(spec.name) ?: return@forEach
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
                    val slots = if (onlineCredentials == null) {
                        raw.all.keys.mapNotNull { it.removePrefix("profile.").toIntOrNull() }.sorted()
                    } else if (OnlineBackupDocument.isGlobalKey(spec.name)) listOf(0) else profileIds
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
    suspend fun apply(entries: Map<BackupPart, List<BackupEntry>>, parts: Set<BackupPart>): BackupApplyResult {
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
                    if (write(part, entry, signedIn, restoredProfiles)) written++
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
                try {
                    if (write(BackupPart.SETTINGS, entry.copy(profileId = target), signedIn, restoredProfiles)) written++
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

    internal suspend fun applyOnline(entries: Map<BackupPart, List<BackupEntry>>, current: () -> Unit) {
        if (entries.isEmpty()) throw BackupFormatException("empty restore")
        for (entry in entries[BackupPart.SECRETS].orEmpty().filter { it.store == "debrid_settings" }) {
            checkRealDebridSession(factory.get(checkNotNull(entry.profileId), entry.store).data.first().toBackupValues(), entry.values)
        }
        val online = OnlineWrite(current)
        try {
            for ((part, items) in entries) {
                for (entry in items) {
                    current()
                    if (!write(part, entry, signedIn = true, restoredProfiles = mutableSetOf(), online = online)) {
                        throw BackupFormatException("unsupported restore entry")
                    }
                }
            }
            current()
        } catch (error: Exception) {
            var complete = true
            for (undo in online.undo.asReversed()) {
                if (runCatching { undo() }.isFailure) complete = false
            }
            if (!complete) throw OnlineBackupRollbackFailed()
            when (error) {
                is OnlineBackupCredentialUnavailable, is OnlineBackupDenied, is OnlineBackupExistingSession -> throw error
                else -> throw OnlineBackupRestoreFailed()
            }
        }
    }

    private class OnlineWrite(val current: () -> Unit) {
        val undo = mutableListOf<suspend () -> Unit>()
    }

    private suspend fun write(
        part: BackupPart,
        entry: BackupEntry,
        signedIn: Boolean,
        restoredProfiles: MutableSet<Int>,
        online: OnlineWrite? = null
    ): Boolean {
        val spec = (if (online == null) BackupCatalog.spec(entry.kind, entry.store)
            else OnlineBackupDocument.spec(entry.kind, entry.store)) ?: return false
        when (entry.kind) {
            BackupStoreKind.PROFILE_STORE -> {
                val profileId = entry.profileId ?: return false
                val store = factory.get(profileId, spec.name)
                if (online != null) mergeOnline(store, entry.values, online) else {
                    store.edit { prefs ->
                        prefs.replacePart(spec, part, entry.values)
                        if (part == spec.part) spec.resetKeys.forEach { prefs.remove(stringPreferencesKey(it)) }
                    }
                    if (part != BackupPart.HISTORY && !entry.isCinemaSettings) restoredProfiles += profileId
                }
            }
            BackupStoreKind.BOX_STORE -> {
                val values = if (signedIn && spec.name == "profile_settings") {
                    entry.values - "profiles_json"
                } else entry.values
                if (part == BackupPart.PROFILES && values.isEmpty()) return false
                val store = boxStore(spec.name) ?: return false
                if (online != null) mergeOnline(store, values, online)
                else store.edit { prefs -> prefs.replacePart(spec, part, values) }
            }
            BackupStoreKind.PREFS -> {
                val prefs = context.getSharedPreferences(spec.name, Context.MODE_PRIVATE)
                val editor = prefs.edit()
                if (online == null) {
                    prefs.all.keys.filter { BackupCatalog.partFor(spec, it) == part && it !in entry.values }
                        .forEach(editor::remove)
                } else {
                    online.current()
                    val old = prefs.all.filterKeys { it in entry.values }.mapValues { checkNotNull(BackupValue.of(it.value)) }
                    online.undo += {
                        val rollback = prefs.edit()
                        val now = prefs.all
                        for ((key, value) in entry.values) {
                            val present = BackupValue.of(now[key])
                            if (present == value) rollback.putBackupValue(key, old[key])
                            else check(present == old[key])
                        }
                        check(rollback.commit())
                    }
                }
                entry.values.forEach(editor::putBackupValue)
                if (!editor.commit()) throw IOException("could not save ${spec.name}")
            }
            BackupStoreKind.PROTECTED -> {
                val profileId = entry.profileId ?: return false
                val alias = spec.keyAlias ?: return false
                val protected = ProtectedProfilePreferences(context, spec.name, alias)
                if (online == null) protected.write(profileId, entry.text)
                else {
                    val old = readOnlineCredential(protected, profileId)
                    online.current()
                    online.undo += {
                        val now = readOnlineCredential(protected, profileId)
                        if (now == entry.text) protected.write(profileId, old)
                        else check(now == old)
                    }
                    try {
                        protected.write(profileId, entry.text)
                        check(readOnlineCredential(protected, profileId) == entry.text)
                    } catch (_: Exception) {
                        throw OnlineBackupCredentialUnavailable()
                    }
                }
            }
            BackupStoreKind.FILE -> {
                val profileId = entry.profileId ?: return false
                val file = profileFile(spec, profileId) ?: return false
                val text = entry.text ?: return false
                if (online != null) {
                    val old = if (file.exists()) file.readText() else null
                    online.current()
                    online.undo += {
                        val now = if (file.exists()) file.readText() else null
                        if (now == text) {
                            if (old == null) check(file.delete()) else BackupRestoreChecks.writeWhole(file, old)
                        } else check(now == old)
                    }
                }
                BackupRestoreChecks.writeWhole(file, text)
            }
            BackupStoreKind.SECTION -> return false
        }
        return true
    }

    private suspend fun mergeOnline(store: DataStore<Preferences>, values: Map<String, BackupValue>, online: OnlineWrite) {
        store.edit { prefs ->
            online.current()
            val old = prefs.toBackupValues().filterKeys { it in values }
            checkRealDebridSession(old, values)
            online.undo += {
                store.edit { rollback ->
                    val now = rollback.toBackupValues()
                    for ((key, value) in values) {
                        if (now[key] == value) {
                            val previous = old[key]
                            if (previous == null) rollback.remove(stringPreferencesKey(key))
                            else rollback.putBackupValue(key, previous)
                        } else check(now[key] == old[key])
                    }
                }
            }
            values.forEach(prefs::putBackupValue)
        }
    }

    private fun checkRealDebridSession(before: Map<String, BackupValue>, incoming: Map<String, BackupValue>) {
        val key = "real_debrid_api_key"
        if (key in incoming && OnlineBackupDocument.isRealDebridSession(before[key])) throw OnlineBackupExistingSession()
    }

    private fun readOnlineCredential(protected: ProtectedProfilePreferences, slot: Int): String? =
        try {
            protected.readForBackup(slot)
        } catch (_: Exception) {
            throw OnlineBackupCredentialUnavailable()
        }

    private fun boxStore(name: String): DataStore<Preferences>? = when (name) {
        "profile_settings" -> context.backupProfilesStore()
        "app_onboarding" -> context.backupOnboardingStore()
        "appearance_v2" -> context.backupAppearanceStore()
        "device_ui_preferences_v2" -> context.backupDeviceUiStore()
        "seek_thumbnails" -> context.backupSeekThumbnailStore()
        "torrent_settings" -> context.backupTorrentStore()
        "ui_scale_prefs" -> context.backupUiScaleStore()
        "device_local_player_prefs" -> deviceLocalPlayerPreferences.backupStore
        else -> null
    }

    private fun dataStoreFileExists(fileName: String): Boolean =
        File(File(context.filesDir, "datastore"), "$fileName.preferences_pb").isFile

    private fun profileFile(spec: BackupStoreSpec, profileId: Int): File? =
        spec.filePrefix?.let { File(context.filesDir, "${it}_$profileId.json") }
}

private fun android.content.SharedPreferences.Editor.putBackupValue(key: String, value: BackupValue?) {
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

internal fun Preferences.toBackupValues(): Map<String, BackupValue> =
    asMap().mapNotNull { (key, raw) -> BackupValue.of(raw)?.let { key.name to it } }.toMap()

internal fun MutablePreferences.replacePart(spec: BackupStoreSpec, part: BackupPart, values: Map<String, BackupValue>) {
    asMap().keys.filter { BackupCatalog.partFor(spec, it.name) == part && it.name !in values }.forEach { remove(it) }
    values.forEach { (key, value) ->
        if (BackupCatalog.partFor(spec, key) != part) return@forEach
        putBackupValue(key, value)
    }
}

internal fun MutablePreferences.putBackupValue(key: String, value: BackupValue) {
    when (value) {
        is BackupValue.Text -> this[stringPreferencesKey(key)] = value.value
        is BackupValue.Flag -> this[booleanPreferencesKey(key)] = value.value
        is BackupValue.Whole -> this[intPreferencesKey(key)] = value.value
        is BackupValue.Big -> this[longPreferencesKey(key)] = value.value
        is BackupValue.Real -> this[floatPreferencesKey(key)] = value.value
        is BackupValue.Precise -> this[doublePreferencesKey(key)] = value.value
        is BackupValue.Texts -> this[stringSetPreferencesKey(key)] = value.value
    }
}
