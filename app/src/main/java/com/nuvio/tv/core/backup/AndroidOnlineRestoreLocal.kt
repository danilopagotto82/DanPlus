package com.nuvio.tv.core.backup

import android.content.Context
import android.system.OsConstants
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.player.thumbnail.backupSeekThumbnailStore
import com.nuvio.tv.core.profile.ProfilePreferenceCipher
import com.nuvio.tv.core.profile.ProtectedProfilePreferences
import com.nuvio.tv.core.torrent.backupTorrentStore
import com.nuvio.tv.data.local.AuthSessionNoticeDataStore
import com.nuvio.tv.data.local.DeviceLocalPlayerPreferences
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.backupAppearanceStore
import com.nuvio.tv.data.local.backupDeviceUiStore
import com.nuvio.tv.data.local.backupOnboardingStore
import com.nuvio.tv.data.local.backupProfilesStore
import com.nuvio.tv.data.local.backupUiScaleStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/** Recovery depends only on local stores. It is safe to initialize before auth and sync observers. */
@Singleton
internal class AndroidOnlineRestoreLocal @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val factory: ProfileDataStoreFactory,
    private val device: DeviceLocalPlayerPreferences,
    private val authNotice: AuthSessionNoticeDataStore
) {
    private val file get() = journalFile(context)
    private val cipher = ProfilePreferenceCipher("danplus_online_restore_undo_v1")
    private val journal = OnlineRestoreJournal(::load, ::persist, ::verifyBinding, ::replace)

    suspend fun recover(): Boolean = OnlineRestoreWindow.recover {
        val rolledBack = journal.recover()
        // The record now contains only an authenticated terminal state. Cleanup can be retried next startup.
        if (file.delete()) runCatching { BackupRestoreChecks.syncPath(context.noBackupFilesDir) }
        rolledBack
    }

    suspend fun apply(binding: RestoreBinding, entries: List<BackupEntry>, current: () -> Unit,
                      expectedVisual: List<BackupEntry> = emptyList()) {
        require(entries.all(BackupCatalog::newRestoreAllowed))
        val changes = entries.mapNotNull { incoming ->
            val before = read(incoming)
            if (incoming.kind == BackupStoreKind.PROFILE_STORE && incoming.store == "collections" &&
                "collections_json" in incoming.values) {
                requireCollectionBackupCompatible(before.values["collections_json"], incoming.values["collections_json"])
            }
            expectedVisual.singleOrNull {
                it.kind == incoming.kind && it.store == incoming.store && it.profileId == incoming.profileId
            }?.let { check(before == it) { "Visual settings changed before transfer" } }
            require(incoming.kind != BackupStoreKind.PREFS || incoming.values.values.none { it is BackupValue.Precise })
            val after = when (incoming.kind) {
                BackupStoreKind.PROTECTED -> {
                    try {
                        if (protected(incoming).readForBackup(checkNotNull(incoming.profileId)) == incoming.text) {
                            return@mapNotNull null
                        }
                        val encrypted = ProfilePreferenceCipher(checkNotNull(spec(incoming).keyAlias))
                            .seal(protectedKey(incoming), checkNotNull(incoming.text))
                        incoming.copy(text = encrypted)
                    } catch (_: Exception) {
                        throw OnlineBackupCredentialUnavailable()
                    }
                }
                BackupStoreKind.FILE -> incoming.copy(text = encodeBytes(checkNotNull(incoming.text).toByteArray(Charsets.UTF_8)))
                else -> incoming
            }
            require(before.values.all { (key, old) -> old::class == after.values[key]?.let { it::class } })
            if (before == after) null else RestoreChange(before, after)
        }
        if (changes.isEmpty()) return
        try {
            journal.apply(RestoreRecord.Pending(binding, changes), current)
        } catch (error: Exception) {
            if (!runCatching { load() !is RestoreRecord.Pending }.getOrDefault(false) ||
                error is OnlineBackupRollbackFailed
            ) {
                OnlineRestoreWindow.quarantine()
                throw OnlineBackupRollbackFailed()
            }
            if (error is kotlinx.coroutines.CancellationException) throw error
            if (error is OnlineBackupDenied || error is OnlineBackupExistingSession || error is OnlineBackupTooLarge) throw error
            throw OnlineBackupRestoreFailed()
        }
    }

    private fun load(): RestoreRecord? {
        if (!file.exists()) return null
        check(file.isFile && file.length() in 1..MAX_JOURNAL_BYTES)
        return RestoreRecordCodec.decode(cipher.open(file.name, file.readText()))
    }

    private fun persist(record: RestoreRecord) {
        val encoded = RestoreRecordCodec.encode(record)
        RestoreJournalCapacity.requireFits(encoded.length.toLong())
        val plainBytes = encoded.toByteArray(Charsets.UTF_8).size.toLong()
        RestoreJournalCapacity.requireFits(plainBytes)
        val runtime = Runtime.getRuntime()
        RestoreJournalCapacity.requireWorkingMemory(
            plainBytes, runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        )
        check(RestoreRecordCodec.decode(encoded) == record)
        val sealed = cipher.seal(file.name, encoded).toByteArray(Charsets.UTF_8)
        check(sealed.size.toLong() <= MAX_JOURNAL_BYTES)
        try {
            BackupRestoreChecks.writeWholeBytes(file, sealed)
        } catch (_: Exception) {
            // A failure after the atomic replacement leaves the durability of the new state uncertain.
            throw OnlineBackupRollbackFailed()
        }
    }

    internal suspend fun verifyBinding(binding: RestoreBinding) {
        if (authNotice.localBackupOwner()?.lowercase() != binding.owner ||
            OnlineBackupDocument.profileSlots(context.backupProfilesStore().data.first()[stringPreferencesKey("profiles_json")]) != binding.profiles
        ) throw OnlineBackupDenied()
    }

    private suspend fun read(entry: BackupEntry): BackupEntry {
        val keys = entry.values.keys
        val values = when (entry.kind) {
            BackupStoreKind.PROFILE_STORE, BackupStoreKind.BOX_STORE -> {
                val prefs = dataStore(entry).data.first()
                require(entry.kind != BackupStoreKind.PROFILE_STORE ||
                    BackupCatalog.profileStoreFileName(entry.store, checkNotNull(entry.profileId)) !in factory.corruptedFileNames)
                prefs.asMap().map { (key, value) -> key.name to value }.toMap()
            }
            BackupStoreKind.PREFS -> prefs(entry).all
            BackupStoreKind.PROTECTED -> return entry.copy(text = prefs(entry).getString(protectedKey(entry), null))
            BackupStoreKind.FILE -> return entry.copy(text = targetFile(entry).let { target ->
                if (target.exists()) {
                    check(target.isFile && target.length() <= RestoreJournalCapacity.LEGACY_FILE_BYTES)
                    encodeBytes(target.readBytes())
                } else null
            })
            BackupStoreKind.SECTION -> error("Unsupported restore section")
        }
        return entry.copy(values = selectedValues(values, keys))
    }

    private suspend fun replace(desired: BackupEntry, expected: BackupEntry) {
        val keys = desired.values.keys + expected.values.keys
        val dataDir = File(context.filesDir, "datastore")
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        when (desired.kind) {
            BackupStoreKind.PROFILE_STORE, BackupStoreKind.BOX_STORE -> {
                val store = dataStore(desired)
                val written = store.edit { prefs ->
                    val raw = prefs.asMap().map { (key, value) -> key.name to value }.toMap()
                    val live = selectedValues(raw, keys)
                    if (live != desired.values) {
                        check(live == expected.values)
                        if (desired.store == "debrid_settings" &&
                            OnlineBackupDocument.isRealDebridSession(live["real_debrid_api_key"])) {
                            throw OnlineBackupExistingSession()
                        }
                        val collectionKey = stringPreferencesKey("collections_json")
                        val collectionChange = desired.kind == BackupStoreKind.PROFILE_STORE && desired.store == "collections"
                        val oldCollections = if (collectionChange) prefs[collectionKey] else null
                        for (key in keys) {
                            val value = desired.values[key]
                            if (value == null) prefs.remove(stringPreferencesKey(key))
                            else prefs.putBackupValue(key, value)
                        }
                        if (collectionChange && oldCollections != prefs[collectionKey]) {
                            com.nuvio.tv.data.local.CollectionLocalVersioning.advance(prefs)
                        }
                    }
                }
                check(selectedValues(written.asMap().mapKeys { it.key.name }, keys) == desired.values)
                val name = if (desired.kind == BackupStoreKind.PROFILE_STORE) {
                    BackupCatalog.profileStoreFileName(desired.store, checkNotNull(desired.profileId))
                } else desired.store
                File(dataDir, "$name.preferences_pb").takeIf(File::isFile)?.let(BackupRestoreChecks::syncPath)
                BackupRestoreChecks.syncPath(dataDir)
            }
            BackupStoreKind.PREFS, BackupStoreKind.PROTECTED -> {
                val prefs = prefs(desired)
                synchronized(prefs) {
                    if (desired.kind == BackupStoreKind.PROTECTED) {
                        val key = protectedKey(desired)
                        val live = prefs.getString(key, null)
                        check(live == desired.text || live == expected.text)
                        val editor = prefs.edit()
                        if (desired.text == null) editor.remove(key) else editor.putString(key, desired.text)
                        check(editor.commit())
                        check(prefs.getString(key, null) == desired.text)
                    } else {
                        val live = selectedValues(prefs.all, keys)
                        check(live == desired.values || live == expected.values)
                        val editor = prefs.edit()
                        keys.forEach { editor.putBackupValue(it, desired.values[it]) }
                        check(editor.commit())
                        check(selectedValues(prefs.all, keys) == desired.values)
                    }
                }
                if (prefsDir.exists()) BackupRestoreChecks.syncPath(prefsDir)
            }
            BackupStoreKind.FILE -> {
                val target = targetFile(desired)
                val live = read(desired).text
                check(live == desired.text || live == expected.text)
                if (desired.text != null) {
                    BackupRestoreChecks.writeWholeBytes(target, Base64.decode(desired.text, Base64.NO_WRAP))
                } else {
                    if (target.exists()) check(target.delete())
                    target.parentFile?.takeIf(File::isDirectory)?.let(BackupRestoreChecks::syncPath)
                }
                check(read(desired).text == desired.text)
            }
            BackupStoreKind.SECTION -> error("Unsupported restore section")
        }
    }

    private fun prefs(entry: BackupEntry) = context.getSharedPreferences(spec(entry).name, Context.MODE_PRIVATE)

    private fun protected(entry: BackupEntry) = spec(entry).let {
        ProtectedProfilePreferences(context, it.name, checkNotNull(it.keyAlias))
    }

    private fun protectedKey(entry: BackupEntry): String {
        check(BackupCatalog.validProtectedSlot(spec(entry), entry.profileId))
        return "profile.${entry.profileId}"
    }

    private fun dataStore(entry: BackupEntry): DataStore<Preferences> = when (entry.kind) {
        BackupStoreKind.PROFILE_STORE -> factory.get(checkNotNull(entry.profileId), spec(entry).name)
        BackupStoreKind.BOX_STORE -> checkNotNull(boxStore(spec(entry).name))
        else -> error("Unsupported restore store")
    }

    internal fun boxStore(name: String): DataStore<Preferences>? = when (name) {
        "profile_settings" -> context.backupProfilesStore()
        "app_onboarding" -> context.backupOnboardingStore()
        "appearance_v2" -> context.backupAppearanceStore()
        "device_ui_preferences_v2" -> context.backupDeviceUiStore()
        "seek_thumbnails" -> context.backupSeekThumbnailStore()
        "torrent_settings" -> context.backupTorrentStore()
        "ui_scale_prefs" -> context.backupUiScaleStore()
        "device_local_player_prefs" -> device.backupStore
        else -> null
    }

    private fun targetFile(entry: BackupEntry) =
        File(context.filesDir, "${checkNotNull(spec(entry).filePrefix)}_${checkNotNull(entry.profileId)}.json")

    private fun spec(entry: BackupEntry) = checkNotNull(BackupCatalog.spec(entry.kind, entry.store))

    private fun encodeBytes(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun selectedValues(raw: Map<String, Any?>, keys: Set<String>): Map<String, BackupValue> =
        raw.filterKeys { it in keys }.mapValues { checkNotNull(BackupValue.of(it.value)) }

    companion object {
        private const val MAX_JOURNAL_BYTES = RestoreJournalCapacity.MAX_SEALED_BYTES
        fun journalFile(context: Context) = File(context.noBackupFilesDir, "online-restore-v1")
    }
}
