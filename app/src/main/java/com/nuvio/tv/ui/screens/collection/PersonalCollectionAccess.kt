package com.nuvio.tv.ui.screens.collection

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.ratinglimit.RatingLimitGate
import com.nuvio.tv.core.tmdb.TmdbIdStore
import com.nuvio.tv.data.local.CollectionsDataStore
import com.nuvio.tv.data.local.CollectionPersonalEdit
import com.nuvio.tv.domain.model.*
import com.nuvio.tv.domain.repository.MetaRepository
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.withContext

data class PersonalCollectionOwner(val id: Int, val revision: Long, val identityTag: String? = null)

// The locate request travels in SavedStateHandle. Keep the server ID out of it.
private fun personalIdentityTag(stableId: String?): String? = stableId?.let {
    java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }
}
data class PersonalCollectionDestination(
    val collectionId: String, val folderId: String, val label: String, val manuallyAdded: Boolean,
    val automaticCoverageUnknown: Boolean,
    val automaticallyPresent: Boolean = false,
    val automaticallyExcluded: Boolean = false
)

internal data class PersonalCollectionEvidence(
    val owner: PersonalCollectionOwner, val collectionId: String, val folderId: String,
    val sources: List<CollectionSource>, val observed: List<CollectionTitleRef>
)

/** Positive evidence only: even a loaded catalog may have omitted titles or unresolved IDs. */
internal fun personalDestination(
    owner: PersonalCollectionOwner, collectionId: String, collectionTitle: String, folder: CollectionFolder,
    ref: CollectionTitleRef, aliases: Map<String, String>, evidence: PersonalCollectionEvidence?
): PersonalCollectionDestination {
    val observed = evidence?.takeIf {
        folder.sources.isNotEmpty() && it.owner == owner && it.collectionId == collectionId && it.folderId == folder.id && it.sources == folder.sources
    }?.observed.orEmpty()
    val automatic = CollectionPersonalTitles.merge(emptyList(), observed, folder.excludedAutomaticTitles, aliases)
    val present = CollectionPersonalTitles.presence(ref, folder.manualTitles, automatic,
        coverageComplete = folder.sources.isEmpty(), aliases = aliases)
    val auto = present == CollectionTitlePresence.AUTOMATIC || present == CollectionTitlePresence.BOTH
    return PersonalCollectionDestination(collectionId, folder.id, collectionTitle + " / " + folder.title,
        present == CollectionTitlePresence.MANUAL || present == CollectionTitlePresence.BOTH,
        folder.sources.isNotEmpty() && !auto, auto,
        folder.sources.isNotEmpty() && folder.excludedAutomaticTitles.any {
            CollectionPersonalTitles.canonical(it,aliases)==CollectionPersonalTitles.canonical(ref,aliases)
        })
}

internal data class ConfirmedPersonalCollectionBadge(val label: String, val location: PersonalCollectionLocation)

data class PersonalCollectionPicker(
    val owner: PersonalCollectionOwner, val title: CollectionTitleRef,
    val destinations: List<PersonalCollectionDestination> = emptyList(),
    val pending: Boolean = true, val failed: Boolean = false,
    val confirmedEdit: PersonalCollectionDestination? = null,
    val creationTargets: List<Pair<String,String>> = emptyList(),
    val creationReady: Boolean = false,
    val confirmedAutomaticEdit: PersonalCollectionDestination? = null
)

internal fun collectionTitleRef(item: MetaPreview): CollectionTitleRef? {
    val type = when (item.type) {
        ContentType.MOVIE -> "movie"
        ContentType.SERIES, ContentType.TV -> "series"
        else -> return null
    }
    // Only recognized title IDs. Do not infer identity from names or bare numeric addon IDs.
    return when {
        item.id.startsWith("tt") -> CollectionTitleRef.create("imdb", type, item.id)
        item.id.startsWith("tmdb:") -> CollectionTitleRef.create("tmdb", type, item.id.removePrefix("tmdb:"))
        else -> null
    }
}

internal fun collectionWatchEvidence(watched: Boolean, knownIncomplete: Boolean): CollectionTitleWatchState =
    when {
        watched -> CollectionTitleWatchState.WATCHED
        knownIncomplete -> CollectionTitleWatchState.UNWATCHED
        else -> CollectionTitleWatchState.UNKNOWN
    }

/** Reuses the existing collection store, identity cache and metadata repository. */
class PersonalCollectionAccess @Inject constructor(
    private val profiles: ProfileManager,
    private val ratings: RatingLimitGate,
    private val store: CollectionsDataStore,
    private val ids: TmdbIdStore,
    private val meta: MetaRepository
) {
    internal val changes = combine(profiles.activeProfileId, profiles.activeProfileReady,
        profiles.profileSelectionRevision, ratings.limits, profiles.profiles) { _, _, _, _, _ -> Unit }

    // Restricted profiles remain on the previous UI until end-to-end classification is proven.
    internal fun owner(): PersonalCollectionOwner? {
        val owner = store.captureCollectionOwner() ?: return null
        if (ratings.limitFor(owner.profileId) != null || !store.collectionOwnerCurrent(owner)) return null
        return PersonalCollectionOwner(owner.profileId, owner.selectionRevision, personalIdentityTag(owner.stableId))
    }

    private fun requireOwner(owner: PersonalCollectionOwner) { check(this.owner() == owner) }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal fun confirmedBadges(ref: CollectionTitleRef): Flow<List<ConfirmedPersonalCollectionBadge>> =
        changes.flatMapLatest {
            val captured = owner()
            if (captured == null || !com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED)
                flowOf(emptyList<ConfirmedPersonalCollectionBadge>())
            else store.collectionsForProfile(captured.id).map {
                val destinations = destinations(captured, ref)
                val picker = PersonalCollectionPicker(captured, ref, destinations, pending = false)
                destinations.mapNotNull { destination ->
                    personalCollectionLocation(picker, destination, owner())?.let {
                        ConfirmedPersonalCollectionBadge(destination.label, it)
                    }
                }
            }.onStart { emit(emptyList()) }.catch { emit(emptyList()) }
        }

    internal suspend fun revalidateBadge(badge: ConfirmedPersonalCollectionBadge): PersonalCollectionLocation? {
        if (!com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED) return null
        val request = badge.location
        if (owner() != request.owner) return null
        val current = destinations(request.owner, request.title)
        val exact = current.singleOrNull { it.collectionId == request.collectionId && it.folderId == request.folderId } ?: return null
        return personalCollectionLocation(PersonalCollectionPicker(request.owner, request.title, current, pending = false), exact, owner())
    }

    internal suspend fun aliases(owner: PersonalCollectionOwner): Map<String, String> {
        requireOwner(owner)
        val aliases = withContext(Dispatchers.IO) { ids.load().toMap() }
        requireOwner(owner)
        return aliases
    }

    internal suspend fun creationSession(owner: PersonalCollectionOwner): com.nuvio.tv.data.local.CollectionEditorSession {
        requireOwner(owner)
        val captured = requireNotNull(store.captureCollectionOwner())
        check(captured.profileId == owner.id && captured.selectionRevision == owner.revision)
        return store.openEditor(captured).also { requireOwner(owner) }
    }

    internal suspend fun changeAutomaticExclusion(picker: PersonalCollectionPicker,
        session: com.nuvio.tv.data.local.CollectionEditorSession, destination: PersonalCollectionDestination,
        exclude: Boolean, evidence: PersonalCollectionEvidence?, stillCurrent: () -> Boolean): Pair<String,String> {
        check(com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED)
        requireOwner(picker.owner)
        check(session.owner.profileId == picker.owner.id && session.owner.selectionRevision == picker.owner.revision &&
            destination in picker.destinations)
        val collection = session.collections.single { it.id==destination.collectionId }
        val folder = collection.folders.single { it.id==destination.folderId }
        val aliases = aliases(picker.owner)
        val current = personalDestination(picker.owner,collection.id,collection.title,folder,picker.title,aliases,evidence)
        check(current==destination && current.automaticallyExcluded != exclude &&
            (!exclude || current.automaticallyPresent)) { "Automatic membership unverified" }
        check(store.setPersonalAutomaticExclusion(session,collection.id,folder.id,picker.title,
            current.automaticallyExcluded,exclude,aliases) { this.owner()==picker.owner && stillCurrent() })
        return collection.id to folder.id
    }

    internal suspend fun createDestination(picker: PersonalCollectionPicker,
        session: com.nuvio.tv.data.local.CollectionEditorSession, collectionId: String?, collectionName: String,
        folderName: String, stillCurrent: () -> Boolean): Pair<String,String> {
        check(com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED)
        requireOwner(picker.owner)
        check(session.owner.profileId == picker.owner.id && session.owner.selectionRevision == picker.owner.revision)
        return store.createPersonalDestination(session,collectionId,collectionName,folderName,picker.title,
            System.currentTimeMillis()) { this.owner() == picker.owner && stillCurrent() }
    }

    internal suspend fun destinations(owner: PersonalCollectionOwner, ref: CollectionTitleRef,
                                      evidence: PersonalCollectionEvidence? = null,
                                      session: com.nuvio.tv.data.local.CollectionEditorSession? = null): List<PersonalCollectionDestination> {
        requireOwner(owner)
        val aliases = withContext(Dispatchers.IO) { ids.load().toMap() }
        if (session != null) check(session.owner.profileId == owner.id && session.owner.selectionRevision == owner.revision)
        val collections = session?.collections ?: store.getCollections(owner.id)
        requireOwner(owner)
        return collections.flatMap { collection -> collection.folders.map { folder ->
            personalDestination(owner, collection.id, collection.title, folder, ref, aliases, evidence)
        } }
    }

    internal suspend fun toggle(picker: PersonalCollectionPicker, destination: PersonalCollectionDestination,
        session: com.nuvio.tv.data.local.CollectionEditorSession, stillCurrent: () -> Boolean) {
        check(com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED)
        check(personalIdentityTag(session.owner.stableId) == picker.owner.identityTag)
        requireOwner(picker.owner)
        // A stale toggle cannot invert a newer edit. The operation is explicit and idempotent.
        check(destination in picker.destinations)
        val edit = if (destination.manuallyAdded) CollectionPersonalEdit.Remove(picker.title)
            else CollectionPersonalEdit.Add(picker.title, System.currentTimeMillis())
        check(store.editPersonalTitles(picker.owner.id, picker.owner.revision, destination.collectionId,
            destination.folderId, edit, session) { this.owner() == picker.owner && stillCurrent() })
        requireOwner(picker.owner)
        // Remote sync deliberately held until old-client compatibility is homologated.
    }

    internal suspend fun setFilter(owner: PersonalCollectionOwner, collectionId: String, folderId: String?,
                                   filter: CollectionWatchedFilter?) {
        requireOwner(owner)
        store.editPersonalTitles(owner.id, owner.revision, collectionId, folderId, CollectionPersonalEdit.SetFilter(filter)) { this.owner() == owner }
        requireOwner(owner)
    }

    internal suspend fun previews(owner: PersonalCollectionOwner, folder: CollectionFolder): List<MetaPreview> {
        requireOwner(owner)
        val aliases = withContext(Dispatchers.IO) { ids.load().toMap() }
        val refs = CollectionPersonalTitles.merge(folder.manualTitles, emptyList(), emptyList(), aliases)
        val result = mutableListOf<MetaPreview>()
        for (ref in refs) {
            requireOwner(owner)
            val type = ref.mediaType.toApiString()
            val id = when (ref.namespace) {
                "imdb" -> ref.id
                "tmdb" -> aliases[ref.id + ":" + (if (type == "movie") "movie" else "tv")]
                    ?.takeIf { CollectionTitleRef.create("imdb", type, it) != null } ?: "tmdb:" + ref.id
                else -> continue // addon-specific resolution is not yet homologated.
            }
            val resolved = meta.getMetaFromAllAddons(type, id).first { it !is NetworkResult.Loading }
            val item = (resolved as? NetworkResult.Success)?.data ?: continue
            requireOwner(owner)
            if (item.type != ref.mediaType && !(ref.mediaType == ContentType.SERIES && item.type == ContentType.TV)) continue
            if (item.id != id && item.imdbId != id) continue
            result += MetaPreview(id = id, type = ref.mediaType, name = item.name,
                poster = item.poster, posterShape = item.posterShape, background = item.background,
                logo = item.logo, description = item.description, releaseInfo = item.releaseInfo,
                imdbRating = item.imdbRating, genres = item.genres, runtime = item.runtime,
                ageRating = item.ageRating, imdbId = item.imdbId, landscapePoster = item.landscapePoster)
        }
        requireOwner(owner)
        return result
    }
}

/** Only typed canonical IDs are portable. External origin is transient display provenance,
 * never a persisted namespace or evidence that the title can be resolved. */
private class UnresolvedCollectionIdentity(private val item: MetaPreview) {
    override fun equals(other: Any?): Boolean = other is UnresolvedCollectionIdentity && item === other.item
    override fun hashCode(): Int = System.identityHashCode(item)
    override fun toString(): String = "UnresolvedCollectionIdentity"
}
private data class ScopedCollectionDisplayIdentity(val type: String, val id: String, private val origin: String) {
    override fun toString(): String = "ScopedCollectionDisplayIdentity"
}

internal fun personalIdentity(item: MetaPreview, aliases: Map<String, String>): Any =
    collectionTitleRef(item)?.let { CollectionPersonalTitles.canonical(it, aliases) }
        ?: item.sourceAddonBaseUrl?.takeIf { it.isNotBlank() }?.let { ScopedCollectionDisplayIdentity(item.apiType, item.id, it) }
        ?: UnresolvedCollectionIdentity(item)

internal fun collectionOriginItems(row: CatalogRow): List<MetaPreview> = row.items.map { item ->
    if (collectionTitleRef(item) == null && item.sourceAddonBaseUrl.isNullOrBlank() && row.addonBaseUrl.isNotBlank())
        item.copy(sourceAddonBaseUrl = row.addonBaseUrl) else item
}

internal fun personalRoundRobinRows(rows: List<CatalogRow>, aliases: Map<String, String>): List<MetaPreview> {
    val lists = rows.map(::collectionOriginItems)
    val seen = hashSetOf<Any>()
    return buildList {
        for (i in 0 until (lists.maxOfOrNull { it.size } ?: 0)) {
            for (list in lists) {
                val item = list.getOrNull(i) ?: continue
                if (seen.add(personalIdentity(item, aliases))) add(item)
            }
        }
    }
}

/** An ambiguous or missing declared addon cannot be silently replaced in a protected destination. */
internal fun declaredCollectionAddon(addons: List<Addon>, id: String): Addon? =
    addons.singleOrNull { it.id == id && it.isActive }

internal fun sameCollectionPageOrigin(expected: CatalogRow, actual: CatalogRow): Boolean =
    expected.addonId == actual.addonId && expected.addonBaseUrl == actual.addonBaseUrl &&
        expected.catalogId == actual.catalogId && catalogTypesMatch(expected.apiType, actual.apiType) &&
        expected.extraArgs == actual.extraArgs


internal fun personalAutomaticRow(row: CatalogRow, folder: CollectionFolder?, aliases: Map<String, String>): CatalogRow {
    if (folder == null || folder.excludedAutomaticTitles.isEmpty()) return row
    val hidden = folder.excludedAutomaticTitles.mapTo(hashSetOf()) { CollectionPersonalTitles.canonical(it, aliases) }
    return row.copy(items = row.items.filterNot { item ->
        collectionTitleRef(item)?.let { CollectionPersonalTitles.canonical(it, aliases) in hidden } == true
    })
}

/** Recent explicit inclusions first; keep previous automatic order and use current metadata. */
internal fun personalMergedItems(
    existing: List<MetaPreview>, manual: List<MetaPreview>, automatic: List<MetaPreview>, aliases: Map<String, String>
): List<MetaPreview> {
    fun key(item: MetaPreview) = personalIdentity(item, aliases)
    val personal = manual.distinctBy(::key)
    val used = personal.mapTo(hashSetOf(), ::key)
    val current = automatic.distinctBy(::key).associateBy(::key)
    val stable = existing.mapNotNull { current[key(it)] }.filter { used.add(key(it)) }
    return personal + stable + automatic.filter { used.add(key(it)) }
}

internal fun FolderDetailUiState.personalDisplayRow(
    row: CatalogRow,
    automatic: Boolean = false,
    source: CollectionSourceIdentity? = null,
    placeholder: Boolean = row.isLoading
): CatalogRow {
    if ((!watchedFilterEnabled && personalOwner == null) || placeholder) return row
    val visibleRow = if (automatic && personalOwner != null) personalAutomaticRow(row, folder, personalAliases) else row
    val filter = displayWatchFilter ?: CollectionPersonalTitles.effectiveFilter(
        globalWatchedFilter, personalCollectionFilter, personalFolderFilter,
        source?.let { folder?.sourceWatchedFilters?.get(it) }
    )
    if (filter == CollectionWatchedFilter.ALL) return orderedPersonalRow(visibleRow)
    return orderedPersonalRow(visibleRow.copy(items = visibleRow.items.filter { item ->
        val key = com.nuvio.tv.ui.screens.home.homeItemStatusKey(item.id, item.apiType)
        val evidence = if (collectionTitleRef(item) == null) CollectionTitleWatchState.UNKNOWN
            else collectionWatchEvidence(movieWatchedStatus[key] == true, key in personalIncompleteKeys)
        CollectionPersonalTitles.visible(filter, evidence)
    }))
}

/** The aggregate keeps its existing order and includes a title if any contributing list shows it. */
/** A mixed inherited selection is a label only, never a fourth writable option. */
internal fun FolderDetailUiState.displayFilters(): Set<CollectionWatchedFilter> {
    displayWatchFilter?.let { return setOf(it) }
    val inherited = personalFolderFilter ?: personalCollectionFilter ?: globalWatchedFilter
    return tabs.asSequence().filterNot { it.isAllTab }.map { tab ->
        tab.filterSource?.let { folder?.sourceWatchedFilters?.get(it) } ?: inherited
    }.toSet().ifEmpty { setOf(inherited) }
}

internal fun FolderDetailUiState.watchedDisplayTabs(): List<FolderTab> {
    if (!watchedFilterEnabled && personalOwner == null) return tabs
    val displayed = tabs.map { tab ->
        val row = tab.catalogRow ?: return@map tab
        if (tab.isAllTab) return@map tab
        tab.copy(catalogRow = personalDisplayRow(row, automatic = !tab.isPersonalTab, source = tab.filterSource,
            placeholder = tab.isLoading && row.isLoading))
    }
    val visible = displayed.asSequence().filterNot { it.isAllTab || it.isLoading }.flatMap { tab ->
        tab.catalogRow?.let(::collectionOriginItems).orEmpty().asSequence()
    }.map { personalIdentity(it, personalAliases) }.toHashSet()
    return displayed.map { tab ->
        val row = tab.catalogRow
        if (!tab.isAllTab || row == null) tab
        else tab.copy(catalogRow = orderedPersonalRow(row.copy(items = row.items.filter { personalIdentity(it, personalAliases) in visible })))
    }
}

internal data class CollectionLocalSearchResult(val items: List<Pair<MetaPreview,String>>, val limited: Boolean)

/** Search only visible loaded rows; never fetch or expose hidden titles. */
internal suspend fun collectionLocalSearch(tabs: List<FolderTab>, aliases: Map<String,String>, query: String): CollectionLocalSearchResult {
    val normalized = scoutNormalizedName(query.take(120))
    if (normalized.isBlank()) return CollectionLocalSearchResult(emptyList(),false)
    val context = kotlinx.coroutines.currentCoroutineContext()
    val sources = tabs.filterNot { it.isAllTab || it.isLoading }.mapNotNull { it.catalogRow }
    val seen = hashSetOf<Any>()
    val found = mutableListOf<Pair<MetaPreview,String>>()
    var scanned = 0
    val limited = tabs.any { !it.isAllTab && (it.isLoading || it.error != null ||
        it.catalogRow == null || it.catalogRow.hasMore || it.catalogRow.isLoading) }
    for (row in sources) {
        for (item in row.items) {
            context.ensureActive()
            if (++scanned > 5000 || found.size >= 100) return CollectionLocalSearchResult(found,true)
            if (normalized in scoutNormalizedName(item.name) || item.id.equals(query.trim(),ignoreCase=true)) {
                val origin = item.sourceAddonBaseUrl?.takeIf { it.isNotBlank() } ?: row.addonBaseUrl
                val scoped = if (collectionTitleRef(item)==null && item.sourceAddonBaseUrl.isNullOrBlank() && origin.isNotBlank())
                    item.copy(sourceAddonBaseUrl=origin) else item
                if (seen.add(personalIdentity(scoped,aliases))) found += scoped to origin
            }
        }
    }
    return CollectionLocalSearchResult(found,limited)
}

/** One explicit navigation intent; never a change to the collection or its source order. */
data class PersonalCollectionLocation(val owner: PersonalCollectionOwner, val collectionId: String,
    val folderId: String, val title: CollectionTitleRef) {
    internal fun payload(): ArrayList<String> = arrayListOf(owner.id.toString(),owner.revision.toString(),
        collectionId,folderId,title.namespace,title.mediaType.toApiString(),title.id).apply {
            owner.identityTag?.let { add(it) }
        }
    internal companion object {
        fun parse(values: List<String>): PersonalCollectionLocation? {
            if (values.size !in 7..8) return null
            val tag = values.getOrNull(7)
            if (tag != null && !tag.matches(Regex("[0-9a-f]{64}"))) return null
            val owner = PersonalCollectionOwner(values[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null,
                values[1].toLongOrNull()?.takeIf { it >= 0L } ?: return null, tag)
            if (values[2].length !in 1..512 || values[3].length !in 1..512 ||
                values[2].any(Char::isISOControl) || values[3].any(Char::isISOControl)) return null
            val ref = CollectionTitleRef.create(values[4],values[5],values[6]) ?: return null
            if (ref.namespace !in setOf("imdb","tmdb")) return null
            return PersonalCollectionLocation(owner,values[2],values[3],ref)
        }
    }
}

internal val LocalPersonalCollectionOpen =
    androidx.compose.runtime.staticCompositionLocalOf<((PersonalCollectionLocation) -> Unit)?> { null }

internal fun personalCollectionLocation(picker: PersonalCollectionPicker, destination: PersonalCollectionDestination,
    current: PersonalCollectionOwner?): PersonalCollectionLocation? {
    if (picker.pending || picker.failed || picker.owner != current || destination !in picker.destinations ||
        (!destination.manuallyAdded && !destination.automaticallyPresent)) return null
    return PersonalCollectionLocation.parse(PersonalCollectionLocation(picker.owner,destination.collectionId,
        destination.folderId,picker.title).payload())
}

internal enum class CollectionLocationStatus { FOUND, FILTERED, PARTIAL, NOT_LOADED }
internal data class CollectionLocationResult(val status: CollectionLocationStatus,
    val item: MetaPreview? = null, val origin: String? = null)

/** Search exact identity only in already loaded rows. Hidden rows are used only to detect a filter,
 * never returned as a result; no pagination or metadata requests are initiated here. */
internal suspend fun locateCollectionTitle(raw: List<FolderTab>, visible: List<FolderTab>,
    ref: CollectionTitleRef, aliases: Map<String,String>): CollectionLocationResult {
    val key = CollectionPersonalTitles.canonical(ref,aliases)
    val context = kotlinx.coroutines.currentCoroutineContext()
    var scanned = 0
    var bounded = false
    fun matches(item: MetaPreview) = collectionTitleRef(item)?.let { CollectionPersonalTitles.canonical(it,aliases) == key } == true
    for (tab in visible.filterNot { it.isAllTab || it.isLoading }) {
        val row = tab.catalogRow ?: continue
        for (item in row.items) {
            context.ensureActive()
            if (++scanned > 5000) { bounded = true; break }
            if (matches(item)) return CollectionLocationResult(CollectionLocationStatus.FOUND,item,
                item.sourceAddonBaseUrl?.takeIf { it.isNotBlank() } ?: row.addonBaseUrl)
        }
        if (bounded) break
    }
    if (!bounded) {
        scanned = 0
        for (tab in raw.filterNot { it.isAllTab || it.isLoading }) {
            val row = tab.catalogRow ?: continue
            for (item in row.items) {
                context.ensureActive()
                if (++scanned > 5000) { bounded = true; break }
                if (matches(item)) return CollectionLocationResult(CollectionLocationStatus.FILTERED)
            }
            if (bounded) break
        }
    }
    val partial = bounded || raw.any { !it.isAllTab && (it.isLoading || it.error != null ||
        it.catalogRow == null || it.catalogRow.hasMore || it.catalogRow.isLoading) }
    return CollectionLocationResult(if (partial) CollectionLocationStatus.PARTIAL else CollectionLocationStatus.NOT_LOADED)
}

/** Presentation-only sorting of the loaded search result. Missing values last, stable ties.
 * Original source order, official editorial order and persistent preferences are not changed. */
internal fun CollectionLocalSearchResult.ordered(order: CollectionLoadedOrder, folder: CollectionFolder?,
    aliases: Map<String,String>): CollectionLocalSearchResult {
    if (order == CollectionLoadedOrder.ORIGINAL) return this
    return copy(items=orderLoadedTitles(items,order,folder,aliases) { it.first })
}

internal fun vitrineYear(item: MetaPreview): Int? =
    item.releaseInfo?.trim()?.let { Regex("^([0-9]{4})(?:[^0-9]|$)").find(it) }
        ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1800..9999 }

private fun FolderDetailUiState.orderedPersonalRow(row: CatalogRow): CatalogRow {
    if (personalOwner == null || row.isLoading) return row
    val facet = vitrineFacets
    val items = row.items.filter { item ->
        (facet.genre == null || item.genres.any { it.equals(facet.genre, ignoreCase = true) }) &&
        (facet.year == null || vitrineYear(item) == facet.year) &&
        (facet.kind == "all" || (facet.kind == "movie" && item.apiType == "movie") ||
            (facet.kind == "series" && item.apiType in setOf("series", "tv")))
    }
    val ordered = when (facet.order) {
        VitrineOrder.SAVED -> orderLoadedTitles(items,folder?.loadedTitleOrder ?: CollectionLoadedOrder.ORIGINAL,folder,personalAliases) { it }
        VitrineOrder.PROVIDER -> items
        VitrineOrder.ADDED_ASC, VitrineOrder.ADDED_DESC -> {
            val dated = items.map { it to manualAddedAt(it) }
            if (facet.order == VitrineOrder.ADDED_ASC)
                dated.sortedBy { it.second ?: Long.MAX_VALUE }.map { it.first }
            else dated.sortedByDescending { it.second ?: Long.MIN_VALUE }.map { it.first }
        }
        VitrineOrder.NAME_ASC -> items.sortedBy { scoutNormalizedName(it.name) }
        VitrineOrder.NAME_DESC -> items.sortedByDescending { scoutNormalizedName(it.name) }
    }
    return row.copy(items = ordered)
}

private fun <T> orderLoadedTitles(items: List<T>, order: CollectionLoadedOrder, folder: CollectionFolder?,
    aliases: Map<String,String>, preview: (T) -> MetaPreview): List<T> {
    if (order == CollectionLoadedOrder.ORIGINAL || items.size < 2) return items
    val dates = if (order == CollectionLoadedOrder.RECENT) folder?.manualTitles.orEmpty().groupBy { CollectionPersonalTitles.canonical(it.ref,aliases) }
        .mapValues { (_, values) -> values.maxOf { it.addedAtMillis } } else emptyMap()
    val manualRanks = if (order == CollectionLoadedOrder.MANUAL) {
        val ranks = mutableMapOf<CollectionTitleRef,Int>()
        folder?.manualTitles.orEmpty().forEachIndexed { i, title ->
            ranks.putIfAbsent(CollectionPersonalTitles.canonical(title.ref,aliases),i)
        }
        ranks
    } else emptyMap()
    fun recent(item: MetaPreview): Long? = collectionTitleRef(item)?.let { dates[CollectionPersonalTitles.canonical(it,aliases)] }
    fun year(item: MetaPreview): Int? = item.releaseInfo?.let { Regex("^([0-9]{4})(?:[^0-9]|$)").find(it.trim()) }
        ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1800..9999 }
    return when (order) {
        CollectionLoadedOrder.ORIGINAL -> items
        CollectionLoadedOrder.RECENT -> items.sortedByDescending { recent(preview(it)) ?: Long.MIN_VALUE }
        CollectionLoadedOrder.ALPHABETICAL -> items.sortedWith(compareBy<T> { scoutNormalizedName(preview(it).name).isBlank() }
            .thenBy { scoutNormalizedName(preview(it).name) })
        CollectionLoadedOrder.RATING -> items.sortedByDescending { preview(it).imdbRating?.takeIf { v -> v.isFinite() && v in 0f..10f } ?: -1f }
        CollectionLoadedOrder.RELEASE -> items.sortedByDescending { year(preview(it)) ?: Int.MIN_VALUE }
        CollectionLoadedOrder.MANUAL -> items.sortedBy { entry ->
            collectionTitleRef(preview(entry))?.let { manualRanks[CollectionPersonalTitles.canonical(it,aliases)] }
                ?: Int.MAX_VALUE
        }
    }
}

/** Full snapshot preserved. Only visible personal additions can be moved; other slots stay fixed. */
internal data class ManualCollectionOrderDraft(val expected: List<CollectionManualTitle>,
    val movable: List<CollectionTitleRef>, val labels: Map<CollectionTitleRef,String>) {
    fun permutation(ordered: List<CollectionTitleRef>): List<CollectionTitleRef> {
        require(ordered.size == movable.size && ordered.toSet() == movable.toSet())
        val keys = movable.toSet()
        val iterator = ordered.iterator()
        return expected.map { if (it.ref in keys) iterator.next() else it.ref }
    }
}

internal fun FolderDetailUiState.manualCollectionOrderDraft(): ManualCollectionOrderDraft? {
    if (personalOwner == null) return null
    val expected = folder?.manualTitles.orEmpty()
    if (expected.size !in 2..1000) return null
    val canonical = expected.map { CollectionPersonalTitles.canonical(it.ref,personalAliases) }
    if (canonical.distinct().size != expected.size) return null
    val visible = tabs.filter { it.isPersonalTab && !it.isLoading && it.error == null }
        .mapNotNull { it.catalogRow?.takeUnless { row -> row.isLoading } }.flatMap { it.items }
        .mapNotNull { item -> collectionTitleRef(item)?.let { CollectionPersonalTitles.canonical(it,personalAliases) to item.name } }
        .toMap()
    val labels = expected.mapNotNull { title ->
        if (title.ref.namespace !in setOf("imdb","tmdb")) null
        else visible[CollectionPersonalTitles.canonical(title.ref,personalAliases)]?.let { title.ref to it }
    }.toMap()
    val movable = expected.map { it.ref }.filter { it in labels }
    return if (movable.size >= 2) ManualCollectionOrderDraft(expected,movable,labels) else null
}

/** Metadata depends on title membership, not the order chosen for its presentation. */
internal fun sameManualTitleMembership(a: List<CollectionManualTitle>, b: List<CollectionManualTitle>): Boolean =
    a.size == b.size && a.groupingBy { it }.eachCount() == b.groupingBy { it }.eachCount()

/** Exact, already loaded title hidden only by the watched presentation filter.
 * Exclusions, release rules, failed sources and restricted owners are not bypassed. */
internal fun watchedFilterReveal(state: FolderDetailUiState, request: PersonalCollectionLocation): CollectionLocationResult? {
    val folder = state.folder ?: return null
    if (state.personalOwner != request.owner || folder.id != request.folderId ||
        !state.watchedFilterEnabled || state.watchedFilterFailed) return null
    val key = CollectionPersonalTitles.canonical(request.title,state.personalAliases)
    val excluded = folder.excludedAutomaticTitles.mapTo(hashSetOf()) {
        CollectionPersonalTitles.canonical(it,state.personalAliases)
    }
    var scanned = 0
    for (tab in state.tabs) {
        val row = tab.catalogRow ?: continue
        if (tab.isAllTab || tab.isLoading || row.isLoading || tab.error != null) continue
        val filter = state.displayWatchFilter ?: CollectionPersonalTitles.effectiveFilter(state.globalWatchedFilter,
            state.personalCollectionFilter,state.personalFolderFilter,tab.filterSource?.let { folder.sourceWatchedFilters[it] })
        if (filter == CollectionWatchedFilter.ALL || (!tab.isPersonalTab && key in excluded)) continue
        for (item in row.items) {
            if (++scanned > 5000) return null
            val ref = collectionTitleRef(item) ?: continue
            if (CollectionPersonalTitles.canonical(ref,state.personalAliases) != key) continue
            if (row.copy(items=listOf(item)).filteredForRelease(state.hideUnreleasedContent,
                tab.source is TmdbCollectionSource || tab.source is TraktCollectionSource).items.isEmpty()) continue
            val watchKey = com.nuvio.tv.ui.screens.home.homeItemStatusKey(item.id,item.apiType)
            val evidence = collectionWatchEvidence(state.movieWatchedStatus[watchKey] == true,watchKey in state.personalIncompleteKeys)
            if (!CollectionPersonalTitles.visible(filter,evidence)) return CollectionLocationResult(
                CollectionLocationStatus.FOUND,item,item.sourceAddonBaseUrl?.takeIf { it.isNotBlank() } ?: row.addonBaseUrl)
        }
    }
    return null
}

/** One explicit page, no aggregate fan-out. A dialog cannot initiate more than three pages. */
internal fun nextCollectionSearchPage(tabs: List<FolderTab>, remaining: Int): Int? {
    if (remaining !in 1..3 || tabs.any { !it.isAllTab && (it.isLoading || it.catalogRow?.isLoading == true) }) return null
    return tabs.indices.filter { index ->
        val tab=tabs[index]
        !tab.isAllTab && !tab.isPersonalTab && tab.source != null && tab.error == null && tab.catalogRow?.hasMore == true
    }.minWithOrNull(compareBy<Int> { tabs[it].catalogRow?.currentPage ?: Int.MAX_VALUE }.thenBy { it })
}

internal fun collectionSourcePageCurrent(expected: FolderTab, current: FolderTab?, append: Boolean): Boolean {
    if (current == null || expected.source == null || current.source != expected.source ||
        current.isAllTab || current.isPersonalTab) return false
    if (!append) return true
    val before=expected.catalogRow ?: return false
    val now=current.catalogRow ?: return false
    return sameCollectionPageOrigin(before,now) && before.currentPage == now.currentPage && before.nextSkip == now.nextSkip
}

internal fun FolderDetailUiState.manualAddedAt(item: MetaPreview): Long? {
    if (personalOwner == null) return null
    val ref=collectionTitleRef(item) ?: return null
    val key=CollectionPersonalTitles.canonical(ref,personalAliases)
    return folder?.manualTitles.orEmpty().asSequence()
        .filter { CollectionPersonalTitles.canonical(it.ref,personalAliases)==key }
        .map { it.addedAtMillis }.filter { it > 0L }.maxOrNull()
}
