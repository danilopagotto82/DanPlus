package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.ArtworkSelection
import com.nuvio.tv.core.tmdb.ArtworkTitleIdentity
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.domain.model.ContentType
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TitleArtworkDataStoreTest {
    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(emptyPreferences())
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    private val owner = MutableStateFlow(1)
    private val revision = MutableStateFlow(1L)
    private val profiles = mockk<ProfileManager> {
        every { activeProfileId } returns owner
        every { profileSelectionRevision } returns revision
        every { activeProfileReady } returns MutableStateFlow(true)
        coEvery { savedActiveProfileId() } answers { owner.value }
    }
    private val stores = mapOf(1 to MemoryStore(), 2 to MemoryStore())
    private val factory = mockk<ProfileDataStoreFactory> {
        every { get(any(), TitleArtworkDataStore.FEATURE) } answers { requireNotNull(stores[firstArg<Int>()]) }
    }
    private val tmdb = mockk<TmdbService>()
    private val store = TitleArtworkDataStore(factory, profiles, tmdb)
    private val movie = requireNotNull(ArtworkTitleIdentity.create("42", ContentType.MOVIE))
    private val tv = requireNotNull(ArtworkTitleIdentity.create("42", ContentType.SERIES))
    private val original = ArtworkSelection()
    private val chosen = ArtworkSelection("/a.jpg", "/b.jpg", "/c.png")

    @Test fun independentProfilesTitlesAndReset() = runBlocking {
        store.save(1, 1L, movie, original, chosen)
        assertEquals(chosen, store.observe(1, movie).first())
        assertEquals(original, store.observe(1, tv).first())
        owner.value = 2
        revision.value = 2
        assertEquals(original, store.observe(2, movie).first())
        store.save(2, 2L, movie, original, ArtworkSelection("/other.jpg"))
        owner.value = 1
        revision.value = 3
        store.save(1, 3L, movie, chosen, original)
        assertEquals(original, store.observe(1, movie).first())
        assertEquals(ArtworkSelection("/other.jpg"), store.observe(2, movie).first())
    }

    @Test fun staleRevisionAndStaleDraftAreRejected() = runBlocking {
        store.save(1, 1L, movie, original, chosen)
        try {
            store.save(1, 1L, movie, original, ArtworkSelection("/wrong.jpg"))
            fail("Expected conflict")
        } catch (_: IllegalStateException) { }
        revision.value = 2
        try {
            store.save(1, 1L, movie, chosen, original)
            fail("Expected profile revision rejection")
        } catch (_: IllegalStateException) { }
        assertEquals(chosen, store.observe(1, movie).first())
    }

    @Test fun consumersResolveOnlyExplicitOrTypedCachedIdentity() = runBlocking {
        store.save(1, 1L, movie, original, chosen)
        coEvery { tmdb.cachedArtworkTmdbId("tt42", "movie") } returns 42
        coEvery { tmdb.cachedArtworkTmdbId("tt42", "series") } returns null
        assertEquals(chosen, store.observeItem(1, "tmdb:42", ContentType.MOVIE, null).first())
        assertEquals(chosen, store.observeItem(1, "tt42", ContentType.MOVIE, null).first())
        assertEquals(original, store.observeItem(1, "tt42", ContentType.SERIES, null).first())
        assertEquals(original, store.observeItem(1, "42", ContentType.MOVIE, null).first())
    }
}
