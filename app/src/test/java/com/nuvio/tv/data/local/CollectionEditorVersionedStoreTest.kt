package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.backup.CollectionVersionedRestore
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.UserProfile
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CollectionEditorVersionedStoreTest {
    private val key = stringPreferencesKey("collections_json")
    private val before = """[{"id":"c","title":"Before","folders":[{"id":"f","title":"Folder","sources":[]}]}]"""
    private val after = before.replace("Before", "Restored")
    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(emptyPreferences())
        var beforeEdit: (() -> Unit)? = null
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            beforeEdit?.invoke()
            return transform(data.value).also { data.value = it }
        }
    }
    private val one = MemoryStore()
    private val two = MemoryStore()
    private val active = MutableStateFlow(1)
    private val revision = MutableStateFlow(0L)
    private val ready = MutableStateFlow(true)
    private val manager = mockk<ProfileManager> {
        every { activeProfileId } returns active
        every { activeProfileReady } returns ready
        every { profileSelectionRevision } returns revision
        every { activeProfile } answers { UserProfile(active.value, "Test", "#000000", serverProfileId = "owner-${active.value}") }
    }
    private val factory = mockk<ProfileDataStoreFactory> {
        every { get(1, "collections") } returns one
        every { get(2, "collections") } returns two
    }
    private val store = CollectionsDataStore(mockk<Context>(relaxed = true), factory, manager)
    private suspend fun seed() { one.updateData { it.toMutablePreferences().apply { this[key] = before } } }
    private fun owner() = requireNotNull(store.captureCollectionOwner())
    private suspend fun proposal(owner: CollectionOwner): CollectionVersionedRestore.Proposal {
        val base = store.versionedCollectionSnapshot(owner)
        val incoming = CollectionVersionedRestore.Snapshot.capture(requireNotNull(owner.stableId), base.revision + 1, after)
        return requireNotNull(CollectionVersionedRestore.Proposal.prepare(1, base, incoming))
    }

    @Test fun editorSavesOnlyAgainstExactOpeningSnapshot() = runTest {
        seed()
        val session = store.openEditor(owner())
        val edited = session.collections.single().copy(title = "Edited")
        assertTrue(store.saveEditor(session, edited, false))
        assertEquals("Edited", store.getCurrentCollections().single().title)
        val saved = one.data.value
        assertTrue(runCatching { store.saveEditor(session, edited.copy(title = "Stale"), false) }.isFailure)
        assertEquals(saved, one.data.value)
    }

    @Test fun profileReselectionAndChangeRejectStaleEditor() = runTest {
        seed()
        val session = store.openEditor(owner())
        val edited = session.collections.single().copy(title = "Edited")
        active.value = 2
        revision.value++
        assertTrue(runCatching { store.saveEditor(session, edited, false) }.isFailure)
        active.value = 1
        revision.value++
        assertTrue(runCatching { store.saveEditor(session, edited, false) }.isFailure)
        assertEquals(before, one.data.value[key])
        assertEquals(emptyPreferences(), two.data.value)
    }

    @Test fun ownerChangeInsideTransactionAborts() = runTest {
        seed()
        val session = store.openEditor(owner())
        one.beforeEdit = { ready.value = false }
        assertTrue(runCatching { store.saveEditor(session, session.collections.single().copy(title = "Edited"), false) }.isFailure)
        assertEquals(before, one.data.value[key])
    }

    @Test fun restoreRejectsBaseThatCannotBeRolledBack() = runTest {
        val damaged = """[{"id":"c","folders":[{"id":"f","title":"Folder","sources":[]}]}]"""
        one.updateData { it.toMutablePreferences().apply { this[key] = damaged } }
        val owner = owner()
        val proposed = proposal(owner)
        assertTrue(runCatching { store.applyVersionedCollectionRestore(owner, proposed, true) }.isFailure)
        assertEquals(damaged, one.data.value[key])
        assertEquals(0L, CollectionLocalVersioning.revision(one.data.value))
        assertNull(one.data.value[CollectionLocalVersioning.undoToken])
    }

    @Test fun versionedRestoreAndOneTimeRollbackAreAtomic() = runTest {
        seed()
        val owner = owner()
        val proposal = proposal(owner)
        assertNull(store.applyVersionedCollectionRestore(owner, proposal, false))
        val receipt = requireNotNull(store.applyVersionedCollectionRestore(owner, proposal, true))
        assertEquals(after, one.data.value[key])
        assertEquals(1L, CollectionLocalVersioning.revision(one.data.value))
        assertFalse(store.rollbackVersionedCollectionRestore(owner, receipt, false))
        assertFalse(store.rollbackVersionedCollectionRestore(owner, "wrong", true))
        assertTrue(store.rollbackVersionedCollectionRestore(owner, receipt, true))
        assertEquals(before, one.data.value[key])
        assertEquals(2L, CollectionLocalVersioning.revision(one.data.value))
        assertFalse(store.rollbackVersionedCollectionRestore(owner, receipt, true))
        assertNull(store.applyVersionedCollectionRestore(owner, proposal, true))
    }

    @Test fun laterEditInvalidatesRestoreAndRollback() = runTest {
        seed()
        val owner = owner()
        val proposal = proposal(owner)
        val receipt = requireNotNull(store.applyVersionedCollectionRestore(owner, proposal, true))
        store.setCollections(store.getCurrentCollections().map { it.copy(title = "Newer") })
        assertFalse(store.rollbackVersionedCollectionRestore(owner, receipt, true))
        assertEquals("Newer", store.getCurrentCollections().single().title)
        assertNull(store.applyVersionedCollectionRestore(owner, proposal, true))
    }

    @Test fun managedImportAndReorderUseExactSnapshot() = runTest {
        seed()
        val first = store.openEditor(owner())
        val incoming = """[{"id":"b","title":"B","future":9,"folders":[{"id":"g","title":"G","sources":[]}]}]"""
        assertTrue(store.importManagedCollections(first, incoming))
        assertTrue(runCatching { store.deleteManagedCollection(first, "c") }.isFailure)
        val second = store.openEditor(owner())
        assertTrue(store.moveManagedCollection(second, "b", "c", -1))
        val third = store.openEditor(owner())
        val exported = store.exportSession(third)
        assertEquals("b", com.google.gson.JsonParser.parseString(exported).asJsonArray[0].asJsonObject.get("id").asString)
        assertTrue(exported.contains("\"future\":9"))
        assertFalse(store.importManagedCollections(third, incoming))
        assertTrue(runCatching { store.importManagedCollections(third, incoming.replace("\"B\"", "\"Changed\"")) }.isFailure)
        assertTrue(store.deleteManagedCollection(third, "b"))
        assertEquals("c", store.getCurrentCollections().single().id)
    }

    @Test fun cancelledImportCannotCommitAfterWaitingForTransaction() = runTest {
        seed()
        val captured = store.openEditor(owner())
        var valid = true
        one.beforeEdit = { valid = false }
        val incoming = """[{"id":"b","title":"B","folders":[{"id":"g","title":"G","sources":[]}]}]"""
        assertTrue(runCatching { store.importManagedCollections(captured, incoming) { valid } }.isFailure)
        assertEquals(before, one.data.value[key])
    }

    @Test fun managementCannotFollowProfileSwitchDuringWrite() = runTest {
        seed()
        val captured = store.openEditor(owner())
        one.beforeEdit = { active.value = 2; revision.value++ }
        assertTrue(runCatching { store.deleteManagedCollection(captured, "c") }.isFailure)
        assertEquals(before, one.data.value[key])
        assertEquals(emptyPreferences(), two.data.value)
    }

    @Test fun restoreCannotFollowOwnerChange() = runTest {
        seed()
        val owner = owner()
        val proposal = proposal(owner)
        one.beforeEdit = { active.value = 2; revision.value++ }
        assertTrue(runCatching { store.applyVersionedCollectionRestore(owner, proposal, true) }.isFailure)
        assertEquals(before, one.data.value[key])
        assertEquals(emptyPreferences(), two.data.value)
    }
}
