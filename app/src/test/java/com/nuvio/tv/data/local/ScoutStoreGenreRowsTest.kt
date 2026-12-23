package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.nuvio.tv.domain.model.ScoutAdvancedSearch
import com.nuvio.tv.domain.model.ScoutPick
import io.mockk.every
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import androidx.datastore.preferences.core.mutablePreferencesOf
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoutStoreGenreRowsTest {
    private val store = ScoutStore(mockk(relaxed = true), mockk(relaxed = true))
    private val picked = booleanPreferencesKey("picked_row")
    private val genre = booleanPreferencesKey("genre_rows")

    @Test
    fun `discovery history and saved searches belong to the explicit profile`() = runTest {
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(1, "scout") } returns MemoryPreferences()
        every { factory.get(2, "scout") } returns MemoryPreferences()
        val scoped = ScoutStore(factory, mockk(relaxed = true))
        val pick = ScoutPick(90, false, "One")
        val query = ScoutAdvancedSearch(exactPhrase = "Test")
        scoped.updateDiscovery(1) { it.record(listOf(pick)).save(query) }

        assertEquals(listOf(pick), scoped.observeDiscovery(1).first().suggestions)
        assertEquals(listOf(query.normalized()), scoped.observeDiscovery(1).first().savedSearches)
        assertTrue(scoped.observeDiscovery(2).first().suggestions.isEmpty())
        assertTrue(scoped.observeDiscovery(2).first().savedSearches.isEmpty())
    }

    @Test
    fun `the sidebar retains the legacy visible default and accepts an explicit preference`() {
        assertTrue(store.readSettings(mutablePreferencesOf()).showInMenu)
        assertFalse(store.readSettings(mutablePreferencesOf(booleanPreferencesKey("show_in_menu") to false)).showInMenu)
    }

    private class MemoryPreferences : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(mutablePreferencesOf())
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    @Test
    fun `mosaic drafts persist order and reject stale profile or snapshot`() = runTest {
        val factory = mockk<ProfileDataStoreFactory>()
        val one = MemoryPreferences()
        val two = MemoryPreferences()
        every { factory.get(1, "scout") } returns one
        every { factory.get(2, "scout") } returns two
        val active = MutableStateFlow(1)
        val revision = MutableStateFlow(0L)
        val manager = mockk<com.nuvio.tv.core.profile.ProfileManager> {
            every { activeProfileId } returns active
            every { profileSelectionRevision } returns revision
            every { activeProfileReady } returns MutableStateFlow(true)
        }
        val scoped = ScoutStore(factory, manager)
        val owner = com.nuvio.tv.core.scout.ScoutSelection(1, 0)
        val draft = scoped.openMosaicDraft(owner)
        val ids = draft.ids.reversed()
        assertTrue(scoped.saveMosaicDraft(draft.copy(ids = ids)))
        assertEquals(ids, scoped.profileOf(1).settings.mosaicThemeIds)
        assertEquals(null, scoped.profileOf(2).settings.mosaicThemeIds)
        assertTrue(runCatching { scoped.saveMosaicDraft(draft) }.isFailure)
        val next = scoped.openMosaicDraft(owner)
        active.value = 2
        revision.value++
        assertTrue(runCatching { scoped.saveMosaicDraft(next, true) }.isFailure)
        assertEquals(ids, scoped.profileOf(1).settings.mosaicThemeIds)
        active.value = 1
        revision.value++
        val reset = scoped.openMosaicDraft(com.nuvio.tv.core.scout.ScoutSelection(1, revision.value))
        assertTrue(scoped.saveMosaicDraft(reset, true))
        assertEquals(null, scoped.profileOf(1).settings.mosaicThemeIds)
    }

    @Test
    fun `genre rows start on`() {
        assertTrue(store.readSettings(mutablePreferencesOf()).genreRows)
        assertTrue(store.readSettings(mutablePreferencesOf(picked to true)).genreRows)
    }

    @Test
    fun `picked for you switched off earlier keeps the genre rows off`() {
        assertFalse(store.readSettings(mutablePreferencesOf(picked to false)).genreRows)
    }

    @Test
    fun `a saved genre switch wins over picked for you`() {
        assertTrue(store.readSettings(mutablePreferencesOf(picked to false, genre to true)).genreRows)
        assertFalse(store.readSettings(mutablePreferencesOf(picked to true, genre to false)).genreRows)
    }
    @Test
    fun directThemeFilterPersistsByDestinationAndRejectsStaleOwner() = runTest {
        val factory = mockk<ProfileDataStoreFactory>()
        val one = MemoryPreferences()
        val two = MemoryPreferences()
        every { factory.get(1, "scout") } returns one
        every { factory.get(2, "scout") } returns two
        val active = MutableStateFlow(1)
        val revision = MutableStateFlow(0L)
        val ready = MutableStateFlow(true)
        val manager = mockk<com.nuvio.tv.core.profile.ProfileManager> {
            every { activeProfileId } returns active
            every { profileSelectionRevision } returns revision
            every { activeProfileReady } returns ready
        }
        val scoped = ScoutStore(factory, manager)
        val owner = com.nuvio.tv.core.scout.ScoutSelection(1,0)
        val a = "mood_laugh"
        val b = com.nuvio.tv.core.scout.ScoutSlices.all.first { it.id != a }.id
        val watched = com.nuvio.tv.domain.model.CollectionWatchedFilter.WATCHED
        val all = com.nuvio.tv.domain.model.CollectionWatchedFilter.ALL
        scoped.setShowWatched(1,false)
        assertTrue(scoped.setThemeWatchFilter(owner,a,null,watched))
        assertEquals(watched, ScoutStore(factory, manager).observeThemeWatchFilter(1,a).first())
        assertEquals(null, scoped.observeThemeWatchFilter(1,b).first())
        assertEquals(null, scoped.observeThemeWatchFilter(2,a).first())
        assertFalse(scoped.observeShowWatched(1).first())
        val dynamic = com.nuvio.tv.core.scout.ScoutAnswers(mood=com.nuvio.tv.core.scout.ScoutMood.LAUGH).encode()
        assertTrue(scoped.setThemeWatchFilter(owner,dynamic,null,all))
        assertEquals(all,ScoutStore(factory,manager).observeThemeWatchFilter(1,dynamic).first())
        assertEquals(mapOf(a to watched,dynamic to all),scoped.observeThemeWatchFilters(1).first())
        assertEquals(emptyMap<String,com.nuvio.tv.domain.model.CollectionWatchedFilter>(),scoped.observeThemeWatchFilters(2).first())
        assertEquals(null,scoped.observeThemeWatchFilter(2,dynamic).first())
        assertEquals(watched,scoped.observeThemeWatchFilter(1,a).first())
        assertFalse(scoped.setThemeWatchFilter(owner,"unknown-destination",null,all))
        assertFalse(scoped.setThemeWatchFilter(owner,a,null,all))
        ready.value = false
        assertFalse(scoped.setThemeWatchFilter(owner,a,watched,all))
        ready.value = true
        active.value = 2
        revision.value++
        assertFalse(scoped.setThemeWatchFilter(owner,a,watched,all))
        active.value = 1
        revision.value++
        assertFalse(scoped.setThemeWatchFilter(owner,a,watched,all))
        assertTrue(scoped.setThemeWatchFilter(com.nuvio.tv.core.scout.ScoutSelection(1,revision.value),a,watched,null))
        assertEquals(null,scoped.observeThemeWatchFilter(1,a).first())
        assertFalse(scoped.observeShowWatched(1).first())
    }
    @Test fun optionalCompletionFeedbackIsAtomicAndBoundToProfileRevision() = runTest {
        val factory = mockk<ProfileDataStoreFactory>()
        val one = MemoryPreferences(); val two = MemoryPreferences()
        every { factory.get(1,"scout") } returns one
        every { factory.get(2,"scout") } returns two
        val active = MutableStateFlow(1); val revision = MutableStateFlow(7L)
        val manager = mockk<com.nuvio.tv.core.profile.ProfileManager> {
            every { activeProfileId } returns active
            every { profileSelectionRevision } returns revision
            every { activeProfileReady } returns MutableStateFlow(true)
        }
        val scoped = ScoutStore(factory,manager)
        fun ask(id: String) = com.nuvio.tv.domain.model.ScoutAskTarget(com.nuvio.tv.domain.model.ScoutTitle(id,"movie",id),id,
            ownerProfileId = active.value, ownerRevision = revision.value)
        val unowned = ask("tt0").copy(ownerProfileId=null,ownerRevision=null)
        scoped.offerAsk(unowned)
        assertEquals(null,scoped.pendingAsk.value)
        val like = com.nuvio.tv.domain.model.ScoutRating.LIKE
        scoped.offerAsk(ask("tt1"))
        val stale = checkNotNull(scoped.pendingAsk.value)
        revision.value++
        assertFalse(scoped.answerOwnedAsk(stale,like))
        assertTrue(scoped.profileOf(1).ratings.isEmpty())
        scoped.clearAsk()
        active.value = 2
        scoped.offerAsk(stale)
        assertEquals(null,scoped.pendingAsk.value)
        active.value = 1
        revision.value++
        scoped.offerAsk(stale)
        assertEquals(null,scoped.pendingAsk.value)
        scoped.offerAsk(ask("tt1"))
        val current = checkNotNull(scoped.pendingAsk.value)
        assertTrue(scoped.answerOwnedAsk(current,null))
        assertTrue("tt1" in scoped.profileOf(1).asked)
        assertFalse(scoped.answerOwnedAsk(current,like))
        scoped.offerAsk(ask("tt2"))
        val rated = checkNotNull(scoped.pendingAsk.value)
        assertTrue(scoped.answerOwnedAsk(rated,like))
        assertEquals(like,scoped.profileOf(1).rating("tt2"))
        assertTrue(scoped.outbox(1).isEmpty())
        active.value = 2
        assertFalse(scoped.answerOwnedAsk(rated,like))
        assertTrue(scoped.profileOf(2).ratings.isEmpty())
    }
}
