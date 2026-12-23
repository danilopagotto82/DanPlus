package com.nuvio.tv.core.scout

import com.nuvio.tv.data.local.ScoutStore
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.ScoutProfile
import com.nuvio.tv.domain.model.ScoutRating
import com.nuvio.tv.domain.model.ScoutRatingEntry
import com.nuvio.tv.domain.model.ScoutTitle
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScoutFolderSupportTest {
    private fun item(id: String, name: String, year: String? = "2020") = MetaPreview(
        id = id, type = ContentType.MOVIE, name = name, poster = null, posterShape = PosterShape.POSTER,
        background = null, logo = null, description = null, releaseInfo = year, imdbRating = null, genres = emptyList()
    )

    private fun support(
        watched: List<WatchedItem> = emptyList(),
        profile: ScoutProfile = ScoutProfile(),
        tabs: List<LibraryListTab> = emptyList(),
        entries: List<LibraryEntry> = emptyList(),
        showWatched: Boolean = false,
        localFilms: List<WatchedItem> = emptyList(),
        active: MutableStateFlow<Int> = MutableStateFlow(1),
        onRead: () -> Unit = {},
        onHistory: () -> Unit = {},
        completed: Map<Int,Set<String>> = emptyMap()
    ): ScoutFolderSupport {
        val store = mockk<ScoutStore> {
            coEvery { profileOf(any()) } coAnswers { profile.copy(profileId = firstArg()) }
            every { observeShowWatched(any()) } returns flowOf(showWatched)
        }
        val progress = mockk<WatchProgressRepository> {
            every { tasteHistory } answers {
                onHistory()
                flowOf(watched)
            }
            every { allProgress } returns flowOf(emptyList())
            every { observeWatchedMovieIds() } returns flowOf(emptySet())
        }
        val library = mockk<LibraryRepository> {
            every { listTabs } answers {
                onRead()
                flowOf(tabs)
            }
            every { libraryItems } returns flowOf(entries)
        }
        val profiles = mockk<com.nuvio.tv.core.profile.ProfileManager> {
            every { activeProfileId } returns active
            every { profileSelectionRevision } returns MutableStateFlow(0L)
        }
        val localWatched = mockk<com.nuvio.tv.data.local.WatchedItemsPreferences> {
            every { observeAllItems(any()) } returns flowOf(localFilms)
        }
        val series = mockk<com.nuvio.tv.data.local.WatchedSeriesStateHolder> {
            every { observeCompletedIds(any()) } answers { flowOf(completed[firstArg<Int>()].orEmpty()) }
        }
        return ScoutFolderSupport(store, profiles, dagger.Lazy { progress }, dagger.Lazy { library },
            com.nuvio.tv.core.tmdb.TmdbIdStore(null), localWatched, series)
    }

    @Test fun staleProfileCannotPublishOrSeedListedCache() {
        val active = MutableStateFlow(1)
        var reads = 0
        val s = support(active = active, onRead = {
            reads++
            if (reads == 1) active.value = 2
        })
        assertEquals(ScoutListed(), runBlocking { s.listed(ScoutSelection(1, 0)) })
        runBlocking { s.listed(ScoutSelection(2, 0)) }
        assertEquals(2, reads)
        runBlocking { s.listed(ScoutSelection(2, 0)) }
        assertEquals(2, reads)
    }

    private fun visible(s: ScoutFolderSupport, vararg items: MetaPreview) =
        runBlocking { s.withoutSeen(items.toList()) }.map { it.id }

    @Test
    fun `watched title leaves but a remake of the name stays`() {
        val s = support(watched = listOf(WatchedItem("tt1", "movie", "Dune", watchedAt = 1, releaseInfo = "1984")))
        assertEquals(listOf("tmdb:2"), visible(s, item("tmdb:1", "Dune", "1984"), item("tmdb:2", "Dune", "2021")))
    }

    @Test
    fun `local watched films match IMDb and respect the switch`() {
        val film = WatchedItem("imdb:tt1234567", "movie", "Filme", watchedAt = 1)
        val candidate = item("tmdb:12", "Filme").copy(imdbId = "tt1234567")
        assertEquals(emptyList<String>(), visible(support(localFilms = listOf(film)), candidate))
        assertEquals(listOf(candidate.id), visible(support(localFilms = listOf(film), showWatched = true), candidate))
    }

    @Test
    fun `IMDb history matches a TMDB-only pick through the ID cache`() {
        val watched = scoutWatchedMovies(
            history = listOf(WatchedItem("imdb:tt1234567", "movie", "Filme", watchedAt = 1)),
            marked = emptySet(),
            imdbByTmdb = mapOf("12:movie" to "tt1234567", "20:tv" to "tt1234567")
        )
        assertEquals(true, watched.contains("tmdb:0012", "Filme", "2020"))
        assertEquals(false, watched.contains("tmdb:20", "Filme", "2020"))
    }

    @Test
    fun `liked and loved titles stay until watched`() {
        listOf(ScoutRating.LIKE, ScoutRating.LOVE).forEach { rating ->
            val rated = ScoutRatingEntry(ScoutTitle("tt1", "movie", "Moon"), rating, 1)
            val s = support(profile = ScoutProfile(ratings = mapOf("tt1" to rated)))
            assertEquals(listOf("tmdb:1"), visible(s, item("tmdb:1", "Moon")))
        }
    }

    @Test
    fun `the remembered lists belong to one profile`() {
        var reads = 0
        val active = MutableStateFlow(1)
        val s = support(active = active, onRead = { reads++ })
        runBlocking { s.listed() }
        runBlocking { s.listed() }
        assertEquals(1, reads)
        active.value = 2
        runBlocking { s.listed() }
        assertEquals(2, reads)
    }

    @Test
    fun `callers at the same moment share one lookup`() {
        val lists = java.util.concurrent.atomic.AtomicInteger()
        val history = java.util.concurrent.atomic.AtomicInteger()
        val s = support(onRead = { lists.incrementAndGet() }, onHistory = { history.incrementAndGet() })
        runBlocking {
            (1..8).map { async(kotlinx.coroutines.Dispatchers.Default) { s.withoutSeen(listOf(item("tmdb:1", "Moon"))) } }.awaitAll()
        }
        assertEquals(1, lists.get())
        assertEquals(8, history.get())
    }

    @Test
    fun `rated title leaves`() {
        val rated = ScoutRatingEntry(ScoutTitle("tt1", "movie", "Moon"), ScoutRating.NOT_FOR_ME, 1)
        val s = support(profile = ScoutProfile(ratings = mapOf("tt1" to rated)))
        assertEquals(emptyList<String>(), visible(s, item("tmdb:1", "Moon")))
    }

    @Test
    fun `slice id only for scout folders that exist`() {
        val s = support()
        assertEquals("mood_laugh", s.sliceId(ScoutCatalogProvider.TILES_COLLECTION_ID, "mood_laugh"))
        assertNull(s.sliceId("other", "mood_laugh"))
        assertNull(s.sliceId(ScoutCatalogProvider.TILES_COLLECTION_ID, ScoutCatalogProvider.FOLDER_MORE))
    }
    @Test fun completedSeriesFilterIsExactAndProfileScoped() {
        val active = MutableStateFlow(1)
        val complete = item("tt1","Series").copy(type=ContentType.SERIES)
        val partial = item("tt2","Partial").copy(type=ContentType.SERIES)
        val alias = item("tmdb:42","Alias").copy(type=ContentType.TV,imdbId="tt1")
        val sameMovie = item("tt1","Film")
        val s=support(active=active,completed=mapOf(1 to setOf("tt1")))
        assertEquals(listOf("tt2","tt1"),visible(s,complete,partial,alias,sameMovie))
        active.value=2
        assertEquals(listOf("tt1","tt2","tmdb:42","tt1"),visible(s,complete,partial,alias,sameMovie))
        active.value=1
        assertEquals(listOf("tt2","tt1"),visible(s,complete,partial,alias,sameMovie))
        assertEquals(listOf("tt1"),visible(support(showWatched=true,completed=mapOf(1 to setOf("tt1"))),complete))
    }
    @Test fun visibilityNeverInfersSeriesCompletionFromFilmOrName() {
        val visibility=ScoutWatchVisibility(ScoutSelection(1,0),false,ScoutWatchedMovies(setOf("tt1")),emptySet())
        assertEquals(false,visibility.hides(item("tt1","Series").copy(type=ContentType.SERIES)))
        assertEquals(true,visibility.hides(item("tt1","Movie")))
    }
    @Test fun directThemeOverrideKeepsUnknownSeparateAndDoesNotChangeGlobal() {
        val base = ScoutWatchVisibility(ScoutSelection(1,0),false,
            ScoutWatchedMovies(setOf("tt1"),setOf("unknown|2020")),setOf("tt2"))
        val film = item("tt1","Film")
        val complete = item("tt2","Series").copy(type=ContentType.SERIES)
        val unknown = item("tt3","Unknown")
        val partial = item("tt4","Partial").copy(type=ContentType.SERIES)
        val all = base.copy(themeFilter=com.nuvio.tv.domain.model.CollectionWatchedFilter.ALL)
        val seen = base.copy(themeFilter=com.nuvio.tv.domain.model.CollectionWatchedFilter.WATCHED)
        val unseen = base.copy(themeFilter=com.nuvio.tv.domain.model.CollectionWatchedFilter.UNWATCHED)
        assertEquals(false,all.hides(film))
        assertEquals(false,seen.hides(film))
        assertEquals(false,seen.hides(complete))
        assertEquals(true,seen.hides(unknown))
        assertEquals(true,seen.hides(partial))
        assertEquals(false,unseen.hides(unknown))
        assertEquals(false,unseen.hides(partial))
        assertEquals(true,unseen.hides(film))
        assertEquals(false,base.showWatched)
        assertEquals(null,base.themeFilter)
        assertEquals(all.themeFilter,nextScoutThemeFilter(null))
        assertEquals(seen.themeFilter,nextScoutThemeFilter(all.themeFilter))
        assertEquals(unseen.themeFilter,nextScoutThemeFilter(seen.themeFilter))
        assertEquals(null,nextScoutThemeFilter(unseen.themeFilter))
    }
    @Test fun fixedThemeOverrideWinsOverInheritedGlobalFilter() {
        val base = ScoutWatchVisibility(ScoutSelection(1,0),true,ScoutWatchedMovies(setOf("tt1")),emptySet(),
            inheritedThemeFilter=com.nuvio.tv.domain.model.CollectionWatchedFilter.UNWATCHED)
        val film = item("tt1","Film")
        val unknown = item("tt2","Unknown")
        assertEquals(true,base.hides(film))
        assertEquals(false,base.hides(unknown))
        assertEquals(false,base.copy(themeFilter=com.nuvio.tv.domain.model.CollectionWatchedFilter.ALL).hides(film))
        assertEquals(true,base.copy(themeFilter=com.nuvio.tv.domain.model.CollectionWatchedFilter.WATCHED).hides(unknown))
    }
}
