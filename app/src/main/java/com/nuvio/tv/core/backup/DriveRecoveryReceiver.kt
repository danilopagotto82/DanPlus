package com.nuvio.tv.core.backup

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal data class DriveRecoveryLocalScope(val namespace: String, val profiles: Set<String>)
internal data class DriveRecoveryApplied(val namespace: String, val revision: String, val fingerprint: String)
internal data class DriveRecoveryUndo(val scope: DriveRecoveryLocalScope, val before: DriveRecoveryImage)
internal data class DriveRecoveryPreview(val createdAtMs: Long, val publisherDevice: String, val profileNames: List<String>)

/** All local writers must share this fence. Startup must recover pending work before enabling any writer. */
internal interface DriveRecoveryTarget {
    suspend fun <T> exclusive(action: suspend DriveRecoveryTransaction.() -> T): T
}

/** Only scoped, portable records participate. Checkpoint publication and journal removal are one durable commit. */
internal interface DriveRecoveryTransaction {
    suspend fun read(scope: DriveRecoveryLocalScope): DriveRecoveryImage
    suspend fun applied(): DriveRecoveryApplied?
    suspend fun pending(): DriveRecoveryUndo?
    suspend fun prepare(undo: DriveRecoveryUndo)
    suspend fun writeProfile(scope: DriveRecoveryLocalScope, profile: String, name: String?)
    suspend fun writeStore(scope: DriveRecoveryLocalScope, profile: String, store: String, values: Map<String, BackupValue>?)
    suspend fun commit(applied: DriveRecoveryApplied)
    suspend fun clearPending()

    // Android can provision stable profile shells before any portable data exists.
    fun acceptsInitial(before: DriveRecoveryImage, incoming: DriveRecoveryImage): Boolean = before.isEmpty()
}

internal enum class DriveRecoveryResult { APPLIED, ALREADY_APPLIED, NO_SNAPSHOT }
internal class DriveRecoveryConflict(message: String) : IllegalStateException(message)

internal class DriveRecoveryReceiver(
    private val access: DriveRecoveryAccess,
    private val transport: DriveRecoveryReader,
    private val target: DriveRecoveryTarget
) {
    suspend fun discover(): String? = transport.head(access.authorize(DriveRecoveryRole.RECEIVER))

    suspend fun preview(revision: String, pin: String): DriveRecoveryPreview {
        val consent = access.authorize(DriveRecoveryRole.RECEIVER)
        val snapshot = readSnapshot(consent, revision, pin)
        check(access.authorize(DriveRecoveryRole.RECEIVER) == consent)
        return DriveRecoveryPreview(snapshot.createdAtMs, snapshot.publisherDevice, snapshot.image.values.map { it.name })
    }

    suspend fun restoreInitial(confirmedRevision: String, pin: String): DriveRecoveryResult {
        val consent = access.authorize(DriveRecoveryRole.RECEIVER)
        return restore(consent, confirmedRevision, pin, initial = true)
    }

    suspend fun receiveLatest(pin: String): DriveRecoveryResult {
        val consent = access.authorize(DriveRecoveryRole.RECEIVER)
        val revision = transport.head(consent) ?: return DriveRecoveryResult.NO_SNAPSHOT
        return restore(consent, revision, pin, initial = false)
    }

    /** Undo is local and can be replayed before sign-in. It never consults Drive. */
    suspend fun recoverInterrupted(): Boolean = recoverInterruptedDriveRestore(target)

    private suspend fun restore(
        consent: DriveRecoveryConsent,
        revision: String,
        pin: String,
        initial: Boolean
    ): DriveRecoveryResult {
        val snapshot = readSnapshot(consent, revision, pin)
        val scope = DriveRecoveryLocalScope(consent.namespace, consent.profiles)
        return target.exclusive {
            check(access.authorize(DriveRecoveryRole.RECEIVER) == consent)
            if (transport.head(consent) != revision) throw DriveRecoveryConflict("Backup head has changed")
            if (pending() != null) throw DriveRecoveryConflict("Interrupted restore requires recovery")
            val previous = applied()
            if (previous != null && previous.namespace != scope.namespace) throw DriveRecoveryConflict("Recovery scope has changed")
            if (previous?.revision == revision) return@exclusive DriveRecoveryResult.ALREADY_APPLIED
            val before = read(scope)
            when {
                previous == null && (!initial || !acceptsInitial(before, snapshot.image)) ->
                    throw DriveRecoveryConflict("Initial restore requires confirmation and an empty destination")
                previous != null && (initial || previous.revision != snapshot.parent || previous.fingerprint != fingerprint(before)) ->
                    throw DriveRecoveryConflict("Revision ancestry or portable local data has changed")
            }

            val undo = DriveRecoveryUndo(scope, before)
            withContext(NonCancellable) {
                prepare(undo)
                try {
                    applyChanges(scope, before, snapshot.image)
                    check(read(scope) == snapshot.image)
                    check(access.authorize(DriveRecoveryRole.RECEIVER) == consent)
                    if (transport.head(consent) != revision) throw DriveRecoveryConflict("Backup head has changed")
                    commit(DriveRecoveryApplied(scope.namespace, revision, fingerprint(snapshot.image)))
                } catch (failure: Exception) {
                    try {
                        if (pending() == undo) rollback(undo)
                    } catch (rollbackFailure: Exception) {
                        failure.addSuppressed(rollbackFailure)
                    }
                    throw failure
                }
            }
            DriveRecoveryResult.APPLIED
        }
    }

    private suspend fun readSnapshot(consent: DriveRecoveryConsent, revision: String, pin: String): DriveRecoverySnapshot {
        require(recoveryRevisionId.matches(revision))
        return DriveRecoverySnapshots.open(transport.read(consent, revision), revision, consent, pin)
    }

    private fun fingerprint(image: DriveRecoveryImage): String = recoveryDigest(DriveRecoverySnapshots.encodeImage(image).toString())
}

internal suspend fun recoverInterruptedDriveRestore(target: DriveRecoveryTarget): Boolean = target.exclusive {
    val undo = pending() ?: return@exclusive false
    withContext(NonCancellable) { rollback(undo) }
    true
}

private suspend fun DriveRecoveryTransaction.rollback(undo: DriveRecoveryUndo) {
    applyChanges(undo.scope, read(undo.scope), undo.before)
    check(read(undo.scope) == undo.before)
    clearPending()
}

private suspend fun DriveRecoveryTransaction.applyChanges(
    scope: DriveRecoveryLocalScope,
    before: DriveRecoveryImage,
    after: DriveRecoveryImage
) {
    check((before.keys + after.keys).all { it in scope.profiles })
    for (id in (before.keys + after.keys).sorted()) {
        val old = before[id]
        val updated = after[id]
        if (old?.name != updated?.name) writeProfile(scope, id, updated?.name)
        if (updated != null) {
            for (store in (old?.stores.orEmpty().keys + updated.stores.keys).sorted()) {
                val values = updated.stores[store]
                if (old?.stores?.get(store) != values) writeStore(scope, id, store, values)
            }
        }
    }
}
