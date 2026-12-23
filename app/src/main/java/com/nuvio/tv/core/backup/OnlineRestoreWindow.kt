package com.nuvio.tv.core.backup

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Serializes the participating local writers with restore and startup recovery. */
internal object OnlineRestoreWindow {
    private val mutex = Mutex()
    private val synchronousLock = Any()
    @Volatile var protecting = false
        private set
    @Volatile var quarantined = false
        private set

    suspend fun <T> edit(action: suspend () -> T): T {
        if (currentCoroutineContext()[Lease]?.active == true) return action()
        return mutex.withLock {
            if (quarantined) throw OnlineBackupRollbackFailed()
            val lease = Lease()
            try {
                withContext(lease) { action() }
            } finally {
                lease.active = false
            }
        }
    }

    suspend fun <T> exclusive(action: suspend () -> T): T = edit {
        synchronized(synchronousLock) { protecting = true }
        try {
            action()
        } finally {
            synchronized(synchronousLock) { protecting = false }
        }
    }

    fun <T> writeSynchronously(action: () -> T): T = synchronized(synchronousLock) {
        if (quarantined) throw OnlineBackupRollbackFailed()
        if (protecting) throw OnlineBackupChanged()
        action()
    }

    suspend fun <T> recover(action: suspend () -> T): T = exclusive {
        try {
            action()
        } catch (_: Exception) {
            quarantine()
            throw OnlineBackupRollbackFailed()
        }
    }

    fun quarantine() { quarantined = true }

    private class Lease : AbstractCoroutineContextElement(Key) {
        @Volatile var active = true
        companion object Key : CoroutineContext.Key<Lease>
    }
}

internal suspend fun DataStore<Preferences>.editWithRestore(transform: suspend (MutablePreferences) -> Unit): Preferences =
    OnlineRestoreWindow.edit { edit(transform) }

internal fun restoreAwareCorruptionFallback(error: Exception): Preferences {
    if (OnlineRestoreWindow.protecting) throw error
    return emptyPreferences()
}
