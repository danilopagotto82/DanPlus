package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CollectionSyncSnapshotTest {
    private val key = stringPreferencesKey("collections_json")
    private val old = """[{"id":"c","title":"Before","folders":[{"id":"f","title":"Folder","sources":[]}]}]"""
    private val remote = """[{"id":"c","title":"After","future":7,"folders":[{"id":"f","title":"Folder","sources":[]}]}]"""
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
    }
    private val factory = mockk<ProfileDataStoreFactory> {
        every { get(1, "collections") } returns one
        every { get(2, "collections") } returns two
    }
    private val store = CollectionsDataStore(mockk<Context>(relaxed = true), factory, manager)
    private suspend fun seed(json: String = old) { one.updateData { it.toMutablePreferences().apply { this[key] = json } } }
    private suspend fun apply(expected: String? = old, json: String = remote) =
        store.applyRemoteSnapshot(1, 0L, expected, json)

    @Test fun validRemotePreservesRawFieldsAndIdenticalSnapshotIsNoOp() = runTest {
        seed()
        assertTrue(apply())
        assertEquals(remote, one.data.value[key])
        assertFalse(apply(remote, remote))
        assertEquals(emptyPreferences(), two.data.value)
    }

    @Test fun localEditDuringPullCannotBeLost() = runTest {
        seed(remote)
        assertTrue(runCatching { apply() }.isFailure)
        assertEquals(remote, one.data.value[key])
    }

    @Test fun profileChangeInsideEditCannotWriteEitherProfile() = runTest {
        seed()
        one.beforeEdit = { active.value = 2; revision.value = 1 }
        assertTrue(runCatching { apply() }.isFailure)
        assertEquals(old, one.data.value[key])
        assertEquals(emptyPreferences(), two.data.value)
    }

    @Test fun sameProfileReselectionAndReadinessAreChecked() = runTest {
        seed()
        revision.value = 1
        assertTrue(runCatching { apply() }.isFailure)
        revision.value = 0
        ready.value = false
        assertTrue(runCatching { apply() }.isFailure)
        assertEquals(old, one.data.value[key])
    }

    @Test fun malformedAmbiguousAndUnknownSourceSnapshotsAreRejected() = runTest {
        seed()
        val unknownSource = """[{"id":"c","title":"C","folders":[{"id":"f","title":"F","sources":[{"provider":"tmdb","tmdbSourceType":"NOT_A_TYPE"}]}]}]"""
        for (invalid in listOf("{", "{}", "[null]", "[$old]", old.replace("\"f\"", "\"\""), old.dropLast(1) + "," + old.drop(1), unknownSource)) {
            assertTrue(runCatching { apply(json = invalid) }.isFailure)
            assertEquals(old, one.data.value[key])
        }
    }

    @Test fun emptyRemoteDoesNotEraseNonemptyLocal() = runTest {
        seed()
        assertFalse(apply(json = "[]"))
        assertEquals(old, one.data.value[key])
    }

    @Test fun legacyEditorCannotEraseLaterPersonalData() = runTest {
        seed()
        val stale = store.importFromJson(old).map { it.copy(title = "Edited") }
        val later = remote.replace("\"sources\":[]", "\"sources\":[],\"watchedFilter\":\"ALL\"")
        seed(later)
        store.setCollections(stale)
        val result = com.google.gson.JsonParser.parseString(one.data.value[key]).asJsonArray[0].asJsonObject
        assertEquals("Edited", result.get("title").asString)
        assertEquals(7, result.get("future").asInt)
        assertEquals("ALL", result.getAsJsonArray("folders")[0].asJsonObject.get("watchedFilter").asString)
    }

    @Test fun legacyWriteAbortsOnOwnerChangeInsideEdit() = runTest {
        seed()
        val proposed = store.importFromJson(remote)
        one.beforeEdit = { active.value = 2; revision.value = 1 }
        assertTrue(runCatching { store.setCollections(proposed) }.isFailure)
        assertEquals(old, one.data.value[key])
        assertEquals(emptyPreferences(), two.data.value)
    }

    @Test fun explicitEmptyPersonalContainersAreLegacyCompatibleButTypedValuesAreNot() = runTest {
        seed()
        val empty = remote.replace("\"sources\":[]",
            "\"sources\":[],\"manualTitles\":[],\"excludedAutomaticTitles\":[],\"sourceWatchedFilters\":{}")
        assertTrue(store.legacySyncAllowed(empty))
        assertTrue(apply(json = empty))
        assertEquals(empty, one.data.value[key])
        for (field in listOf("\"manualTitles\":[null]", "\"manualTitles\":{}", "\"sourceWatchedFilters\":[]",
            "\"excludedAutomaticTitles\":[{}]", "\"watchedFilter\":\"ALL\"", "\"loadedTitleOrder\":\"MANUAL\"", "\"scoutThemeId\":\"\"")) {
            val blocked = remote.replace("\"sources\":[]", "\"sources\":[]," + field)
            assertFalse(store.legacySyncAllowed(blocked))
            assertTrue(runCatching { apply(empty, blocked) }.isFailure)
            assertEquals(empty, one.data.value[key])
        }
    }

    @Test fun personalFieldsBlockLegacySyncInBothDirections() = runTest {
        val personal = old.replace("\"sources\":[]", "\"sources\":[],\"watchedFilter\":\"ALL\"")
        seed(personal)
        assertFalse(store.legacySyncAllowed(personal))
        assertTrue(runCatching { apply(personal) }.isFailure)
        assertEquals(personal, one.data.value[key])
        seed()
        assertTrue(runCatching { apply(json = personal) }.isFailure)
        assertEquals(old, one.data.value[key])
    }
}
