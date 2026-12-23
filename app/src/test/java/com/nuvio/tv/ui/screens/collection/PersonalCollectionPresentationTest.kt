package com.nuvio.tv.ui.screens.collection

import com.nuvio.tv.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class PersonalCollectionPresentationTest {
    private fun item(id: String, type: ContentType = ContentType.MOVIE) = MetaPreview(
        id = id, type = type, name = "Example", poster = null, posterShape = PosterShape.POSTER,
        background = null, logo = null, description = null, releaseInfo = null, imdbRating = null, genres = emptyList()
    )
    @Test fun recognizedIdsAreTypedAndUnsupportedIdsAreNotGuessed() {
        assertEquals(CollectionTitleRef.create("imdb", "movie", "tt1234567"), collectionTitleRef(item("tt1234567")))
        assertEquals(CollectionTitleRef.create("tmdb", "series", "7"), collectionTitleRef(item("tmdb:7", ContentType.SERIES)))
        assertNotEquals(collectionTitleRef(item("tmdb:7")), collectionTitleRef(item("tmdb:7", ContentType.SERIES)))
        assertNull(collectionTitleRef(item("7")))
        assertNull(collectionTitleRef(item("tt1234567:1:2")))
        assertNull(collectionTitleRef(item("tmdb:7", ContentType.CHANNEL)))
    }
    @Test fun filteredScoutRowsKeepNextPageWithoutRevealingHiddenItems() {
        val rawMovie = item("tt1")
        val row = CatalogRow(addonId = "addon", addonName = "Addon", addonBaseUrl = "",
            catalogId = "films", catalogName = "Films", type = ContentType.MOVIE,
            items = emptyList(), hasMore = true)
        val tab = FolderTab("Films", catalogRow = row, isLoading = false,
            scoutUnfilteredItems = listOf(rawMovie))
        assertTrue(tab.showInFolderRows(false))
        assertTrue(tab.copy(scoutUnfilteredItems = emptyList()).showInFolderRows(false))
        assertTrue(tab.catalogRow!!.items.isEmpty())
        assertFalse(tab.copy(catalogRow = row.copy(hasMore = false)).showInFolderRows(false))
        assertFalse(tab.copy(scoutUnfilteredItems = null).showInFolderRows(false))
        assertTrue(tab.copy(scoutUnfilteredItems = null).showInFolderRows(true))
        assertTrue(tab.copy(catalogRow = row.copy(items = listOf(rawMovie), hasMore = false)).showInFolderRows(false))
        assertTrue(tab.copy(catalogRow = row.copy(hasMore = false), error = "failed").showInFolderRows(false))
        assertTrue(tab.copy(catalogRow = null, isLoading = true).showInFolderRows(false))
        assertFalse(tab.copy(isAllTab = true).showInFolderRows(true))
    }

    @Test fun unknownIsNotUnwatched() {
        assertEquals(CollectionTitleWatchState.UNKNOWN, collectionWatchEvidence(false, false))
        assertEquals(CollectionTitleWatchState.WATCHED, collectionWatchEvidence(true, true))
        assertEquals(CollectionTitleWatchState.UNWATCHED, collectionWatchEvidence(false, true))
    }
    @Test fun aliasMergePreservesTypeRecencyAndExistingAutomaticOrder() {
        val alias = mapOf("7:movie" to "tt7")
        val tmdb = item("tmdb:7")
        val imdb = item("tt7")
        val series = item("tmdb:7", ContentType.SERIES)
        val old = item("tt8")
        val fresh = item("tt9")
        assertEquals(listOf(tmdb, old, series, fresh),
            personalMergedItems(listOf(old, imdb), listOf(tmdb), listOf(imdb, series, old, fresh), alias))
        assertEquals(listOf(tmdb, imdb), personalMergedItems(emptyList(), listOf(tmdb), listOf(imdb), emptyMap()))
    }

    @Test fun exclusionsAffectOnlyAutomaticRowsAndPreserveRawPagination() {
        val alias = mapOf("7:movie" to "tt7")
        val ref = requireNotNull(collectionTitleRef(item("tmdb:7")))
        val movie = item("tt7")
        val series = item("tmdb:7", ContentType.SERIES)
        val row = CatalogRow("a", "A", "", "c", "Catalog", ContentType.MOVIE,
            items = listOf(movie, series), hasMore = true, nextSkip = 100)
        val state = FolderDetailUiState(personalOwner = PersonalCollectionOwner(1, 0L),
            folder = CollectionFolder("f", "Folder", excludedAutomaticTitles = listOf(ref)), personalAliases = alias)
        assertEquals(listOf(series), state.personalDisplayRow(row, automatic = true).items)
        assertEquals(row, state.personalDisplayRow(row))
        assertEquals(100, state.personalDisplayRow(row, automatic = true).nextSkip)
        assertEquals(2, row.items.size)
    }

    @Test fun positiveEvidenceMustMatchOwnerFolderAndSourceTopology() {
        val owner = PersonalCollectionOwner(1, 7L)
        val ref = requireNotNull(collectionTitleRef(item("tt7")))
        val alias = mapOf("7:movie" to "tt7")
        val tmdb = requireNotNull(collectionTitleRef(item("tmdb:7")))
        val folder = CollectionFolder("f", "Folder", sources = listOf(AddonCatalogCollectionSource("a", "movie", "c")))
        val evidence = PersonalCollectionEvidence(owner, "c", "f", folder.sources, listOf(tmdb))
        val present = personalDestination(owner, "c", "C", folder, ref, alias, evidence)
        assertTrue(present.automaticallyPresent)
        assertFalse(present.automaticCoverageUnknown)
        assertTrue(personalDestination(owner, "c", "C", folder, ref, alias, null).automaticCoverageUnknown)
        assertFalse(personalDestination(owner, "c", "C", folder.copy(sources = emptyList()), ref, alias, evidence).automaticallyPresent)
        assertFalse(personalDestination(owner, "c", "C", folder.copy(sources = listOf(AddonCatalogCollectionSource("a", "movie", "new"))), ref, alias, evidence).automaticallyPresent)
        assertFalse(personalDestination(owner.copy(revision = 8), "c", "C", folder, ref, alias, evidence).automaticallyPresent)
        assertFalse(personalDestination(owner, "other", "C", folder, ref, alias, evidence).automaticallyPresent)
        assertFalse(personalDestination(owner, "c", "C", folder.copy(excludedAutomaticTitles = listOf(tmdb)), ref, alias, evidence).automaticallyPresent)
        assertTrue(personalDestination(owner, "c", "C", folder.copy(manualTitles = listOf(CollectionManualTitle(ref, 1))), ref, alias, evidence).manuallyAdded)
    }

    @Test fun displayFilterDoesNotMutateRawRowsOrPagination() {
        val watched = item("tt1")
        val incomplete = item("tt2")
        val unknown = item("tt3")
        val row = CatalogRow("a", "A", "", "c", "Catalog", ContentType.MOVIE,
            items = listOf(watched, incomplete, unknown), hasMore = true, currentPage = 2, nextSkip = 200)
        val state = FolderDetailUiState(personalOwner = PersonalCollectionOwner(1, 0L),
            personalCollectionFilter = CollectionWatchedFilter.WATCHED,
            movieWatchedStatus = mapOf(com.nuvio.tv.ui.screens.home.homeItemStatusKey(watched.id, watched.apiType) to true),
            personalIncompleteKeys = setOf(com.nuvio.tv.ui.screens.home.homeItemStatusKey(incomplete.id, incomplete.apiType)))
        assertEquals(listOf(watched), state.personalDisplayRow(row).items)
        assertEquals(listOf(incomplete, unknown), state.copy(personalFolderFilter = CollectionWatchedFilter.UNWATCHED).personalDisplayRow(row).items)
        assertEquals(row, state.copy(personalFolderFilter = CollectionWatchedFilter.ALL).personalDisplayRow(row))
        assertEquals(200, state.personalDisplayRow(row).nextSkip)
        assertEquals(3, row.items.size)
        assertEquals(row, state.copy(personalOwner = null).personalDisplayRow(row))
    }

    @Test fun allTabKeepsTheOrderedUnionOfFilteredListsAndManualTitles() {
        val watched = item("tt1")
        val partial = item("tt2", ContentType.SERIES)
        val unknown = item("tt3")
        val hidden = item("tt4")
        val manual = item("tt5")
        val source = CollectionSourceIdentity("source")
        val inherited = CollectionSourceIdentity("inherited")
        val row = CatalogRow(addonId = "addon", addonName = "Addon", addonBaseUrl = "",
            catalogId = "id", catalogName = "List", type = ContentType.MOVIE,
            items = listOf(watched, partial, unknown, hidden, manual), hasMore = true)
        fun key(item: MetaPreview) = com.nuvio.tv.ui.screens.home.homeItemStatusKey(item.id, item.apiType)
        val state = FolderDetailUiState(
            watchedFilterEnabled = true,
            globalWatchedFilter = CollectionWatchedFilter.UNWATCHED,
            folder = CollectionFolder("f", "F", sourceWatchedFilters = mapOf(source to CollectionWatchedFilter.WATCHED)),
            movieWatchedStatus = mapOf(key(watched) to true, key(hidden) to true),
            personalIncompleteKeys = setOf(key(partial)),
            tabs = listOf(
                FolderTab("All", catalogRow = row, isAllTab = true, isLoading = false),
                FolderTab("Inherited", catalogRow = row.copy(items = listOf(unknown, hidden, partial, watched)),
                    filterSource = inherited, isLoading = false),
                FolderTab("Watched", catalogRow = row.copy(items = listOf(watched, unknown)),
                    filterSource = source, isLoading = false),
                FolderTab("Manual", catalogRow = row.copy(items = listOf(manual)), isPersonalTab = true, isLoading = false)
            )
        )
        val display = state.watchedDisplayTabs()
        assertEquals(listOf(watched, partial, unknown, manual), display[0].catalogRow?.items)
        assertEquals(listOf(unknown, partial), display[1].catalogRow?.items)
        assertEquals(listOf(watched), display[2].catalogRow?.items)
        assertEquals(listOf(manual), display[3].catalogRow?.items)
        assertEquals(setOf(CollectionWatchedFilter.WATCHED, CollectionWatchedFilter.UNWATCHED), state.displayFilters())
        val explicit = state.copy(displayWatchFilter = CollectionWatchedFilter.ALL)
        assertEquals(setOf(CollectionWatchedFilter.ALL), explicit.displayFilters())
        val all = explicit.watchedDisplayTabs()
        assertEquals(row.items, all[0].catalogRow?.items)
        assertEquals(listOf(watched, unknown), all[2].catalogRow?.items)
        val incomplete = state.copy(displayWatchFilter = CollectionWatchedFilter.UNWATCHED).watchedDisplayTabs()
        assertEquals(listOf(unknown), incomplete[2].catalogRow?.items)
        assertEquals(listOf(partial, unknown, manual), incomplete[0].catalogRow?.items)
        assertEquals(CollectionWatchedFilter.WATCHED, state.folder?.sourceWatchedFilters?.get(source))
        assertEquals(true, display[0].catalogRow?.hasMore)
        assertEquals(row, state.tabs[0].catalogRow)
    }
    @Test fun externalDisplayIdentityNeverMergesAcrossOriginsOrAdmitsPortableRefs() {
        val a = item("provider:7")
        val first = CatalogRow("a","A","https://a.invalid","c","List",ContentType.MOVIE,items=listOf(a))
        val second = first.copy(addonId="b",addonBaseUrl="https://b.invalid",items=listOf(a.copy()))
        val merged = personalRoundRobinRows(listOf(first,second),emptyMap())
        assertEquals(2,merged.size)
        assertEquals(listOf("https://a.invalid","https://b.invalid"),merged.map { it.sourceAddonBaseUrl })
        assertNotEquals(personalIdentity(merged[0],emptyMap()),personalIdentity(merged[1],emptyMap()))
        assertEquals(1,personalRoundRobinRows(listOf(first,first),emptyMap()).size)
        assertNull(collectionTitleRef(merged[0]))
        assertNull(collectionTitleRef(item("tt7",ContentType.UNKNOWN)))
        assertNotEquals(personalIdentity(a,emptyMap()),personalIdentity(a.copy(),emptyMap()))
    }

    @Test fun externalUnknownDoesNotInheritAnotherProvidersWatchedEvidence() {
        val item = item("provider:7")
        val row = CatalogRow("a","A","https://a.invalid","c","List",ContentType.MOVIE,items=listOf(item))
        val key = com.nuvio.tv.ui.screens.home.homeItemStatusKey(item.id,item.apiType)
        val state = FolderDetailUiState(watchedFilterEnabled=true,
            personalFolderFilter=CollectionWatchedFilter.WATCHED,movieWatchedStatus=mapOf(key to true))
        assertTrue(state.personalDisplayRow(row).items.isEmpty())
        assertEquals(listOf(item),state.copy(personalFolderFilter=CollectionWatchedFilter.UNWATCHED).personalDisplayRow(row).items)
    }

    @Test fun aggregateUnionDoesNotConfuseExternalOrigins() {
        val item = item("provider:7")
        val first = CatalogRow("a","A","https://a.invalid","c","List",ContentType.MOVIE,items=listOf(item))
        val second = first.copy(addonId="b",addonBaseUrl="https://b.invalid",items=listOf(item.copy()))
        val merged = first.copy(items=personalRoundRobinRows(listOf(first,second),emptyMap()))
        val source = CollectionSourceIdentity("first")
        val state = FolderDetailUiState(watchedFilterEnabled=true,
            globalWatchedFilter=CollectionWatchedFilter.UNWATCHED,
            folder=CollectionFolder("f","F",sourceWatchedFilters=mapOf(source to CollectionWatchedFilter.WATCHED)),
            tabs=listOf(FolderTab("All",catalogRow=merged,isAllTab=true,isLoading=false),
                FolderTab("A",catalogRow=first,filterSource=source,isLoading=false),
                FolderTab("B",catalogRow=second,isLoading=false)))
        assertEquals(listOf("https://b.invalid"),state.watchedDisplayTabs().first().catalogRow?.items?.map { it.sourceAddonBaseUrl })
    }

    @Test fun declaredAddonIdentityRequiresOneExactMatch() {
        fun addon(id: String, active: Boolean = true): Addon {
            val value = io.mockk.mockk<Addon>()
            io.mockk.every { value.id } returns id
            io.mockk.every { value.isActive } returns active
            return value
        }
        val a = addon("a")
        val b = addon("b")
        assertSame(a,declaredCollectionAddon(listOf(a,b),"a"))
        assertNull(declaredCollectionAddon(listOf(b),"a"))
        assertNull(declaredCollectionAddon(listOf(a,addon("a")),"a"))
        assertNull(declaredCollectionAddon(listOf(addon("a",false)),"a"))
        assertSame(a,declaredCollectionAddon(listOf(a,addon("a",false)),"a"))
    }
    @Test fun paginationRequiresExactOriginAndQueryButNotPageNumber() {
        val base = CatalogRow("a","A","https://a.invalid","c","List",ContentType.MOVIE,
            items=listOf(item("tt7")),extraArgs=mapOf("genre" to "Comedy"))
        assertTrue(sameCollectionPageOrigin(base,base.copy(currentPage=2,nextSkip=100)))
        assertFalse(sameCollectionPageOrigin(base,base.copy(addonId="b")))
        assertFalse(sameCollectionPageOrigin(base,base.copy(addonBaseUrl="https://b.invalid")))
        assertFalse(sameCollectionPageOrigin(base,base.copy(catalogId="different")))
        assertFalse(sameCollectionPageOrigin(base,base.copy(type=ContentType.SERIES,rawType="series")))
        assertFalse(sameCollectionPageOrigin(base,base.copy(extraArgs=mapOf("genre" to "Drama"))))
    }
    @Test fun localCollectionSearchRespectsVisibleSnapshotAndReportsPartialCoverage() = kotlinx.coroutines.runBlocking {
        val title = item("tt7").copy(name="Cafe")
        val other = item("tt8").copy(name="Other")
        val row = CatalogRow("a","A","https://a.invalid","c","List",ContentType.MOVIE,items=listOf(title,other),hasMore=true)
        val tabs = listOf(FolderTab("A",catalogRow=row,isLoading=false))
        val result = collectionLocalSearch(tabs,emptyMap(),"cafe")
        assertEquals(listOf(title to "https://a.invalid"),result.items)
        assertTrue(result.limited)
        assertTrue(collectionLocalSearch(tabs,emptyMap(),"absent").items.isEmpty())
        assertTrue(collectionLocalSearch(tabs.map { it.copy(isLoading=true) },emptyMap(),"cafe").items.isEmpty())
    }
    @Test fun locationIntentRequiresCurrentOwnerAndProvenDestination() {
        val owner = PersonalCollectionOwner(1,7L)
        val title = requireNotNull(collectionTitleRef(item("tt7")))
        val destination = PersonalCollectionDestination("c","f","C / F",true,false)
        val picker = PersonalCollectionPicker(owner,title,listOf(destination),pending=false)
        val request = requireNotNull(personalCollectionLocation(picker,destination,owner))
        assertEquals(request,PersonalCollectionLocation.parse(request.payload()))
        val bound = request.copy(owner = owner.copy(identityTag = "a".repeat(64)))
        assertEquals(bound, PersonalCollectionLocation.parse(bound.payload()))
        org.junit.Assert.assertNotEquals(bound, PersonalCollectionLocation.parse(bound.payload().dropLast(1)))
        assertNull(PersonalCollectionLocation.parse(bound.payload().apply { this[7] = "invalid" }))
        assertNull(personalCollectionLocation(picker,destination,owner.copy(revision=8L)))
        assertNull(personalCollectionLocation(picker.copy(pending=true),destination,owner))
        assertNull(personalCollectionLocation(picker,destination.copy(folderId="other"),owner))
        assertNull(PersonalCollectionLocation.parse(request.payload().apply { this[4]="addon:unproven" }))
        assertNull(PersonalCollectionLocation.parse(request.payload().dropLast(1)))
    }

    @Test fun locateUsesTypedAliasAndReportsHiddenWithoutReturningHiddenMetadata() = kotlinx.coroutines.runBlocking {
        val movie = item("tt7")
        val series = item("tmdb:7",ContentType.SERIES)
        val ref = requireNotNull(collectionTitleRef(item("tmdb:7")))
        val row = CatalogRow("a","A","https://a.invalid","c","List",ContentType.MOVIE,items=listOf(movie,series),hasMore=false)
        val raw = listOf(FolderTab("A",catalogRow=row,isLoading=false))
        val aliases = mapOf("7:movie" to "tt7")
        val found = locateCollectionTitle(raw,raw,ref,aliases)
        assertEquals(CollectionLocationStatus.FOUND,found.status)
        assertEquals(movie,found.item)
        val visible = listOf(raw.first().copy(catalogRow=row.copy(items=listOf(series))))
        val hidden = locateCollectionTitle(raw,visible,ref,aliases)
        assertEquals(CollectionLocationStatus.FILTERED,hidden.status)
        assertNull(hidden.item)
        assertNull(hidden.origin)
        val partial = listOf(raw.first().copy(catalogRow=row.copy(items=listOf(series),hasMore=true)))
        assertEquals(CollectionLocationStatus.PARTIAL,locateCollectionTitle(partial,partial,ref,aliases).status)
        assertEquals(CollectionLocationStatus.NOT_LOADED,locateCollectionTitle(visible,visible,ref,aliases).status)
    }

    @Test fun loadedResultOrderingIsStableAndDoesNotChangeSource() {
        val a = item("tt7").copy(name="Z",imdbRating=null,releaseInfo=null)
        val b = item("tt8").copy(name="A",imdbRating=8f,releaseInfo="2020")
        val c = item("tt9").copy(name="B",imdbRating=8f,releaseInfo="2023")
        val original = listOf(a,b,c).map { it to "origin" }
        val result = CollectionLocalSearchResult(original,true)
        val folder = CollectionFolder("f","F",manualTitles=listOf(CollectionManualTitle(requireNotNull(collectionTitleRef(c)),10L)))
        assertSame(result,result.ordered(CollectionLoadedOrder.ORIGINAL,folder,emptyMap()))
        assertEquals(listOf(b,c,a),result.ordered(CollectionLoadedOrder.ALPHABETICAL,folder,emptyMap()).items.map { it.first })
        assertEquals(listOf(b,c,a),result.ordered(CollectionLoadedOrder.RATING,folder,emptyMap()).items.map { it.first })
        assertEquals(listOf(c,b,a),result.ordered(CollectionLoadedOrder.RELEASE,folder,emptyMap()).items.map { it.first })
        assertEquals(listOf(c,a,b),result.ordered(CollectionLoadedOrder.RECENT,folder,emptyMap()).items.map { it.first })
        assertEquals(original,result.items)
        assertTrue(result.ordered(CollectionLoadedOrder.RECENT,folder,emptyMap()).limited)
    }
    @Test fun explicitFolderOrderOnlyChangesPersonalPresentationAfterFiltering() {
        val a = item("tt7").copy(name="Z")
        val b = item("tt8").copy(name="A")
        val row = CatalogRow("a","A","https://a.invalid","c","List",ContentType.MOVIE,
            items=listOf(a,b),nextSkip=100,hasMore=true)
        val folder = CollectionFolder("f","F",loadedTitleOrder=CollectionLoadedOrder.ALPHABETICAL)
        val state = FolderDetailUiState(personalOwner=PersonalCollectionOwner(1,7L),folder=folder)
        assertEquals(listOf(b,a),state.personalDisplayRow(row).items)
        assertEquals(100,state.personalDisplayRow(row).nextSkip)
        assertEquals(listOf(a,b),row.items)
        assertEquals(row,state.copy(personalOwner=null,watchedFilterEnabled=true).personalDisplayRow(row))
        assertEquals(row,state.copy(folder=folder.copy(loadedTitleOrder=null)).personalDisplayRow(row))
        assertEquals(row.copy(isLoading=true),state.personalDisplayRow(row.copy(isLoading=true)))
        val tabs=listOf(FolderTab("All",catalogRow=row,isAllTab=true,isLoading=false),
            FolderTab("A",catalogRow=row,isLoading=false))
        assertEquals(listOf(b,a),state.copy(tabs=tabs).watchedDisplayTabs().first().catalogRow?.items)
    }
    @Test fun manualDraftKeepsHiddenSlotsAndStableAutomaticRemainder() {
        val a=item("tt7").copy(name="A")
        val hidden=item("tt8").copy(name="Hidden")
        val b=item("tt9").copy(name="B")
        val auto=item("tt10")
        val entries=listOf(a,hidden,b).mapIndexed { i,v -> CollectionManualTitle(requireNotNull(collectionTitleRef(v)),i.toLong()) }
        val folder=CollectionFolder("f","F",manualTitles=entries,loadedTitleOrder=CollectionLoadedOrder.MANUAL)
        val row=CatalogRow("danplus-personal","DanPlus","","c","List",ContentType.MOVIE,items=listOf(b,a),hasMore=false)
        val state=FolderDetailUiState(personalOwner=PersonalCollectionOwner(1,7L),folder=folder,
            tabs=listOf(FolderTab("Personal",catalogRow=row,isPersonalTab=true,isLoading=false)))
        val draft=requireNotNull(state.manualCollectionOrderDraft())
        assertEquals(listOf(entries[0].ref,entries[2].ref),draft.movable)
        assertEquals(listOf(entries[2].ref,entries[1].ref,entries[0].ref),draft.permutation(draft.movable.reversed()))
        assertTrue(runCatching { draft.permutation(listOf(entries[0].ref,entries[0].ref)) }.isFailure)
        assertEquals(listOf(a,b),state.personalDisplayRow(row).items)
        val mixed=row.copy(items=listOf(auto,b,a))
        assertEquals(listOf(a,b,auto),state.personalDisplayRow(mixed).items)
        assertEquals(listOf(auto,b,a),mixed.items)
        assertNull(state.copy(personalOwner=null).manualCollectionOrderDraft())
    }
    @Test fun unavailableCatalogCannotClaimCompleteSearchCoverage() = kotlinx.coroutines.runBlocking {
        val row=CatalogRow("a","A","https://a.invalid","c","List",ContentType.MOVIE,items=emptyList(),hasMore=false)
        val good=FolderTab("A",catalogRow=row,isLoading=false)
        assertFalse(collectionLocalSearch(listOf(good),emptyMap(),"x").limited)
        assertTrue(collectionLocalSearch(listOf(good.copy(error="unavailable")),emptyMap(),"x").limited)
        assertTrue(collectionLocalSearch(listOf(good.copy(catalogRow=null)),emptyMap(),"x").limited)
    }
    @Test fun pureManualReorderingDoesNotChangeMetadataMembership() {
        val a=CollectionManualTitle(requireNotNull(collectionTitleRef(item("tt7"))),1L)
        val b=CollectionManualTitle(requireNotNull(collectionTitleRef(item("tt8"))),2L)
        assertTrue(sameManualTitleMembership(listOf(a,b),listOf(b,a)))
        assertFalse(sameManualTitleMembership(listOf(a,b),listOf(a,a)))
        assertFalse(sameManualTitleMembership(listOf(a,b),listOf(a,b.copy(addedAtMillis=3L))))
    }
    @Test fun temporaryRevealOnlyForWatchedFilterAndExactOwnedTitle() {
        val title=item("tt7")
        val owner=PersonalCollectionOwner(1,7L)
        val ref=requireNotNull(collectionTitleRef(title))
        val request=PersonalCollectionLocation(owner,"c","f",ref)
        val row=CatalogRow("a","A","https://a.invalid","c","List",ContentType.MOVIE,items=listOf(title))
        val tab=FolderTab("A",catalogRow=row,isLoading=false)
        val key=com.nuvio.tv.ui.screens.home.homeItemStatusKey(title.id,title.apiType)
        val folder=CollectionFolder("f","F",manualTitles=listOf(CollectionManualTitle(ref,123L)))
        val state=FolderDetailUiState(personalOwner=owner,folder=folder,watchedFilterEnabled=true,
            globalWatchedFilter=CollectionWatchedFilter.UNWATCHED,movieWatchedStatus=mapOf(key to true),tabs=listOf(tab))
        assertEquals(title,watchedFilterReveal(state,request)?.item)
        assertEquals("https://a.invalid",watchedFilterReveal(state,request)?.origin)
        assertEquals(123L,state.manualAddedAt(title))
        assertNull(state.manualAddedAt(item("tt8")))
        assertNull(watchedFilterReveal(state.copy(personalOwner=null),request))
        assertNull(watchedFilterReveal(state.copy(watchedFilterFailed=true),request))
        assertNull(watchedFilterReveal(state.copy(globalWatchedFilter=CollectionWatchedFilter.ALL),request))
        assertNull(watchedFilterReveal(state.copy(folder=folder.copy(excludedAutomaticTitles=listOf(ref))),request))
        assertNull(watchedFilterReveal(state.copy(tabs=listOf(tab.copy(error="failed"))),request))
        assertNull(watchedFilterReveal(state,request.copy(owner=owner.copy(revision=8L))))
        assertNull(watchedFilterReveal(state,request.copy(folderId="other")))
        assertNull(watchedFilterReveal(state,request.copy(title=requireNotNull(collectionTitleRef(item("tt7",ContentType.SERIES))))))
        assertEquals(listOf(title),row.items)
    }
    @Test fun explicitSearchPaginationIsBoundedAndNeverFansOut() {
        val source=AddonCatalogCollectionSource("a","movie","c")
        val row=CatalogRow("a","A","https://a.invalid","c","List",ContentType.MOVIE,
            items=listOf(item("tt7")),hasMore=true,currentPage=2,nextSkip=100)
        val a=FolderTab("A",source=source,catalogRow=row,isLoading=false)
        val b=a.copy(label="B",source=source.copy(catalogId="other"),catalogRow=row.copy(catalogId="other",currentPage=1))
        val aggregate=a.copy(isAllTab=true)
        assertEquals(2,nextCollectionSearchPage(listOf(aggregate,a,b),3))
        assertNull(nextCollectionSearchPage(listOf(a,b),0))
        assertNull(nextCollectionSearchPage(listOf(a,b.copy(catalogRow=b.catalogRow?.copy(isLoading=true))),3))
        assertEquals(0,nextCollectionSearchPage(listOf(a,b.copy(error="failed")),1))
        assertNull(nextCollectionSearchPage(listOf(aggregate,a.copy(isPersonalTab=true)),3))
        assertTrue(collectionSourcePageCurrent(a,a.copy(catalogRow=row.copy(isLoading=true)),true))
        assertFalse(collectionSourcePageCurrent(a,b,true))
        assertFalse(collectionSourcePageCurrent(a,a.copy(catalogRow=row.copy(currentPage=3)),true))
        assertFalse(collectionSourcePageCurrent(a,a.copy(catalogRow=row.copy(nextSkip=200)),true))
        assertFalse(collectionSourcePageCurrent(a,null,true))
    }
}
