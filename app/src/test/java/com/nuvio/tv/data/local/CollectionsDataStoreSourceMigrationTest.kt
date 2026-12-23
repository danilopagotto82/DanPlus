package com.nuvio.tv.data.local

import android.content.Context
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.AddonCatalogCollectionSource
import com.nuvio.tv.domain.model.TmdbCollectionFilters
import com.nuvio.tv.domain.model.TmdbCollectionMediaType
import com.nuvio.tv.domain.model.TmdbCollectionSource
import com.nuvio.tv.domain.model.TmdbCollectionSourceType
import com.nuvio.tv.domain.model.TraktCollectionSource
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionsDataStoreSourceMigrationTest {
    @Test fun listOverridesRoundTripWithTypedIdentityAndKeepLegacyInheritance() {
        val old = store.importFromJson("""[{"id":"c","title":"C","folders":[{"id":"f","title":"F","catalogSources":[{"addonId":"a","type":"movie","catalogId":"popular"}]}]}]""").single()
        val folder = old.folders.single()
        val addon = folder.sources.single() as AddonCatalogCollectionSource
        val key = store.sourceIdentity(addon)
        assertTrue(folder.sourceWatchedFilters.isEmpty())
        assertFalse(key == store.sourceIdentity(addon.copy(type = "series")))
        assertFalse(key == store.sourceIdentity(addon.copy(genre = "Action")))

        val tmdb = TmdbCollectionSource(TmdbCollectionSourceType.DISCOVER, "Original",
            filters = TmdbCollectionFilters(withGenres = "12"))
        val tmdbKey = store.sourceIdentity(tmdb)
        assertEquals(tmdbKey, store.sourceIdentity(tmdb.copy(title = "Renamed", sortBy = "vote_average.desc")))
        assertFalse(tmdbKey == store.sourceIdentity(tmdb.copy(filters = TmdbCollectionFilters(withGenres = "13"))))

        val filter = com.nuvio.tv.domain.model.CollectionWatchedFilter.WATCHED
        val changed = old.copy(folders = listOf(folder.copy(sources = listOf(tmdb, addon),
            sourceWatchedFilters = mapOf(key to filter, tmdbKey to filter))))
        val restored = store.importFromJson(store.exportToJson(listOf(changed))).single()
        assertEquals(changed, restored)
        assertFalse(store.legacySyncAllowed(store.exportToJson(listOf(changed))))
        assertTrue(store.legacySyncAllowed(store.exportToJson(listOf(old))))
    }

    @Test fun personalTitlesAndFilterRoundTripWithoutChangingSources() {
        val old = store.importFromJson("""[{"id":"c","title":"C","folders":[{"id":"f","title":"F","catalogSources":[{"addonId":"a","type":"movie","catalogId":"popular"}]}]}]""").single()
        val folder = old.folders.single()
        assertTrue(folder.manualTitles.isEmpty())
        assertEquals(null, folder.watchedFilter)
        val ref = requireNotNull(com.nuvio.tv.domain.model.CollectionTitleRef.create("tmdb", "movie", "7"))
        val other = requireNotNull(com.nuvio.tv.domain.model.CollectionTitleRef.create("tmdb", "series", "7"))
        val changed = old.copy(watchedFilter = com.nuvio.tv.domain.model.CollectionWatchedFilter.ALL,
            folders = listOf(folder.copy(manualTitles = listOf(com.nuvio.tv.domain.model.CollectionManualTitle(ref, 123)),
                excludedAutomaticTitles = listOf(other), watchedFilter = com.nuvio.tv.domain.model.CollectionWatchedFilter.UNWATCHED)))
        val restored = store.importFromJson(store.exportToJson(listOf(changed))).single()
        assertEquals(changed, restored)
        assertEquals(folder.sources, restored.folders.single().sources)
    }

    @Test fun collectionCardFormatSurvivesExportAndLegacyImport() {
        val legacy = store.importFromJson("""[{"id":"legacy","title":"Legacy","folders":[]}]""").single()
        assertEquals(com.nuvio.tv.domain.model.CollectionCardFormat.INHERIT, legacy.contentCardFormat)
        for (format in com.nuvio.tv.domain.model.CollectionCardFormat.entries) {
            val value = legacy.copy(contentCardFormat = format)
            assertEquals(format, store.importFromJson(store.exportToJson(listOf(value))).single().contentCardFormat)
        }
    }

    private val appContext = mockk<Context>(relaxed = true)
    private val store = CollectionsDataStore(
        appContext = appContext,
        factory = mockk<ProfileDataStoreFactory>(relaxed = true),
        profileManager = mockk<ProfileManager>(relaxed = true)
    )

    @Test
    fun `import converts legacy catalogSources to addon sources`() {
        val json = """
            [
              {
                "id": "collection",
                "title": "Legacy",
                "folders": [
                  {
                    "id": "folder",
                    "title": "Movies",
                    "catalogSources": [
                      {
                        "addonId": "addon",
                        "type": "movie",
                        "catalogId": "popular",
                        "genre": "Action"
                      }
                    ]
                  }
                ]
              }
            ]
        """.trimIndent()

        val source = store.importFromJson(json).single().folders.single().sources.single()

        assertTrue(source is AddonCatalogCollectionSource)
        source as AddonCatalogCollectionSource
        assertEquals("addon", source.addonId)
        assertEquals("movie", source.type)
        assertEquals("popular", source.catalogId)
        assertEquals("Action", source.genre)
    }

    @Test
    fun `export includes provider aware tmdb sources`() {
        val collection = com.nuvio.tv.domain.model.Collection(
            id = "collection",
            title = "TMDB",
            folders = listOf(
                com.nuvio.tv.domain.model.CollectionFolder(
                    id = "folder",
                    title = "Marvel",
                    sources = listOf(
                        TmdbCollectionSource(
                            sourceType = TmdbCollectionSourceType.COMPANY,
                            title = "Marvel Studios",
                            tmdbId = 420,
                            mediaType = TmdbCollectionMediaType.MOVIE,
                            filters = TmdbCollectionFilters(
                                withoutGenres = "16",
                                withoutKeywords = "9715",
                                withoutCompanies = "2",
                                withoutWatchProviders = "8|337"
                            )
                        )
                    )
                )
            )
        )

        val json = store.exportToJson(listOf(collection))

        assertTrue(json.contains("\"sources\""))
        assertTrue(json.contains("\"provider\":\"tmdb\""))
        assertTrue(json.contains("\"tmdbSourceType\":\"COMPANY\""))
        assertTrue(json.contains("\"tmdbId\":420"))
        val source = store.importFromJson(json).single().folders.single().sources.single() as TmdbCollectionSource
        assertEquals("16", source.filters.withoutGenres)
        assertEquals("9715", source.filters.withoutKeywords)
        assertEquals("2", source.filters.withoutCompanies)
        assertEquals("8|337", source.filters.withoutWatchProviders)
    }

    @Test
    fun `export and import preserve trakt public list sources`() {
        val collection = com.nuvio.tv.domain.model.Collection(
            id = "collection",
            title = "Trakt",
            folders = listOf(
                com.nuvio.tv.domain.model.CollectionFolder(
                    id = "folder",
                    title = "Public Lists",
                    sources = listOf(
                        TraktCollectionSource(
                            title = "Criterion Movies",
                            traktListId = 123456L,
                            mediaType = TmdbCollectionMediaType.MOVIE,
                            sortBy = "added",
                            sortHow = "desc"
                        )
                    )
                )
            )
        )

        val json = store.exportToJson(listOf(collection))
        val source = store.importFromJson(json).single().folders.single().sources.single()

        assertTrue(json.contains("\"provider\":\"trakt\""))
        assertTrue(json.contains("\"traktListId\":123456"))
        assertTrue(source is TraktCollectionSource)
        source as TraktCollectionSource
        assertEquals("Criterion Movies", source.title)
        assertEquals(123456L, source.traktListId)
        assertEquals(TmdbCollectionMediaType.MOVIE, source.mediaType)
        assertEquals("added", source.sortBy)
        assertEquals("desc", source.sortHow)
    }

    @Test
    fun `validation rejects trakt sources without list id`() {
        val json = """
            [
              {
                "id": "collection",
                "title": "Trakt",
                "folders": [
                  {
                    "id": "folder",
                    "title": "Public Lists",
                    "sources": [
                      {
                        "provider": "trakt",
                        "title": "Missing ID",
                        "mediaType": "MOVIE"
                      }
                    ]
                  }
                ]
              }
            ]
        """.trimIndent()
        every {
            appContext.getString(
                R.string.collections_import_error_missing_trakt_list_id,
                "Trakt",
                "Public Lists",
                1
            )
        } returns "Collection \"Trakt\", folder \"Public Lists\", source 1: missing Trakt list ID"

        val result = store.validateCollectionsJson(json)

        assertFalse(result.valid)
        verify {
            appContext.getString(
                com.nuvio.tv.R.string.collections_import_error_missing_trakt_list_id,
                "Trakt",
                "Public Lists",
                1
            )
        }
    }

    @Test
    fun `signature presentation roundtrips without changing legacy defaults`() {
        val base = com.nuvio.tv.domain.model.Collection(id = "signature", title = "Cinema")
        val chosen = base.copy(viewMode = com.nuvio.tv.domain.model.FolderViewMode.SIGNATURE,
            signatureDynamicHero = true, signatureDescription = "Editorial",
            signatureLogoUrl = "https://example.com/collection.png")
        assertEquals(chosen, store.importFromJson(store.exportToJson(listOf(chosen))).single())
        assertEquals(base, store.importFromJson(store.exportToJson(listOf(base))).single())
    }

    @Test
    fun `import and export preserve folder hero video url`() {
        val collection = com.nuvio.tv.domain.model.Collection(
            id = "collection",
            title = "Videos",
            folders = listOf(
                com.nuvio.tv.domain.model.CollectionFolder(
                    id = "folder",
                    title = "Featured",
                    heroBackdropUrl = "https://example.com/backdrop.jpg",
                    heroVideoUrl = "https://example.com/hero.mp4",
                    sources = listOf(
                        AddonCatalogCollectionSource(
                            addonId = "addon",
                            type = "movie",
                            catalogId = "popular"
                        )
                    )
                )
            )
        )

        val json = store.exportToJson(listOf(collection))
        val folder = store.importFromJson(json).single().folders.single()

        assertTrue(json.contains("\"heroVideoUrl\":\"https://example.com/hero.mp4\""))
        assertEquals("https://example.com/hero.mp4", folder.heroVideoUrl)
    }
    @Test fun themeReferenceRoundTripKeepsOriginAndUnavailableIdentity() {
        val raw = """[{"id":"c","title":"C","folders":[{"id":"f","title":"F","sources":[{"provider":"scout_theme","scoutThemeId":"theme_time"}]},{"id":"g","title":"G","sources":[{"provider":"scout_theme","scoutThemeId":"future_theme"}]}]}]"""
        val items = store.importFromJson(raw)
        val first = items.single().folders.first().sources.single()
        assertEquals(com.nuvio.tv.domain.model.ScoutThemeCollectionSource("theme_time"),first)
        assertEquals(items,store.importFromJson(store.exportToJson(items)))
        assertFalse(store.legacySyncAllowed(raw))
        assertFalse(store.sourceIdentity(first) == store.sourceIdentity(items.single().folders.last().sources.single()))
        assertTrue(store.validateCollectionsJson(raw).valid)
        assertFalse(store.validateCollectionsJson(raw.replace("scout_theme","unknown_provider")).valid)
        assertFalse(store.validateCollectionsJson(raw.replace("theme_time","../route")).valid)
        val unknown = """[{"id":"c","title":"C","folders":[{"id":"f","title":"F","sources":[{"provider":"future","addonId":"a","type":"movie","catalogId":"c"}]}]}]"""
        assertTrue(store.importFromJson(unknown).single().folders.single().sources.isEmpty())
    }
}
