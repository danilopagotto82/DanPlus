package com.nuvio.tv.core.backup

import com.nuvio.tv.data.local.CINEMA_SETTINGS_STORE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DriveRecoveryLocalStateTest {
    private val namespace = recoveryDigest("fixture-scope")
    private val before = mapOf("stable-a" to DriveRecoveryProfile("Test", DriveRecoverySnapshots.storeKeys.mapValues { (store) ->
        if (store == CINEMA_SETTINGS_STORE) mapOf("quality" to BackupValue.Text("HD")) else emptyMap()
    }))
    private val undo = DriveRecoveryUndo(DriveRecoveryLocalScope(namespace, before.keys), before)
    private val applied = DriveRecoveryApplied(namespace, recoveryDigest("revision"), recoveryDigest("image"))

    @Test
    fun rollbackImageAndSlotBindingPersistWithPreviousCheckpoint() {
        val state = DriveRecoveryLocalState(applied, DriveRecoveryPrepared(undo, mapOf("stable-a" to 5)))
        assertEquals(state, DriveRecoveryLocalState.decode(state.encode()))
        assertEquals(DriveRecoveryLocalState(applied), DriveRecoveryLocalState.decode(DriveRecoveryLocalState(applied).encode()))
    }

    @Test
    fun rejectsMissingCoverageUnknownStateAndMovedSlotTypes() {
        val text = DriveRecoveryLocalState(applied, DriveRecoveryPrepared(undo, mapOf("stable-a" to 5))).encode()
        for (corrupted in listOf(
            text.replace("\"stable-a\":5", "\"stable-a\":\"5\""),
            text.replace("\"stable-a\":5", "\"other\":5"),
            text.replace(CINEMA_SETTINGS_STORE, "other_store"),
            text.replace("\"version\":1", "\"version\":2"),
            text.replace("\"quality\"", "\"remux_enabled\"")
        )) {
            assertThrows(IllegalStateException::class.java) { DriveRecoveryLocalState.decode(corrupted) }
        }
    }
}
