package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.JsonParser
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.TmdbIdStore
import com.nuvio.tv.domain.model.*
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CollectionPersonalMutationTest {
    private val key = stringPreferencesKey("collections_json")
    private val original = """[{"id":"c","title":"C","future":7,"folders":[{"id":"f","title":"F","future":true,"sources":[{"provider":"addon","addonId":"a","type":"movie","catalogId":"popular"}]},{"id":"other","title":"Other","future":9}]}]"""
    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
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
        every { activeProfile } returns mockk {
            every { id } returns 1
            every { serverProfileId } returns "stable"
        }
    }
    private val factory = mockk<ProfileDataStoreFactory> {
        every { get(1, "collections") } returns one
        every { get(2, "collections") } returns two
    }
    private val ids = mockk<TmdbIdStore> { every { load() } returns mapOf("7:movie" to "tt1234567") }
    private val store = CollectionsDataStore(mockk<Context>(relaxed = true), factory, manager, ids)
    private val movie = requireNotNull(CollectionTitleRef.create("tmdb", "movie", "7"))
    private val imdb = requireNotNull(CollectionTitleRef.create("imdb", "movie", "tt1234567"))
    private suspend fun seed() { one.updateData { it.toMutablePreferences().apply { this[key] = original } } }
    private fun json() = requireNotNull(one.data.value[key])
    private suspend fun edit(op: CollectionPersonalEdit, folder: String? = "f") =
        store.editPersonalTitles(1, 0L, "c", folder, op)

    @Test fun listFilterChecksOwnerSourceAndExpectedValueAndSurvivesLegacyEdits() = runTest {
        seed()
        val owner = requireNotNull(store.captureCollectionOwner())
        val source = store.sourceIdentity(AddonCatalogCollectionSource("a", "movie", "popular"))
        val filter = CollectionWatchedFilter.WATCHED
        val edit = CollectionPersonalEdit.SetWatchedFilter(owner, source, null, filter)
        assertTrue(this@CollectionPersonalMutationTest.edit(edit))
        val changed = json()
        assertTrue(changed.contains("\"future\":true"))
        assertEquals(mapOf(source to filter), store.importFromJson(changed).single().folders.first().sourceWatchedFilters)
        assertTrue(runCatching {
            this@CollectionPersonalMutationTest.edit(edit.copy(filter = CollectionWatchedFilter.ALL))
        }.isFailure)
        assertTrue(runCatching {
            this@CollectionPersonalMutationTest.edit(edit.copy(source = CollectionSourceIdentity("missing")))
        }.isFailure)
        val current = store.importFromJson(changed)
        val legacyEdit = current.map { c -> c.copy(title = "Renamed", folders = c.folders.map {
            it.copy(sourceWatchedFilters = emptyMap())
        }) }
        val merged = CollectionLegacyMutation.merge(changed, store.exportToJson(current), store.exportToJson(legacyEdit))
        assertEquals(mapOf(source to filter), store.importFromJson(merged).single().folders.first().sourceWatchedFilters)
        assertEquals(changed, json())
        revision.value = 1
        assertTrue(runCatching { this@CollectionPersonalMutationTest.edit(edit.copy(expected = filter, filter = null)) }.isFailure)
        assertEquals(changed, json())
        revision.value = 0
        assertTrue(this@CollectionPersonalMutationTest.edit(edit.copy(expected = filter, filter = null)))
        assertFalse(json().contains("sourceWatchedFilters"))
    }

    @Test fun pickerRejectsRevocationStaleSnapshotAndReusedSlot() = runTest {
        seed()
        val session = store.openEditor(requireNotNull(store.captureCollectionOwner()))
        val add = CollectionPersonalEdit.Add(movie, 10)
        var checks = 0
        assertTrue(runCatching {
            store.editPersonalTitles(1, 0L, "c", "f", add, session) { ++checks < 4 }
        }.isFailure)
        assertEquals(original, json())
        assertTrue(edit(add))
        val after = json()
        val remove = CollectionPersonalEdit.Remove(imdb)
        assertTrue(runCatching { store.editPersonalTitles(1, 0L, "c", "f", remove, session) }.isFailure)
        val fresh = store.openEditor(session.owner)
        every { manager.activeProfile } returns mockk {
            every { id } returns 1
            every { serverProfileId } returns "replacement"
        }
        assertTrue(runCatching { store.editPersonalTitles(1, 0L, "c", "f", remove, fresh) }.isFailure)
        assertEquals(after, json())
    }

    @Test fun addRemoveDeduplicateAndKeepOtherFields() = runTest {
        seed()
        assertTrue(edit(CollectionPersonalEdit.Add(movie, 10)))
        val afterAdd = json()
        assertFalse(edit(CollectionPersonalEdit.Add(imdb, 20)))
        assertEquals(afterAdd, json())
        val root = JsonParser.parseString(afterAdd).asJsonArray
        val folder = root[0].asJsonObject.getAsJsonArray("folders")[0].asJsonObject
        assertEquals(1, folder.getAsJsonArray("manualTitles").size())
        folder.remove("manualTitles")
        assertEquals(JsonParser.parseString(original), root)
        assertTrue(edit(CollectionPersonalEdit.Remove(imdb)))
        assertEquals(JsonParser.parseString(original), JsonParser.parseString(json()))
    }

    @Test fun filterIsScopedAndResetMeansInherit() = runTest {
        seed()
        assertTrue(edit(CollectionPersonalEdit.SetFilter(CollectionWatchedFilter.UNWATCHED), null))
        assertTrue(edit(CollectionPersonalEdit.SetFilter(CollectionWatchedFilter.ALL)))
        val c = store.importFromJson(json()).single()
        assertEquals(CollectionWatchedFilter.UNWATCHED, c.watchedFilter)
        assertEquals(CollectionWatchedFilter.ALL, c.folders.first().watchedFilter)
        assertNull(c.folders.last().watchedFilter)
        assertTrue(edit(CollectionPersonalEdit.SetFilter(null)))
        assertNull(store.importFromJson(json()).single().folders.first().watchedFilter)
    }

    @Test fun changedProfileRevisionOrReadinessCannotWrite() = runTest {
        seed()
        revision.value++
        assertTrue(runCatching { edit(CollectionPersonalEdit.Add(movie, 1)) }.isFailure)
        revision.value = 0
        active.value = 2
        assertTrue(runCatching { edit(CollectionPersonalEdit.Add(movie, 1)) }.isFailure)
        active.value = 1
        ready.value = false
        assertTrue(runCatching { edit(CollectionPersonalEdit.Add(movie, 1)) }.isFailure)
        assertEquals(original, json())
        assertEquals(emptyPreferences(), two.data.value)
    }

    @Test fun missingOrAmbiguousFolderNeverRewrites() = runTest {
        seed()
        assertFalse(edit(CollectionPersonalEdit.Add(movie, 1), "missing"))
        assertEquals(original, json())
        val ambiguous = """[{"id":"c","title":"C","folders":[{"id":"f"},{"id":"f"}]}]"""
        one.updateData { it.toMutablePreferences().apply { this[key] = ambiguous } }
        assertTrue(runCatching { edit(CollectionPersonalEdit.Add(movie, 1)) }.isFailure)
        assertEquals(ambiguous, json())
    }
    @Test fun folderOrderRoundTripAndCasPreserveUnknownFieldsAndGuardLegacySync() = runTest {
        seed()
        val owner = requireNotNull(store.captureCollectionOwner())
        val order = CollectionLoadedOrder.ALPHABETICAL
        val op = CollectionPersonalEdit.SetLoadedTitleOrder(owner,null,order)
        assertTrue(edit(op))
        val changed = json()
        val current = store.importFromJson(changed)
        assertEquals(order,current.single().folders.first().loadedTitleOrder)
        assertNull(current.single().folders.last().loadedTitleOrder)
        assertEquals(order,store.importFromJson(store.exportToJson(current)).single().folders.first().loadedTitleOrder)
        assertTrue(changed.contains("\"future\":true"))
        assertFalse(store.legacySyncAllowed(changed))
        val legacy = current.map { c -> c.copy(title="Renamed",folders=c.folders.map { it.copy(loadedTitleOrder=null) }) }
        val merged = CollectionLegacyMutation.merge(changed,store.exportToJson(current),store.exportToJson(legacy))
        assertEquals(order,store.importFromJson(merged).single().folders.first().loadedTitleOrder)
        assertTrue(runCatching { edit(op.copy(order=CollectionLoadedOrder.RELEASE)) }.isFailure)
        revision.value=1L
        assertTrue(runCatching { edit(op.copy(expected=order,order=null)) }.isFailure)
        assertEquals(changed,json())
        revision.value=0L
        assertTrue(edit(op.copy(expected=order,order=null)))
        assertEquals(JsonParser.parseString(original),JsonParser.parseString(json()))
        val unknown = original.replace("\"future\":true","\"future\":true,\"loadedTitleOrder\":{\"future\":1}")
        one.updateData { it.toMutablePreferences().apply { this[key]=unknown } }
        assertNull(store.importFromJson(unknown).single().folders.first().loadedTitleOrder)
        assertFalse(store.legacySyncAllowed(unknown))
        assertTrue(runCatching { edit(op) }.isFailure)
        assertEquals(unknown,json())
    }
    @Test fun manualOrderPreservesRawEntriesAndRejectsStaleSnapshot() = runTest {
        seed()
        val second=requireNotNull(CollectionTitleRef.create("imdb","movie","tt999"))
        assertTrue(edit(CollectionPersonalEdit.Add(movie,10)))
        assertTrue(edit(CollectionPersonalEdit.Add(second,20)))
        val raw=JsonParser.parseString(json()).asJsonArray
        raw[0].asJsonObject.getAsJsonArray("folders")[0].asJsonObject.getAsJsonArray("manualTitles")[0]
            .asJsonObject.addProperty("futureTitleField","keep")
        one.updateData { it.toMutablePreferences().apply { this[key]=raw.toString() } }
        val before=store.importFromJson(json()).single().folders.first().manualTitles
        val owner=requireNotNull(store.captureCollectionOwner())
        val op=CollectionPersonalEdit.ReorderManualTitles(owner,null,before,listOf(second,movie))
        assertTrue(runCatching { edit(op.copy(ordered=listOf(second,second))) }.isFailure)
        assertTrue(edit(op))
        val result=store.importFromJson(json()).single().folders.first()
        assertEquals(listOf(second,movie),result.manualTitles.map { it.ref })
        assertEquals(CollectionLoadedOrder.MANUAL,result.loadedTitleOrder)
        assertEquals(listOf(20L,10L),result.manualTitles.map { it.addedAtMillis })
        assertEquals("keep",JsonParser.parseString(json()).asJsonArray[0].asJsonObject.getAsJsonArray("folders")[0]
            .asJsonObject.getAsJsonArray("manualTitles")[1].asJsonObject.get("futureTitleField").asString)
        val saved=json()
        assertTrue(runCatching { edit(op) }.isFailure)
        revision.value++
        assertTrue(runCatching { edit(op.copy(expectedOrder=CollectionLoadedOrder.MANUAL,expected=result.manualTitles,
            ordered=listOf(movie,second))) }.isFailure)
        assertEquals(saved,json())
    }
    @Test fun createsNewFolderAndTitleAtomicallyWithoutTouchingUnknownFields() = runTest {
        seed()
        val before=JsonParser.parseString(json()).asJsonArray
        val session=store.openEditor(requireNotNull(store.captureCollectionOwner()))
        val result=store.createPersonalDestination(session,"c","","New folder",movie,123L){true}
        val after=JsonParser.parseString(json()).asJsonArray
        val added=after[0].asJsonObject.getAsJsonArray("folders").remove(2)
        assertEquals(before,after)
        assertEquals("c",result.first)
        val decoded=store.importFromJson(json()).single().folders.last()
        assertEquals(result.second,decoded.id)
        assertEquals("New folder",decoded.title)
        assertEquals(listOf(CollectionManualTitle(movie,123L)),decoded.manualTitles)
        assertTrue(decoded.sources.isEmpty())
        assertEquals(result.second,added.asJsonObject.get("id").asString)
        val saved=json()
        assertTrue(runCatching { store.createPersonalDestination(session,"c","","Duplicate",movie,124L){true} }.isFailure)
        assertEquals(saved,json())
    }
    @Test fun createsCollectionWithFirstFolderAndDoesNotChangeExistingCollection() = runTest {
        seed()
        val before=JsonParser.parseString(json()).asJsonArray[0]
        val session=store.openEditor(requireNotNull(store.captureCollectionOwner()))
        val result=store.createPersonalDestination(session,null,"New collection","My films",imdb,123L){true}
        assertEquals(before,JsonParser.parseString(json()).asJsonArray[0])
        val added=store.importFromJson(json()).last()
        assertEquals(result.first,added.id)
        assertEquals("New collection",added.title)
        assertEquals(result.second,added.folders.single().id)
        assertEquals(listOf(CollectionManualTitle(imdb,123L)),added.folders.single().manualTitles)
    }
    @Test fun creationRejectsInvalidInputStaleOwnerAndRevokedPicker() = runTest {
        seed()
        val session=store.openEditor(requireNotNull(store.captureCollectionOwner()))
        val before=json()
        assertTrue(runCatching { store.createPersonalDestination(session,"c",""," ",movie,123L){true} }.isFailure)
        assertTrue(runCatching { store.createPersonalDestination(session,"missing","","Folder",movie,123L){true} }.isFailure)
        assertTrue(runCatching { store.createPersonalDestination(session,null,"Name","Folder",movie,123L){false} }.isFailure)
        revision.value=1
        assertTrue(runCatching { store.createPersonalDestination(session,null,"Name","Folder",movie,123L){true} }.isFailure)
        assertEquals(before,json())
        assertNull(two.data.value[key])
    }
    @Test fun automaticExclusionIsReversibleAndDoesNotRemoveManualTitlesOrProviderData() = runTest {
        seed()
        assertTrue(edit(CollectionPersonalEdit.Add(movie,10L)))
        val originalWithManual=JsonParser.parseString(json())
        val owner=requireNotNull(store.captureCollectionOwner())
        val session=store.openEditor(owner)
        val aliases=mapOf("7:movie" to "tt1234567")
        assertTrue(store.setPersonalAutomaticExclusion(session,"c","f",imdb,false,true,aliases){true})
        val hidden=store.importFromJson(json()).single().folders.first()
        assertEquals(listOf(imdb),hidden.excludedAutomaticTitles)
        assertEquals(listOf(CollectionManualTitle(movie,10L)),hidden.manualTitles)
        val after=json()
        assertTrue(runCatching { store.setPersonalAutomaticExclusion(session,"c","f",imdb,false,true,aliases){true} }.isFailure)
        assertEquals(after,json())
        val restore=store.openEditor(owner)
        assertTrue(runCatching { store.setPersonalAutomaticExclusion(restore,"c","f",movie,true,false,aliases){false} }.isFailure)
        assertEquals(after,json())
        assertTrue(store.setPersonalAutomaticExclusion(restore,"c","f",movie,true,false,aliases){true})
        assertEquals(originalWithManual,JsonParser.parseString(json()))
    }
    @Test fun themeReferenceAppendsOnlyTypedSlotAndRejectsDuplicateOrRevokedOwner() = runTest {
        seed()
        val owner=requireNotNull(store.captureCollectionOwner())
        val session=store.openEditor(owner)
        val previous=JsonParser.parseString(json()).asJsonArray
        val result=store.createScoutThemeReference(session,"c","","theme_time","Time travel"){true}
        val current=JsonParser.parseString(json()).asJsonArray
        val added=current[0].asJsonObject.getAsJsonArray("folders").remove(2)
        assertEquals(previous,current)
        assertEquals(result.second,added.asJsonObject.get("id").asString)
        val source=ScoutThemeCollectionSource("theme_time")
        assertEquals(listOf(source),store.importFromJson(json()).single().folders.last().sources)
        val saved=json()
        val fresh=store.openEditor(owner)
        assertTrue(runCatching { store.createScoutThemeReference(fresh,"c","","theme_time","Duplicate"){true} }.isFailure)
        assertTrue(runCatching { store.createScoutThemeReference(fresh,null,"New","unknown_theme","Unknown"){true} }.isFailure)
        assertTrue(runCatching { store.createScoutThemeReference(fresh,null,"New","theme_time","Time"){false} }.isFailure)
        revision.value++
        assertTrue(runCatching { store.createScoutThemeReference(fresh,null,"New","theme_time","Time"){true} }.isFailure)
        assertEquals(saved,json())
        assertNull(two.data.value[key])
    }
    @Test fun liveThemeReferenceRejectsRemovedChangedAndRevokedSlot() = runTest {
        seed()
        val owner = requireNotNull(store.captureCollectionOwner())
        val result = store.createScoutThemeReference(store.openEditor(owner),"c","","theme_time","Time"){true}
        assertTrue(store.isScoutThemeReferenceCurrent(owner,result.first,result.second,"theme_time"))
        assertFalse(store.isScoutThemeReferenceCurrent(owner,result.first,result.second,"unknown_theme"))
        val linked = json()
        one.updateData { it.toMutablePreferences().apply { this[key] = linked.replace("theme_time","future_theme") } }
        assertFalse(store.isScoutThemeReferenceCurrent(owner,result.first,result.second,"theme_time"))
        one.updateData { it.toMutablePreferences().apply { this[key] = original } }
        assertFalse(store.isScoutThemeReferenceCurrent(owner,result.first,result.second,"theme_time"))
        one.updateData { it.toMutablePreferences().apply { this[key] = linked } }
        revision.value++
        assertFalse(store.isScoutThemeReferenceCurrent(owner,result.first,result.second,"theme_time"))
        assertEquals(linked,json())
        assertNull(two.data.value[key])
    }
}
