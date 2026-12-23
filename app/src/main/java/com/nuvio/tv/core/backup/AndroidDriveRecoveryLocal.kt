package com.nuvio.tv.core.backup

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nuvio.tv.core.profile.ProfilePreferenceCipher
import com.nuvio.tv.data.local.ProfileDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Integration must supply the maintenance lease held against profile, settings and history writers. */
internal interface DriveRecoveryMaintenance {
    suspend fun <T> exclusive(action: suspend () -> T): T
}

private val Context.driveRecoveryState by preferencesDataStore(name = "drive_recovery_local_v1")
private val stateKey = stringPreferencesKey("state")

/** Scoped Android LAB adapters. The production app has no maintenance lease provider. */
internal class AndroidDriveRecoveryLocal(
    context: Context,
    private val profiles: ProfileDataStore,
    private val factory: ProfileDataStoreFactory,
    private val maintenance: DriveRecoveryMaintenance
) : DriveRecoveryTarget, DriveRecoverySource {
    private val state = context.applicationContext.driveRecoveryState
    private val cipher = ProfilePreferenceCipher("danplus_drive_recovery_local_v1")

    override suspend fun capture(profiles: Set<String>, stores: Set<String>): DriveRecoveryImage = exclusive {
        check(stores == DriveRecoverySnapshots.storeKeys.keys && pending() == null)
        read(DriveRecoveryLocalScope("", profiles))
    }

    override suspend fun <T> exclusive(action: suspend DriveRecoveryTransaction.() -> T): T =
        withContext(Dispatchers.IO) { maintenance.exclusive { action(Transaction()) } }

    private suspend fun load(): DriveRecoveryLocalState {
        val sealed = state.data.first()[stateKey] ?: return DriveRecoveryLocalState()
        return DriveRecoveryLocalState.decode(cipher.open(stateKey.name, sealed))
    }

    private suspend fun update(transform: (DriveRecoveryLocalState) -> DriveRecoveryLocalState) {
        state.edit { prefs ->
            val current = prefs[stateKey]?.let { DriveRecoveryLocalState.decode(cipher.open(stateKey.name, it)) }
                ?: DriveRecoveryLocalState()
            val next = transform(current).encode()
            DriveRecoveryLocalState.decode(next)
            prefs[stateKey] = cipher.seal(stateKey.name, next)
        }
    }

    private suspend fun mapped(ids: Set<String>) = profiles.recoveryProfiles()
        .filter { it.serverProfileId in ids }
        .let { matches ->
            val byId = matches.associateBy { checkNotNull(it.serverProfileId) }
            check(matches.size == ids.size && byId.keys == ids)
            byId
        }

    private inner class Transaction : DriveRecoveryTransaction {
        private var preparedForWrites: DriveRecoveryPrepared? = null

        override suspend fun read(scope: DriveRecoveryLocalScope): DriveRecoveryImage =
            mapped(scope.profiles).mapValues { (_, profile) ->
                val stores = DriveRecoverySnapshots.storeKeys.mapValues { (store, keys) ->
                    val data = factory.get(profile.id, store).data.first()
                    check(BackupCatalog.profileStoreFileName(store, profile.id) !in factory.corruptedFileNames)
                    data.asMap().filterKeys { it.name in keys }.map { (key, value) ->
                        key.name to checkNotNull(BackupValue.of(value))
                    }.toMap()
                }
                DriveRecoveryProfile(profile.name, stores)
            }

        override fun acceptsInitial(before: DriveRecoveryImage, incoming: DriveRecoveryImage): Boolean =
            before.keys == incoming.keys && before.all { (id, profile) ->
                profile.name == incoming.getValue(id).name && profile.stores.values.all { it.isEmpty() }
            }

        override suspend fun applied() = load().applied

        override suspend fun pending(): DriveRecoveryUndo? {
            val prepared = load().prepared
            if (prepared != null) check(slots(prepared.undo.scope) == prepared.slots)
            preparedForWrites = prepared
            return prepared?.undo
        }

        override suspend fun prepare(undo: DriveRecoveryUndo) {
            val prepared = DriveRecoveryPrepared(undo, slots(undo.scope))
            update { current ->
                check(current.prepared == null)
                current.copy(prepared = prepared)
            }
            preparedForWrites = prepared
        }

        override suspend fun writeProfile(scope: DriveRecoveryLocalScope, profile: String, name: String?) {
            profiles.renameRecoveryProfile(writableSlot(scope, profile), profile, checkNotNull(name))
        }

        override suspend fun writeStore(
            scope: DriveRecoveryLocalScope,
            profile: String,
            store: String,
            values: Map<String, BackupValue>?
        ) {
            val keys = DriveRecoverySnapshots.storeKeys.getValue(store)
            val incoming = checkNotNull(values)
            require(incoming.keys.all { it in keys })
            factory.get(writableSlot(scope, profile), store).edit { prefs ->
                prefs.asMap().keys.filter { it.name in keys && it.name !in incoming }.forEach { prefs.remove(it) }
                incoming.forEach { (key, value) -> prefs.putBackupValue(key, value) }
            }
        }

        override suspend fun commit(applied: DriveRecoveryApplied) {
            update { current ->
                check(current.prepared?.undo?.scope?.namespace == applied.namespace)
                DriveRecoveryLocalState(applied)
            }
            preparedForWrites = null
        }

        override suspend fun clearPending() {
            update { it.copy(prepared = null) }
            preparedForWrites = null
        }

        private suspend fun slots(scope: DriveRecoveryLocalScope) = mapped(scope.profiles).mapValues { (_, profile) -> profile.id }

        private suspend fun writableSlot(scope: DriveRecoveryLocalScope, profile: String): Int {
            val prepared = checkNotNull(preparedForWrites)
            check(prepared.undo.scope == scope && slots(scope) == prepared.slots)
            return prepared.slots.getValue(profile)
        }
    }
}
