package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.AddonCatalogCollectionSource
import com.nuvio.tv.domain.model.Collection
import com.nuvio.tv.domain.model.CollectionCardFormat
import com.nuvio.tv.domain.model.CollectionCatalogSource
import com.nuvio.tv.domain.model.CollectionFolder
import com.nuvio.tv.domain.model.CollectionHighlight
import com.nuvio.tv.domain.model.CollectionHighlightColors
import com.nuvio.tv.domain.model.CollectionPersonalTitles
import com.nuvio.tv.domain.model.CollectionManualTitle
import com.nuvio.tv.domain.model.CollectionTitleRef
import com.nuvio.tv.domain.model.CollectionWatchedFilter
import com.nuvio.tv.domain.model.CollectionLoadedOrder
import com.nuvio.tv.domain.model.CollectionSourceIdentity
import com.nuvio.tv.domain.model.CollectionSource
import com.nuvio.tv.domain.model.FolderViewMode
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbCollectionFilters
import com.nuvio.tv.domain.model.TmdbCollectionMediaType
import com.nuvio.tv.domain.model.TmdbCollectionSort
import com.nuvio.tv.domain.model.TmdbCollectionSource
import com.nuvio.tv.domain.model.TmdbCollectionSourceType
import com.nuvio.tv.domain.model.TraktCollectionSource
import com.nuvio.tv.domain.model.ScoutThemeCollectionSource
import com.nuvio.tv.domain.model.TraktListSort
import com.nuvio.tv.domain.model.TraktSortHow
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class ValidationResult(
    val valid: Boolean,
    val error: String? = null,
    val collectionCount: Int = 0,
    val folderCount: Int = 0
)

@Serializable
internal data class SpecialHighlightSelection(
    val id: String,
    val style: String,
    val solid: Int? = null,
    val gradient: Int? = null
)

internal data class SpecialHighlightSnapshot(val revision: Long, val mutation: String?, val selection: SpecialHighlightSelection?)

internal sealed interface CollectionPersonalEdit {
    data class Add(val ref: CollectionTitleRef, val addedAtMillis: Long) : CollectionPersonalEdit
    data class Remove(val ref: CollectionTitleRef) : CollectionPersonalEdit
    data class SetFilter(val filter: CollectionWatchedFilter?) : CollectionPersonalEdit
    data class SetLoadedTitleOrder(val owner: CollectionOwner, val expected: CollectionLoadedOrder?,
        val order: CollectionLoadedOrder?) : CollectionPersonalEdit
    data class ReorderManualTitles(val owner: CollectionOwner, val expectedOrder: CollectionLoadedOrder?,
        val expected: List<CollectionManualTitle>, val ordered: List<CollectionTitleRef>) : CollectionPersonalEdit
    data class SetWatchedFilter(
        val owner: CollectionOwner,
        val source: CollectionSourceIdentity?,
        val expected: CollectionWatchedFilter?,
        val filter: CollectionWatchedFilter?
    ) : CollectionPersonalEdit
}

internal const val COLLECTION_PERSONAL_TITLES_HOMOLOGATED = true

internal data class CollectionOwner(val profileId: Int, val selectionRevision: Long, val stableId: String?)
internal class CollectionEditorSession internal constructor(
    val owner: CollectionOwner,
    internal val expected: Map<Preferences.Key<*>, Any>,
    val collections: List<Collection>
)

@Singleton
class CollectionsDataStore @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager,
    private val titleIds: com.nuvio.tv.core.tmdb.TmdbIdStore? = null
) {
    companion object {
        private const val FEATURE = "collections"
    }

    private fun store(profileId: Int = profileManager.activeProfileId.value) =
        factory.get(profileId, FEATURE)

    private val gson = Gson()
    private val collectionsKey = stringPreferencesKey("collections_json")
    private val highlightIdKey = stringPreferencesKey("collection_highlight_id")
    private val highlightStyleKey = stringPreferencesKey("collection_highlight_style")
    private val highlightSolidColorKey = intPreferencesKey("collection_highlight_solid_rgb")
    private val highlightGradientColorKey = intPreferencesKey("collection_highlight_gradient_rgb")
    private val highlightProfileKey = stringPreferencesKey("special_highlight_profile")
    private val highlightRevisionKey = longPreferencesKey("special_highlight_revision")
    private val highlightMutationKey = stringPreferencesKey("special_highlight_mutation")
    private fun string(resId: Int, vararg args: Any): String = appContext.getString(resId, *args)

    val collections: Flow<List<Collection>> =
        profileManager.activeProfileId.flatMapLatest(::collectionsForProfile)

    internal fun collectionsForProfile(profileId: Int): Flow<List<Collection>> =
        factory.get(profileId, FEATURE).data.map(::editorCollections)

    private fun editorCollections(prefs: Preferences): List<Collection> {
            val id = prefs[highlightIdKey]
            val style = CollectionHighlight.entries.firstOrNull { it.name == prefs[highlightStyleKey] }
            val colors = CollectionHighlightColors(
                solid = prefs[highlightSolidColorKey],
                gradient = prefs[highlightGradientColorKey]
            )
            return parseCollections(prefs[collectionsKey]).map {
                if (it.id == id) it.copy(highlight = style, highlightColors = colors) else it
            }
    }

    internal fun captureCollectionOwner(): CollectionOwner? {
        if (!profileManager.activeProfileReady.value) return null
        val id = profileManager.activeProfileId.value
        val revision = profileManager.profileSelectionRevision.value
        val profile = profileManager.activeProfile?.takeIf { it.id == id } ?: return null
        val owner = CollectionOwner(id, revision, profile.serverProfileId)
        return owner.takeIf(::collectionOwnerCurrent)
    }

    internal fun collectionOwnerCurrent(owner: CollectionOwner): Boolean {
        val profile = profileManager.activeProfile ?: return false
        return profileManager.activeProfileReady.value && profileManager.activeProfileId.value == owner.profileId &&
            profileManager.profileSelectionRevision.value == owner.selectionRevision &&
            profile.id == owner.profileId && profile.serverProfileId == owner.stableId
    }

    internal fun collectionOwnerChanges(): Flow<CollectionOwner?> = kotlinx.coroutines.flow.combine(
        profileManager.activeProfileId, profileManager.activeProfileReady, profileManager.profileSelectionRevision
    ) { _, _, _ -> captureCollectionOwner() }

    internal suspend fun isScoutThemeReferenceCurrent(owner: CollectionOwner,
        collectionId: String, folderId: String, themeId: String): Boolean {
        if (!collectionOwnerCurrent(owner) ||
            !com.nuvio.tv.core.scout.ScoutSlices.supportsWatchFilter(themeId)) return false
        val raw = store(owner.profileId).data.first()[collectionsKey]
        return collectionOwnerCurrent(owner) &&
            CollectionRawManagement.themeReferenceCurrent(raw,collectionId,folderId,themeId) &&
            collectionOwnerCurrent(owner)
    }

    internal suspend fun openEditor(owner: CollectionOwner): CollectionEditorSession =
        editorSession(owner, store(owner.profileId).data.first())

    internal fun managementSessions(owner: CollectionOwner): Flow<CollectionEditorSession> =
        store(owner.profileId).data.map { editorSession(owner, it) }

    private fun editorSession(owner: CollectionOwner, prefs: Preferences): CollectionEditorSession {
        check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
        val items = editorCollections(prefs)
        // Validate the raw shape before an editor can expose a misleading empty list.
        val raw = prefs[collectionsKey]
        if (raw != null) CollectionLegacyMutation.merge(raw,
            gson.toJson(parseCollections(raw).map { it.toSerializable() }),
            gson.toJson(parseCollections(raw).map { it.toSerializable() }))
        check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
        return CollectionEditorSession(owner, prefs.asMap().toMap(), items)
    }

    internal suspend fun saveEditor(session: CollectionEditorSession, collection: Collection, isNew: Boolean): Boolean {
        val owner = session.owner
        check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
        var saved = false
        store(owner.profileId).edit { prefs ->
            check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
            check(prefs.asMap() == session.expected) { "Collection editor conflict" }
            val current = parseCollections(prefs[collectionsKey]).toMutableList()
            val index = current.indexOfFirst { it.id == collection.id }
            check(if (isNew) index < 0 else index >= 0) { "Collection no longer matches editor" }
            if (isNew) current.add(collection) else current[index] = collection
            prefs.writeLegacyCollections(current)
            prefs.updateHighlight(collection, owner.stableId)
            check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
            saved = true
        }
        return saved
    }

    internal fun exportSession(session: CollectionEditorSession): String {
        check(collectionOwnerCurrent(session.owner)) { "Collection owner changed" }
        return session.expected[collectionsKey] as? String ?: "[]"
    }

    internal suspend fun sessionCurrent(session: CollectionEditorSession): Boolean {
        if (!collectionOwnerCurrent(session.owner)) return false
        val prefs = store(session.owner.profileId).data.first()
        return collectionOwnerCurrent(session.owner) && prefs.asMap() == session.expected
    }

    private suspend fun mutateManagement(session: CollectionEditorSession, stillCurrent: () -> Boolean = { true },
        action: (MutablePreferences) -> Unit): Boolean {
        check(collectionOwnerCurrent(session.owner)) { "Collection owner changed" }
        var changed = false
        store(session.owner.profileId).edit { prefs ->
            check(stillCurrent() && collectionOwnerCurrent(session.owner) && prefs.asMap() == session.expected) { "Collection management conflict" }
            val before = prefs.asMap().toMap()
            action(prefs)
            check(stillCurrent() && collectionOwnerCurrent(session.owner)) { "Collection owner changed" }
            changed = prefs.asMap() != before
        }
        return changed
    }

    internal suspend fun moveManagedCollection(session: CollectionEditorSession, id: String, neighbor: String, delta: Int): Boolean =
        mutateManagement(session) { it.writeCollectionBlob(CollectionRawManagement.move(it[collectionsKey], id, neighbor, delta)) }

    internal suspend fun deleteManagedCollection(session: CollectionEditorSession, id: String): Boolean =
        mutateManagement(session) { prefs ->
            prefs.writeCollectionBlob(CollectionRawManagement.remove(prefs[collectionsKey], id))
            if (prefs[highlightIdKey] == id) {
                val previous = prefs.readSpecialHighlight()
                prefs.writeSpecialHighlight(null)
                if (previous != null) prefs.recordHighlightMutation(session.owner.stableId)
            }
        }

    internal suspend fun importManagedCollections(session: CollectionEditorSession, raw: String,
        stillCurrent: () -> Boolean = { true }): Boolean =
        mutateManagement(session, stillCurrent) { prefs ->
            require(raw.toByteArray(Charsets.UTF_8).size <= CollectionRawManagement.MAX_IMPORT_BYTES)
            requireRestorableCollectionBlob(raw, prefs, checkHighlight = false)
            val merged = CollectionRawManagement.importNew(prefs[collectionsKey], raw)
            // Preserve the original bytes for an exact duplicate-only import.
            val before = prefs[collectionsKey]
            if (before == null || com.google.gson.JsonParser.parseString(before) !=
                com.google.gson.JsonParser.parseString(merged ?: "[]")) prefs.writeCollectionBlob(merged)
        }

    internal suspend fun applyManagedDisplayBatch(session: CollectionEditorSession, ids: Set<String>,
        viewMode: FolderViewMode?, cardFormat: CollectionCardFormat?): Int {
        var count = 0
        mutateManagement(session) { prefs ->
            val original = prefs[collectionsKey] ?: return@mutateManagement
            val result = CollectionDisplayBatch.apply(original, ids, viewMode, cardFormat)
            count = result.changedCount
            if (count > 0) prefs.writeCollectionBlob(result.json)
        }
        return count
    }

    /** Create the destination and its first title in the same CAS transaction.
     * No highlight, tracking, sync or remote calls. */
    internal suspend fun createPersonalDestination(session: CollectionEditorSession,
        existingCollectionId: String?, collectionName: String, folderName: String,
        ref: CollectionTitleRef, addedAtMillis: Long, stillCurrent: () -> Boolean): Pair<String,String> {
        fun name(value: String): String = value.trim().also {
            require(it.length in 1..120 && it.none(Char::isISOControl)) { "Invalid destination name" }
        }
        require(ref.namespace in setOf("imdb","tmdb") && addedAtMillis > 0L)
        val folderTitle = name(folderName)
        val existing = existingCollectionId?.let { id ->
            session.collections.singleOrNull { it.id == id } ?: error("Unknown destination")
        }
        val collectionTitle = existing?.title ?: name(collectionName)
        val collectionId = existing?.id ?: UUID.randomUUID().toString()
        val folderId = UUID.randomUUID().toString()
        val folder = CollectionFolder(folderId,folderTitle,manualTitles=listOf(CollectionManualTitle(ref,addedAtMillis)))
        val newCollection = Collection(collectionId,collectionTitle,folders=listOf(folder))
        val newRaw = gson.toJsonTree(newCollection.toSerializable()).asJsonObject
        val saved = mutateManagement(session,stillCurrent) { prefs ->
            val raw = prefs[collectionsKey]
            val next = if (existing == null) {
                requireNotNull(CollectionRawManagement.importNew(raw,"[" + newRaw.toString() + "]"))
            } else {
                CollectionRawManagement.appendFolder(raw,collectionId,newRaw.getAsJsonArray("folders")[0].asJsonObject)
            }
            require(next.toByteArray(Charsets.UTF_8).size <= CollectionRawManagement.MAX_IMPORT_BYTES)
            val actual = parseCollections(next).single { it.id == collectionId }.folders.single { it.id == folderId }
            check(actual.title == folderTitle && actual.manualTitles == folder.manualTitles && actual.sources.isEmpty())
            prefs.writeCollectionBlob(next)
        }
        check(saved) { "Destination not saved" }
        return collectionId to folderId
    }

    /** An independent folder link, atomically appended in the captured owner/session.
     * Only canonical themes can be added; a reference cannot point to a collection or itself.
     */
    internal suspend fun createScoutThemeReference(session: CollectionEditorSession,
        existingCollectionId: String?, collectionName: String, themeId: String,
        themeTitle: String, stillCurrent: () -> Boolean): Pair<String,String> {
        require(com.nuvio.tv.core.scout.ScoutSlices.supportsWatchFilter(themeId))
        val source = requireNotNull(ScoutThemeCollectionSource.parse(themeId))
        fun name(value: String): String = value.trim().also {
            require(it.length in 1..120 && it.none(Char::isISOControl)) { "Invalid destination name" }
        }
        val title = name(themeTitle)
        val existing = existingCollectionId?.let { id ->
            require(id != com.nuvio.tv.core.scout.ScoutCatalogProvider.TILES_COLLECTION_ID)
            session.collections.singleOrNull { it.id == id } ?: error("Unknown destination")
        }
        require(existing?.folders.orEmpty().none { source in it.sources }) { "Theme already included" }
        val collectionId = existing?.id ?: UUID.randomUUID().toString()
        val folder = CollectionFolder(UUID.randomUUID().toString(),title,sources=listOf(source))
        val collection = Collection(collectionId,existing?.title ?: name(collectionName),folders=listOf(folder))
        val encoded = gson.toJsonTree(collection.toSerializable()).asJsonObject
        check(mutateManagement(session,stillCurrent) { prefs ->
            val raw = prefs[collectionsKey]
            val next = if (existing == null) {
                requireNotNull(CollectionRawManagement.importNew(raw,"[" + encoded.toString() + "]"))
            } else {
                CollectionRawManagement.appendFolder(raw,collectionId,encoded.getAsJsonArray("folders")[0].asJsonObject)
            }
            require(next.toByteArray(Charsets.UTF_8).size <= CollectionRawManagement.MAX_IMPORT_BYTES)
            val actual = parseCollections(next).single { it.id == collectionId }.folders.single { it.id == folder.id }
            check(actual == folder)
            prefs.writeCollectionBlob(next)
        })
        return collectionId to folder.id
    }

    /** Only the automatic membership exclusion changes; manual entries and provider rules are untouched. */
    internal suspend fun setPersonalAutomaticExclusion(session: CollectionEditorSession,
        collectionId: String, folderId: String, ref: CollectionTitleRef,
        expectedExcluded: Boolean, exclude: Boolean, aliases: Map<String,String>, stillCurrent: () -> Boolean): Boolean {
        require(ref.namespace in setOf("imdb","tmdb") && expectedExcluded != exclude)
        val folder = session.collections.single { it.id == collectionId }.folders.single { it.id == folderId }
        require(folder.sources.isNotEmpty())
        val key = CollectionPersonalTitles.canonical(ref,aliases)
        fun matches(other: CollectionTitleRef) = CollectionPersonalTitles.canonical(other,aliases) == key
        return mutateManagement(session,stillCurrent) { prefs ->
            val raw = requireNotNull(prefs[collectionsKey])
            val root = com.google.gson.JsonParser.parseString(raw).asJsonArray
            val target = root.single { it.asJsonObject.get("id")?.asString == collectionId }
                .asJsonObject.getAsJsonArray("folders").single { it.asJsonObject.get("id")?.asString == folderId }.asJsonObject
            val entries = target.get("excludedAutomaticTitles")?.takeUnless { it.isJsonNull }?.asJsonArray
                ?: com.google.gson.JsonArray()
            val decoded = entries.map { requireNotNull(gson.fromJson(it,SerializableTitleRef::class.java)?.toDomain()) }
            check(decoded.any(::matches) == expectedExcluded) { "Automatic exclusion changed" }
            val next = com.google.gson.JsonArray()
            entries.forEachIndexed { i,entry -> if (!matches(decoded[i])) next.add(entry.deepCopy()) }
            if (exclude) next.add(gson.toJsonTree(ref.toSerializableRef()))
            if (next.size()==0) target.remove("excludedAutomaticTitles") else target.add("excludedAutomaticTitles",next)
            val encoded=root.toString()
            require(encoded.toByteArray(Charsets.UTF_8).size <= CollectionRawManagement.MAX_IMPORT_BYTES)
            prefs.writeCollectionBlob(encoded)
        }
    }

    /** One atomic change against the current profile blob, preserving unknown fields. */
    internal suspend fun applyDisplayBatch(
        profileId: Int,
        ids: Set<String>,
        viewMode: FolderViewMode?,
        cardFormat: CollectionCardFormat?
    ): Int {
        if (ids.isEmpty() || (viewMode == null && cardFormat == null)) return 0
        val revision = profileManager.profileSelectionRevision.value
        requireCollectionOwner(profileId, revision)
        var changed = 0
        store(profileId).edit { prefs ->
            requireCollectionOwner(profileId, revision)
            val original = prefs[collectionsKey] ?: return@edit
            val result = CollectionDisplayBatch.apply(original, ids, viewMode, cardFormat)
            if (result.changedCount > 0) prefs.writeCollectionBlob(result.json)
            changed = result.changedCount
            requireCollectionOwner(profileId, revision)
        }
        return changed
    }

    /** Mutate the current blob without rebuilding unrelated folders or dropping unknown JSON fields. */
    internal suspend fun editPersonalTitles(
        profileId: Int, revision: Long, collectionId: String, folderId: String?,
        edit: CollectionPersonalEdit,
        session: CollectionEditorSession? = null,
        stillCurrent: () -> Boolean = { true }
    ): Boolean {
        val owner = session?.owner ?: checkNotNull(captureCollectionOwner())
        val caller = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        fun checkOwner() {
            check(caller?.isActive != false && stillCurrent() && owner.profileId == profileId &&
                owner.selectionRevision == revision && collectionOwnerCurrent(owner)) { "Profile or selection changed" }
        }
        checkOwner()
        val aliases = if (edit is CollectionPersonalEdit.Add || edit is CollectionPersonalEdit.Remove)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            titleIds?.load()?.toMap().orEmpty()
        } else emptyMap()
        checkOwner()
        var changed = false
        store(profileId).edit { prefs ->
            checkOwner()
            check(session == null || session.expected == prefs.asMap()) { "Stale collection picker" }
            val original = prefs[collectionsKey] ?: return@edit
            val root = com.google.gson.JsonParser.parseString(original).asJsonArray
            fun find(array: com.google.gson.JsonArray, id: String): com.google.gson.JsonObject? {
                val matches = array.filter { it.isJsonObject && it.asJsonObject.get("id")?.let { key ->
                    key.isJsonPrimitive && key.asJsonPrimitive.isString && key.asString == id
                } == true }
                check(matches.size <= 1) { "Ambiguous collection identity" }
                return matches.singleOrNull()?.asJsonObject
            }
            val collection = find(root, collectionId) ?: return@edit
            val target = if (folderId == null) collection else {
                val folders = collection.get("folders")?.asJsonArray ?: return@edit
                find(folders, folderId) ?: return@edit
            }
            val before = target.deepCopy()
            when (edit) {
                is CollectionPersonalEdit.ReorderManualTitles -> {
                    require(folderId != null)
                    check(edit.owner.profileId == profileId && edit.owner.selectionRevision == revision &&
                        collectionOwnerCurrent(edit.owner)) { "Collection owner changed" }
                    val current = target.get("loadedTitleOrder")?.takeUnless { it.isJsonNull }
                    check(current == edit.expectedOrder?.name?.let { com.google.gson.JsonPrimitive(it) }) { "Collection order changed" }
                    val entries = target.get("manualTitles")?.takeUnless { it.isJsonNull }?.asJsonArray ?: com.google.gson.JsonArray()
                    val manual = entries.map { requireNotNull(gson.fromJson(it, SerializableManualTitle::class.java)?.toDomain()) }
                    check(manual == edit.expected) { "Personal titles changed" }
                    val refs = manual.map { it.ref }
                    require(refs.size in 2..1000 && refs.distinct().size == refs.size &&
                        edit.ordered.size == refs.size && edit.ordered.toSet() == refs.toSet())
                    require(refs.indices.all { i -> refs[i] == edit.ordered[i] ||
                        (refs[i].namespace in setOf("imdb","tmdb") && edit.ordered[i].namespace in setOf("imdb","tmdb")) })
                    val originals = refs.zip(entries.toList()).toMap()
                    val ordered = com.google.gson.JsonArray()
                    edit.ordered.forEach { ordered.add(originals.getValue(it)) }
                    if (refs != edit.ordered) target.add("manualTitles",ordered)
                    target.addProperty("loadedTitleOrder",CollectionLoadedOrder.MANUAL.name)
                }
                is CollectionPersonalEdit.SetLoadedTitleOrder -> {
                    require(folderId != null && edit.order != CollectionLoadedOrder.MANUAL)
                    check(edit.owner.profileId == profileId && edit.owner.selectionRevision == revision &&
                        collectionOwnerCurrent(edit.owner)) { "Collection owner changed" }
                    val current = target.get("loadedTitleOrder")?.takeUnless { it.isJsonNull }
                    check(current == edit.expected?.name?.let { com.google.gson.JsonPrimitive(it) }) {
                        "Collection order changed or is unsupported"
                    }
                    if (edit.order == null) target.remove("loadedTitleOrder")
                    else target.addProperty("loadedTitleOrder",edit.order.name)
                }
                is CollectionPersonalEdit.SetWatchedFilter -> {
                    check(edit.owner.profileId == profileId && edit.owner.selectionRevision == revision &&
                        collectionOwnerCurrent(edit.owner)) { "Collection owner changed" }
                    val source = edit.source
                    val key = source?.value ?: "watchedFilter"
                    val filters = if (source == null) target else {
                        require(folderId != null)
                        val folder = parseCollections(original).single { it.id == collectionId }
                            .folders.single { it.id == folderId }
                        check(folder.sources.count { sourceIdentity(it) == source } == 1) { "Source changed" }
                        target.get("sourceWatchedFilters")?.takeUnless { it.isJsonNull }?.asJsonObject
                            ?: com.google.gson.JsonObject()
                    }
                    val current = filters.get(key)?.takeUnless { it.isJsonNull }
                    check(current == edit.expected?.name?.let { com.google.gson.JsonPrimitive(it) }) {
                        "Watched filter changed"
                    }
                    if (edit.filter == null) filters.remove(key) else filters.addProperty(key, edit.filter.name)
                    if (source != null) {
                        if (filters.size() == 0) target.remove("sourceWatchedFilters")
                        else target.add("sourceWatchedFilters", filters)
                    }
                }
                is CollectionPersonalEdit.SetFilter -> {
                    if (edit.filter == null) target.remove("watchedFilter")
                    else target.addProperty("watchedFilter", edit.filter.name)
                }
                is CollectionPersonalEdit.Add, is CollectionPersonalEdit.Remove -> {
                    require(folderId != null) { "A personal title belongs to a folder" }
                    val entries = target.get("manualTitles")?.takeUnless { it.isJsonNull }?.asJsonArray
                        ?: com.google.gson.JsonArray()
                    val manual = entries.map { element ->
                        requireNotNull(gson.fromJson(element, SerializableManualTitle::class.java)?.toDomain()) {
                            "Malformed personal title"
                        }
                    }
                    val updated = when (edit) {
                        is CollectionPersonalEdit.Add -> CollectionPersonalTitles.add(manual, edit.ref, edit.addedAtMillis, aliases)
                        is CollectionPersonalEdit.Remove -> CollectionPersonalTitles.remove(manual, edit.ref, aliases)
                        else -> error("Not a title edit")
                    }
                    if (updated != manual) {
                        val result = com.google.gson.JsonArray()
                        // Preserve existing entries byte-for-field, including future fields.
                        manual.forEachIndexed { index, item -> if (item in updated) result.add(entries[index]) }
                        updated.filterNot { it in manual }.forEach {
                            result.add(gson.toJsonTree(SerializableManualTitle(it.ref.toSerializableRef(), it.addedAtMillis)))
                        }
                        if (result.size() == 0) target.remove("manualTitles") else target.add("manualTitles", result)
                    }
                }
            }
            checkOwner()
            if (edit is CollectionPersonalEdit.SetWatchedFilter) check(collectionOwnerCurrent(edit.owner))
            if (edit is CollectionPersonalEdit.SetLoadedTitleOrder) check(collectionOwnerCurrent(edit.owner))
            if (edit is CollectionPersonalEdit.ReorderManualTitles) check(collectionOwnerCurrent(edit.owner))
            if (before != target) {
                prefs.writeCollectionBlob(root.toString())
                changed = true
            }
        }
        return changed
    }

    /** Legacy sync is not a versioned protocol for personal collection fields. */
    internal fun legacySyncAllowed(json: String?): Boolean {
        if (json.isNullOrBlank()) return true
        val root = kotlinx.serialization.json.Json.parseToJsonElement(json)
        require(root is kotlinx.serialization.json.JsonArray) { "Invalid collection snapshot" }
        fun hasPersonal(element: kotlinx.serialization.json.JsonElement): Boolean = when (element) {
            is kotlinx.serialization.json.JsonObject -> element.any { (key, value) ->
                val personalValue = when (key) {
                    "manualTitles", "excludedAutomaticTitles" ->
                        value != kotlinx.serialization.json.JsonNull &&
                            !(value is kotlinx.serialization.json.JsonArray && value.isEmpty())
                    "sourceWatchedFilters" ->
                        value != kotlinx.serialization.json.JsonNull &&
                            !(value is kotlinx.serialization.json.JsonObject && value.isEmpty())
                    "watchedFilter", "loadedTitleOrder", "scoutThemeId" ->
                        value != kotlinx.serialization.json.JsonNull
                    else -> false
                }
                personalValue || hasPersonal(value)
            }
            is kotlinx.serialization.json.JsonArray -> element.any(::hasPersonal)
            else -> false
        }
        return !hasPersonal(root)
    }

    /** Local CAS, not a remote conflict resolution protocol. */
    internal suspend fun applyRemoteSnapshot(
        profileId: Int, revision: Long, expectedLocal: String?, remoteJson: String
    ): Boolean {
        fun requireOwner() {
            check(profileManager.activeProfileReady.value &&
                profileManager.activeProfileId.value == profileId &&
                profileManager.profileSelectionRevision.value == revision) { "Collection sync owner changed" }
        }
        requireOwner()
        val root = kotlinx.serialization.json.Json.parseToJsonElement(remoteJson)
        require(root is kotlinx.serialization.json.JsonArray) { "Invalid collection snapshot" }
        check(legacySyncAllowed(expectedLocal) && legacySyncAllowed(remoteJson)) { "Personal collection sync requires compatible protocol" }
        if (root.isNotEmpty()) {
            val validation = validateCollectionsJson(remoteJson)
            require(validation.valid) { "Invalid collection snapshot" }
            val decoded = parseCollections(remoteJson)
            val sourceCount = root.sumOf { c ->
                val folders = (c as kotlinx.serialization.json.JsonObject)["folders"] as kotlinx.serialization.json.JsonArray
                folders.sumOf { f ->
                    val obj = f as kotlinx.serialization.json.JsonObject
                    ((obj["sources"] as? kotlinx.serialization.json.JsonArray) ?: (obj["catalogSources"] as? kotlinx.serialization.json.JsonArray))?.size ?: 0
                }
            }
            require(decoded.size == root.size && decoded.sumOf { it.folders.size } == validation.folderCount &&
                decoded.sumOf { c -> c.folders.sumOf { it.sources.size } } == sourceCount &&
                decoded.all { collection -> collection.folders.map { it.id }.distinct().size == collection.folders.size }) {
                "Ambiguous collection snapshot"
            }
        }
        var changed = false
        store(profileId).edit { prefs ->
            requireOwner()
            check(prefs[collectionsKey] == expectedLocal) { "Collection sync local conflict" }
            if (root.isEmpty() && !expectedLocal.isNullOrBlank() &&
                kotlinx.serialization.json.Json.parseToJsonElement(expectedLocal) != root) return@edit
            val local = expectedLocal?.takeIf { it.isNotBlank() }?.let {
                kotlinx.serialization.json.Json.parseToJsonElement(it)
            } ?: kotlinx.serialization.json.JsonArray(emptyList())
            if (local == root) return@edit
            requireOwner()
            // Preserve the raw remote object, including fields not yet understood by this client.
            prefs.writeCollectionBlob(remoteJson)
            changed = true
        }
        return changed
    }

    private fun requireCollectionOwner(profileId: Int, revision: Long) {
        check(profileManager.activeProfileReady.value && profileManager.activeProfileId.value == profileId &&
            profileManager.profileSelectionRevision.value == revision) { "Collection owner changed" }
    }

    private fun MutablePreferences.writeLegacyCollections(collections: List<Collection>, explicitRemoval: String? = null) {
        val original = this[collectionsKey]
        val normalized = gson.toJson(parseCollections(original).map { it.toSerializable() })
        val proposed = gson.toJson(collections.map { it.toSerializable() })
        val merged = CollectionLegacyMutation.merge(original, normalized, proposed, explicitRemoval)
        writeCollectionBlob(merged.takeUnless { it == "[]" })
    }

    private fun MutablePreferences.writeCollectionBlob(next: String?) {
        if (this[collectionsKey] == next) return
        CollectionLocalVersioning.advance(this)
        if (next == null) remove(collectionsKey) else this[collectionsKey] = next
    }

    private fun Preferences.versionedCollectionSnapshot(owner: CollectionOwner): com.nuvio.tv.core.backup.CollectionVersionedRestore.Snapshot =
        com.nuvio.tv.core.backup.CollectionVersionedRestore.Snapshot.capture(
            requireNotNull(owner.stableId).also { require(it.isNotBlank()) },
            CollectionLocalVersioning.revision(this), this[collectionsKey] ?: "[]")

    internal suspend fun versionedCollectionSnapshot(owner: CollectionOwner): com.nuvio.tv.core.backup.CollectionVersionedRestore.Snapshot {
        check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
        val snapshot = store(owner.profileId).data.first().versionedCollectionSnapshot(owner)
        check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
        return snapshot
    }

    private fun requireRestorableCollectionBlob(raw: String, prefs: Preferences, checkHighlight: Boolean = true) {
        val root = com.google.gson.JsonParser.parseString(raw).asJsonArray
        val decoded = parseCollections(raw)
        if (root.size() > 0) {
            val validation = validateCollectionsJson(raw)
            require(validation.valid && decoded.size == root.size() &&
                decoded.sumOf { it.folders.size } == validation.folderCount) { "Invalid collection snapshot" }
            val sourceCount = root.sumOf { item ->
                item.asJsonObject.getAsJsonArray("folders").sumOf { folder ->
                    val obj = folder.asJsonObject
                    (obj.getAsJsonArray("sources") ?: obj.getAsJsonArray("catalogSources"))?.size() ?: 0
                }
            }
            require(decoded.sumOf { c -> c.folders.sumOf { it.sources.size } } == sourceCount) { "Unrecognized collection source" }
        }
        val highlight = prefs[highlightIdKey]
        require(!checkHighlight || highlight == null || decoded.any { it.id == highlight }) { "Restore would orphan highlight" }
    }

    /** Deliberately not wired to remote restore or UI until the separate gate is approved. */
    internal suspend fun applyVersionedCollectionRestore(
        owner: CollectionOwner, proposal: com.nuvio.tv.core.backup.CollectionVersionedRestore.Proposal,
        explicitConsent: Boolean
    ): String? {
        if (!explicitConsent || owner.stableId.isNullOrBlank()) return null
        check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
        var receipt: String? = null
        store(owner.profileId).edit { prefs ->
            check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
            val base = prefs.versionedCollectionSnapshot(owner)
            val replacement = proposal.confirmedReplacement(base, owner.stableId, true) ?: return@edit
            // A valid incoming file alone is insufficient: the exact base must also be restorable.
            requireRestorableCollectionBlob(base.json, prefs)
            requireRestorableCollectionBlob(replacement, prefs)
            val before = prefs[collectionsKey]
            val token = UUID.randomUUID().toString()
            prefs.writeCollectionBlob(replacement)
            val after = prefs.versionedCollectionSnapshot(owner)
            // Local revision is assigned by the transaction, never by an incoming file.
            prefs[CollectionLocalVersioning.undoToken] = token
            prefs[CollectionLocalVersioning.undoOwner] = owner.stableId
            if (before != null) prefs[CollectionLocalVersioning.undoBefore] = before
            prefs[CollectionLocalVersioning.undoBeforeDigest] = base.digest
            prefs[CollectionLocalVersioning.undoAfterDigest] = after.digest
            prefs[CollectionLocalVersioning.undoRevision] = after.revision
            check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
            receipt = token
        }
        return receipt
    }

    /** Undo only the exact last restore; a newer write invalidates the receipt atomically. */
    internal suspend fun rollbackVersionedCollectionRestore(owner: CollectionOwner, receipt: String, explicitConsent: Boolean): Boolean {
        if (!explicitConsent || owner.stableId.isNullOrBlank() || receipt.isBlank()) return false
        check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
        var restored = false
        store(owner.profileId).edit { prefs ->
            check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
            if (prefs[CollectionLocalVersioning.undoToken] != receipt ||
                prefs[CollectionLocalVersioning.undoOwner] != owner.stableId) return@edit
            val current = prefs.versionedCollectionSnapshot(owner)
            if (current.revision != prefs[CollectionLocalVersioning.undoRevision] ||
                current.digest != prefs[CollectionLocalVersioning.undoAfterDigest]) return@edit
            val before = prefs[CollectionLocalVersioning.undoBefore]
            val verified = com.nuvio.tv.core.backup.CollectionVersionedRestore.Snapshot.capture(
                owner.stableId, current.revision, before ?: "[]")
            if (verified.digest != prefs[CollectionLocalVersioning.undoBeforeDigest]) return@edit
            requireRestorableCollectionBlob(before ?: "[]", prefs)
            prefs.writeCollectionBlob(before)
            check(collectionOwnerCurrent(owner)) { "Collection owner changed" }
            restored = true
        }
        return restored
    }

    suspend fun setCollections(collections: List<Collection>) {
        val owner = profileManager.activeProfileId.value
        val revision = profileManager.profileSelectionRevision.value
        requireCollectionOwner(owner, revision)
        store(owner).edit { prefs ->
            requireCollectionOwner(owner, revision)
            prefs.writeLegacyCollections(collections)
            requireCollectionOwner(owner, revision)
        }
    }

    suspend fun addCollection(collection: Collection, saveHighlight: Boolean = false) {
        val owner = profileManager.activeProfileId.value
        val revision = profileManager.profileSelectionRevision.value
        val profile = profileManager.activeProfile?.takeIf { it.id == owner }
        requireCollectionOwner(owner, revision)
        store(owner).edit { prefs ->
            requireCollectionOwner(owner, revision)
            val current = parseCollections(prefs[collectionsKey]).toMutableList()
            check(current.none { it.id == collection.id }) { "Collection already exists" }
            current.add(collection)
            prefs.writeLegacyCollections(current)
            if (saveHighlight) prefs.updateHighlight(collection, profile?.serverProfileId)
            requireCollectionOwner(owner, revision)
        }
    }

    suspend fun updateCollection(collection: Collection, saveHighlight: Boolean = false) {
        val owner = profileManager.activeProfileId.value
        val revision = profileManager.profileSelectionRevision.value
        val profile = profileManager.activeProfile?.takeIf { it.id == owner }
        requireCollectionOwner(owner, revision)
        store(owner).edit { prefs ->
            requireCollectionOwner(owner, revision)
            val current = parseCollections(prefs[collectionsKey]).toMutableList()
            val index = current.indexOfFirst { it.id == collection.id }
            if (index < 0) return@edit
            current[index] = collection
            prefs.writeLegacyCollections(current)
            if (saveHighlight) prefs.updateHighlight(collection, profile?.serverProfileId)
            requireCollectionOwner(owner, revision)
        }
    }

    suspend fun removeCollection(collectionId: String) {
        val owner = profileManager.activeProfileId.value
        val revision = profileManager.profileSelectionRevision.value
        val profile = profileManager.activeProfile?.takeIf { it.id == owner }
        requireCollectionOwner(owner, revision)
        store(owner).edit { prefs ->
            requireCollectionOwner(owner, revision)
            val current = parseCollections(prefs[collectionsKey]).toMutableList()
            if (!current.removeAll { it.id == collectionId }) return@edit
            prefs.writeLegacyCollections(current, explicitRemoval = collectionId)
            if (prefs[highlightIdKey] == collectionId) {
                val previous = prefs.readSpecialHighlight()
                prefs.writeSpecialHighlight(null)
                if (previous != null) prefs.recordHighlightMutation(profile?.serverProfileId)
            }
            requireCollectionOwner(owner, revision)
        }
    }

    private fun MutablePreferences.updateHighlight(collection: Collection, serverProfileId: String?) {
        val previous = readSpecialHighlight()
        val next = collection.highlight?.let { style ->
            SpecialHighlightSelection(collection.id, style.name, collection.highlightColors.solid,
                collection.highlightColors.gradient)
        }
        if (next == null && this[highlightIdKey] != collection.id) return
        writeSpecialHighlight(next)
        if (previous != next || (next != null && this[highlightProfileKey] != serverProfileId)) {
            recordHighlightMutation(serverProfileId)
        }
    }

    private fun Preferences.readSpecialHighlight(): SpecialHighlightSelection? {
        val id = this[highlightIdKey] ?: return null
        val style = this[highlightStyleKey] ?: return null
        return SpecialHighlightSelection(id, style, this[highlightSolidColorKey], this[highlightGradientColorKey])
    }

    private fun MutablePreferences.writeSpecialHighlight(selection: SpecialHighlightSelection?) {
        if (selection == null) {
            remove(highlightIdKey)
            remove(highlightStyleKey)
            remove(highlightSolidColorKey)
            remove(highlightGradientColorKey)
            return
        }
        this[highlightIdKey] = selection.id
        this[highlightStyleKey] = selection.style
        selection.solid?.let { this[highlightSolidColorKey] = it } ?: remove(highlightSolidColorKey)
        selection.gradient?.let { this[highlightGradientColorKey] = it } ?: remove(highlightGradientColorKey)
    }

    private fun MutablePreferences.recordHighlightMutation(serverProfileId: String?) {
        if (serverProfileId == null) {
            remove(highlightProfileKey)
            remove(highlightRevisionKey)
            remove(highlightMutationKey)
            return
        }
        if (this[highlightProfileKey] != serverProfileId) {
            this[highlightProfileKey] = serverProfileId
            remove(highlightRevisionKey)
        }
        this[highlightMutationKey] = UUID.randomUUID().toString()
    }

    internal suspend fun specialHighlightSnapshot(profileId: Int, serverProfileId: String): SpecialHighlightSnapshot {
        val prefs = store(profileId).data.first()
        if (prefs[highlightProfileKey] != serverProfileId) return SpecialHighlightSnapshot(0, null, null)
        return SpecialHighlightSnapshot(prefs[highlightRevisionKey] ?: 0,
            prefs[highlightMutationKey], prefs.readSpecialHighlight())
    }

    internal suspend fun applySpecialHighlight(
        profileId: Int,
        serverProfileId: String,
        request: SpecialHighlightSnapshot,
        revision: Long,
        selection: SpecialHighlightSelection?,
        stillCurrent: () -> Boolean
    ) {
        store(profileId).edit { prefs ->
            if (!stillCurrent()) return@edit
            val bound = prefs[highlightProfileKey] == serverProfileId
            val currentRevision = if (bound) prefs[highlightRevisionKey] ?: 0 else 0
            val currentMutation = if (bound) prefs[highlightMutationKey] else null
            if (revision < currentRevision || (revision == 0L && request.mutation == null)) return@edit
            if (bound && currentMutation != request.mutation) {
                // A newer local edit happened while the request was in flight.
                if (revision > currentRevision) prefs[highlightRevisionKey] = revision
                return@edit
            }
            if (!bound && request.mutation != null) return@edit
            prefs[highlightProfileKey] = serverProfileId
            prefs[highlightRevisionKey] = revision
            prefs.remove(highlightMutationKey)
            prefs.writeSpecialHighlight(selection)
        }
    }

    fun generateId(): String = UUID.randomUUID().toString()

    fun exportToJson(collections: List<Collection>): String {
        return gson.toJson(collections.map { it.toSerializable() })
    }

    fun importFromJson(json: String): List<Collection> {
        return parseCollections(json)
    }

    suspend fun getCurrentCollections(): List<Collection> {
        return getCollections(profileManager.activeProfileId.value)
    }

    internal suspend fun getCollections(profileId: Int): List<Collection> {
        val prefs = store(profileId).data.first()
        return parseCollections(prefs[collectionsKey])
    }

    suspend fun exportCurrentProfileJson(profileId: Int = profileManager.activeProfileId.value): String? {
        val prefs = store(profileId).data.first()
        return prefs[collectionsKey]
    }

    fun validateCollectionsJson(json: String): ValidationResult {
        if (json.isBlank()) return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_empty_input))
        return try {
            val type = object : TypeToken<List<Map<String, Any?>>>() {}.type
            val parsed = gson.fromJson<List<Map<String, Any?>>>(json, type)
                ?: return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_expected_array))
            if (parsed.isEmpty()) return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_empty_array))

            var folderCount = 0
            val validShapes = setOf("POSTER", "LANDSCAPE", "SQUARE", "poster", "wide", "square")

            for ((i, item) in parsed.withIndex()) {
                val id = item["id"] as? String
                if (id.isNullOrBlank()) return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_missing_id, i + 1))
                val title = item["title"] as? String
                    ?: return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_missing_title, id))
                val folders = item["folders"] as? List<*>
                    ?: return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_folders_array, title))

                for ((j, f) in folders.withIndex()) {
                    val folder = f as? Map<*, *>
                        ?: return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_folder_invalid, title, j + 1))
                    val folderId = folder["id"] as? String
                    if (folderId.isNullOrBlank()) return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_folder_missing_id, title, j + 1))
                    val folderTitle = folder["title"] as? String
                        ?: return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_folder_missing_title, title, folderId))
                    val sources = (folder["sources"] as? List<*>) ?: (folder["catalogSources"] as? List<*>)
                        ?: return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_sources_array, title, folderTitle))
                    val shape = folder["tileShape"] as? String
                    if (shape != null && shape !in validShapes) {
                        return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_invalid_tile_shape, title, folderTitle, shape))
                    }
                    for ((k, s) in sources.withIndex()) {
                        val source = s as? Map<*, *>
                            ?: return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_source_invalid, title, folderTitle, k + 1))
                        val provider = (source["provider"] as? String)?.lowercase()
                        val isAddonSource = provider == null || provider == "addon"
                        val isTmdbSource = provider == "tmdb"
                        val isTraktSource = provider == "trakt"
                        val isScoutTheme = provider == "scout_theme"
                        if ((!isAddonSource && !isTmdbSource && !isTraktSource && !isScoutTheme) ||
                            (source.containsKey("provider") && source["provider"] !is String) ||
                            (isScoutTheme && (sources.size != 1 ||
                                ScoutThemeCollectionSource.parse(source["scoutThemeId"] as? String) == null))) {
                            return ValidationResult(false, appContext.getString(R.string.collections_import_error_source_invalid, title, folderTitle, k + 1))
                        }
                        if (isAddonSource && (source["addonId"] !is String || source["type"] !is String || source["catalogId"] !is String)) {
                            return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_source_required_fields, title, folderTitle, k + 1))
                        }
                        if (isTmdbSource && source["tmdbSourceType"] !is String) {
                            return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_missing_tmdb_type, title, folderTitle, k + 1))
                        }
                        if (isTraktSource && (source["traktListId"] as? Number)?.toLong() == null) {
                            return ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_missing_trakt_list_id, title, folderTitle, k + 1))
                        }
                    }
                    folderCount++
                }
            }
            ValidationResult(true, collectionCount = parsed.size, folderCount = folderCount)
        } catch (e: Exception) {
            ValidationResult(false, appContext.getString(com.nuvio.tv.R.string.collections_import_error_json_parse, e.message.orEmpty()))
        }
    }

    private fun parseCollections(json: String?): List<Collection> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val type = object : TypeToken<List<SerializableCollection>>() {}.type
            val parsed = gson.fromJson<List<SerializableCollection>>(json, type).orEmpty()
            // Deduplicate by ID at parse level to prevent duplicate LazyColumn keys
            // even if stored data contains duplicates (e.g. from sync or corrupted state).
            parsed.map { it.toDomain() }
                .associateBy { it.id }
                .values.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    @androidx.annotation.Keep
    private data class SerializableCollection(
        val id: String,
        val title: String,
        val backdropImageUrl: String? = null,
        val pinToTop: Boolean = false,
        val focusGlowEnabled: Boolean? = null,
        val viewMode: String = "TABBED_GRID",
        val showAllTab: Boolean = true,
        val folders: List<SerializableFolder> = emptyList(),
        val contentCardFormat: String? = null,
        val signatureDynamicHero: Boolean? = null,
        val signatureDescription: String? = null,
        val signatureLogoUrl: String? = null,
        val watchedFilter: String? = null
    )

    @androidx.annotation.Keep
    private data class SerializableFolder(
        val id: String,
        val title: String,
        val coverImageUrl: String? = null,
        val focusGifUrl: String? = null,
        val focusGifEnabled: Boolean? = null,
        val coverEmoji: String? = null,
        val tileShape: String = "SQUARE",
        val hideTitle: Boolean = false,
        val sources: List<SerializableSource>? = null,
        val catalogSources: List<SerializableCatalogSource>? = null,
        val heroBackdropUrl: String? = null,
        val heroVideoUrl: String? = null,
        val titleLogoUrl: String? = null,
        val manualTitles: List<SerializableManualTitle?>? = null,
        val excludedAutomaticTitles: List<SerializableTitleRef?>? = null,
        val watchedFilter: String? = null,
        val sourceWatchedFilters: com.google.gson.JsonElement? = null,
        val loadedTitleOrder: com.google.gson.JsonElement? = null
    )

    @androidx.annotation.Keep
    private data class SerializableTitleRef(val namespace: String?, val type: String?, val id: String?) {
        fun toDomain() = CollectionTitleRef.create(namespace, type, id)
    }

    @androidx.annotation.Keep
    private data class SerializableManualTitle(val ref: SerializableTitleRef?, val addedAtMillis: Long?) {
        fun toDomain(): CollectionManualTitle? {
            val identity = ref?.toDomain() ?: return null
            val timestamp = addedAtMillis?.takeIf { it >= 0 } ?: return null
            return CollectionManualTitle(identity, timestamp)
        }
    }

    private fun CollectionTitleRef.toSerializableRef() = SerializableTitleRef(namespace, mediaType.toApiString(), id)
    private fun parseWatchedFilter(value: String?) = CollectionWatchedFilter.entries.firstOrNull { it.name == value }

    @androidx.annotation.Keep
    private data class SerializableSource(
        val provider: String = "addon",
        val scoutThemeId: String? = null,
        val addonId: String? = null,
        val type: String? = null,
        val catalogId: String? = null,
        val genre: String? = null,
        val tmdbSourceType: String? = null,
        val title: String? = null,
        val tmdbId: Int? = null,
        val traktListId: Long? = null,
        val mediaType: String? = null,
        val sortBy: String? = null,
        val sortHow: String? = null,
        val filters: SerializableTmdbFilters? = null
    )

    @androidx.annotation.Keep
    private data class SerializableTmdbFilters(
        val withGenres: String? = null,
        val withoutGenres: String? = null,
        val releaseDateGte: String? = null,
        val releaseDateLte: String? = null,
        val voteAverageGte: Double? = null,
        val voteAverageLte: Double? = null,
        val voteCountGte: Int? = null,
        val withOriginalLanguage: String? = null,
        val withOriginCountry: String? = null,
        val withKeywords: String? = null,
        val withoutKeywords: String? = null,
        val withCompanies: String? = null,
        val withoutCompanies: String? = null,
        val withNetworks: String? = null,
        val year: Int? = null,
        val watchRegion: String? = null,
        val withWatchProviders: String? = null,
        val withoutWatchProviders: String? = null
    )

    @androidx.annotation.Keep
    private data class SerializableCatalogSource(
        val addonId: String,
        val type: String,
        val catalogId: String,
        val genre: String? = null
    )

    private fun Collection.toSerializable() = SerializableCollection(
        id = id,
        title = title,
        backdropImageUrl = backdropImageUrl,
        pinToTop = pinToTop,
        focusGlowEnabled = focusGlowEnabled,
        viewMode = viewMode.name,
        contentCardFormat = contentCardFormat.takeUnless { it == CollectionCardFormat.INHERIT }?.name,
        signatureDynamicHero = signatureDynamicHero.takeIf { it },
        signatureDescription = signatureDescription?.trim()?.take(240)?.ifBlank { null },
        signatureLogoUrl = signatureLogoUrl?.trim()?.ifBlank { null },
        showAllTab = showAllTab,
        watchedFilter = watchedFilter?.name,
        folders = folders.map { folder ->
            SerializableFolder(
                id = folder.id,
                title = folder.title,
                coverImageUrl = folder.coverImageUrl,
                focusGifUrl = folder.focusGifUrl,
                focusGifEnabled = folder.focusGifEnabled,
                coverEmoji = folder.coverEmoji,
                tileShape = folder.tileShape.name,
                hideTitle = folder.hideTitle,
                heroBackdropUrl = folder.heroBackdropUrl,
                heroVideoUrl = folder.heroVideoUrl,
                titleLogoUrl = folder.titleLogoUrl,
                manualTitles = folder.manualTitles.takeIf { it.isNotEmpty() }?.map { SerializableManualTitle(it.ref.toSerializableRef(), it.addedAtMillis) },
                excludedAutomaticTitles = folder.excludedAutomaticTitles.takeIf { it.isNotEmpty() }?.map { it.toSerializableRef() },
                watchedFilter = folder.watchedFilter?.name,
                loadedTitleOrder = folder.loadedTitleOrder?.name?.let { com.google.gson.JsonPrimitive(it) },
                sourceWatchedFilters = folder.sourceWatchedFilters.takeIf { it.isNotEmpty() }?.let { filters ->
                    gson.toJsonTree(filters.mapKeys { it.key.value }.mapValues { it.value.name })
                },
                sources = folder.sources.map { it.toSerializableSource() },
                catalogSources = folder.catalogSources.map { source ->
                    SerializableCatalogSource(
                        addonId = source.addonId,
                        type = source.type,
                        catalogId = source.catalogId,
                        genre = source.genre
                    )
                }
            )
        }
    )

    private fun CollectionSource.toSerializableSource(): SerializableSource {
        return when (this) {
            is ScoutThemeCollectionSource -> SerializableSource(
                provider = "scout_theme", scoutThemeId = themeId
            )
            is AddonCatalogCollectionSource -> SerializableSource(
                provider = "addon",
                addonId = addonId,
                type = type,
                catalogId = catalogId,
                genre = genre
            )
            is TmdbCollectionSource -> SerializableSource(
                provider = "tmdb",
                tmdbSourceType = sourceType.name,
                title = title,
                tmdbId = tmdbId,
                mediaType = mediaType.name,
                sortBy = sortBy,
                filters = filters.toSerializable()
            )
            is TraktCollectionSource -> SerializableSource(
                provider = "trakt",
                title = title,
                traktListId = traktListId,
                mediaType = mediaType.name,
                sortBy = sortBy,
                sortHow = sortHow
            )
        }
    }

    private fun TmdbCollectionFilters.toSerializable() = SerializableTmdbFilters(
        withGenres = withGenres,
        withoutGenres = withoutGenres,
        releaseDateGte = releaseDateGte,
        releaseDateLte = releaseDateLte,
        voteAverageGte = voteAverageGte,
        voteAverageLte = voteAverageLte,
        voteCountGte = voteCountGte,
        withOriginalLanguage = withOriginalLanguage,
        withOriginCountry = withOriginCountry,
        withKeywords = withKeywords,
        withoutKeywords = withoutKeywords,
        withCompanies = withCompanies,
        withoutCompanies = withoutCompanies,
        withNetworks = withNetworks,
        year = year,
        watchRegion = watchRegion,
        withWatchProviders = withWatchProviders,
        withoutWatchProviders = withoutWatchProviders
    )

    /** Identity uses the persisted query, independent of labels, ordering and tab position. */
    internal fun sourceIdentity(source: CollectionSource): CollectionSourceIdentity {
        val query = gson.toJsonTree(source.toSerializableSource().copy(
            title = null, sortBy = null, sortHow = null
        )).asJsonObject
        fun canonical(element: com.google.gson.JsonElement): String =
            if (element.isJsonObject) element.asJsonObject.entrySet().sortedBy { it.key }
                .joinToString(",", "{", "}") { (key, value) ->
                    com.google.gson.JsonPrimitive(key).toString() + ":" + canonical(value)
                }
            else element.toString()
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(canonical(query).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) }
        return CollectionSourceIdentity("v1:$digest")
    }

    private fun parseSourceWatchedFilters(raw: com.google.gson.JsonElement?): Map<CollectionSourceIdentity, CollectionWatchedFilter> =
        raw?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet().orEmpty().mapNotNull { (key, value) ->
            if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) null
            else parseWatchedFilter(value.asString)?.let { CollectionSourceIdentity(key) to it }
        }.toMap()

    private fun SerializableCollection.toDomain() = Collection(
        id = id,
        title = title,
        backdropImageUrl = backdropImageUrl,
        pinToTop = pinToTop,
        focusGlowEnabled = focusGlowEnabled ?: true,
        viewMode = FolderViewMode.fromString(viewMode),
        contentCardFormat = CollectionCardFormat.fromStored(contentCardFormat),
        signatureDynamicHero = signatureDynamicHero == true,
        signatureDescription = signatureDescription?.trim()?.take(240)?.ifBlank { null },
        signatureLogoUrl = signatureLogoUrl?.trim()?.ifBlank { null },
        showAllTab = showAllTab,
        watchedFilter = parseWatchedFilter(watchedFilter),
        folders = folders.map { folder ->
            CollectionFolder(
                id = folder.id,
                title = folder.title,
                coverImageUrl = folder.coverImageUrl,
                focusGifUrl = folder.focusGifUrl,
                focusGifEnabled = folder.focusGifEnabled ?: true,
                coverEmoji = folder.coverEmoji,
                tileShape = PosterShape.fromString(folder.tileShape),
                hideTitle = folder.hideTitle,
                heroBackdropUrl = folder.heroBackdropUrl,
                heroVideoUrl = folder.heroVideoUrl,
                titleLogoUrl = folder.titleLogoUrl,
                manualTitles = folder.manualTitles.orEmpty().mapNotNull { it?.toDomain() }.distinctBy { it.ref },
                excludedAutomaticTitles = folder.excludedAutomaticTitles.orEmpty().mapNotNull { it?.toDomain() }.distinct(),
                watchedFilter = parseWatchedFilter(folder.watchedFilter),
                sourceWatchedFilters = parseSourceWatchedFilters(folder.sourceWatchedFilters),
                loadedTitleOrder = folder.loadedTitleOrder?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString?.let { value -> CollectionLoadedOrder.entries.firstOrNull { it.name == value } },
                sources = folder.sources?.mapNotNull { it.toDomainSource() }
                    ?: folder.catalogSources.orEmpty().map { source ->
                        AddonCatalogCollectionSource(
                            addonId = source.addonId,
                            type = source.type,
                            catalogId = source.catalogId,
                            genre = source.genre
                        )
                    }
            )
        }
    )

    private fun SerializableSource.toDomainSource(): CollectionSource? {
        return when (provider.lowercase()) {
            "scout_theme" -> ScoutThemeCollectionSource.parse(scoutThemeId)
            "tmdb" -> {
                val type = tmdbSourceType?.let { raw ->
                    runCatching { TmdbCollectionSourceType.valueOf(raw.uppercase()) }.getOrNull()
                } ?: return null
                val sourceSortBy = sortBy?.takeIf { it.isNotBlank() } ?: TmdbCollectionSort.POPULAR_DESC.value
                val normalizedSortBy = if (
                    type in setOf(TmdbCollectionSourceType.LIST, TmdbCollectionSourceType.COLLECTION) &&
                    sourceSortBy == TmdbCollectionSort.POPULAR_DESC.value
                ) {
                    TmdbCollectionSort.ORIGINAL.value
                } else {
                    sourceSortBy
                }
                TmdbCollectionSource(
                    sourceType = type,
                    title = title?.takeIf { it.isNotBlank() } ?: type.name.lowercase().replaceFirstChar { it.uppercase() },
                    tmdbId = tmdbId,
                    mediaType = mediaType?.let { raw ->
                        runCatching { TmdbCollectionMediaType.valueOf(raw.uppercase()) }.getOrNull()
                    } ?: TmdbCollectionMediaType.MOVIE,
                    sortBy = normalizedSortBy,
                    filters = filters?.toDomain() ?: TmdbCollectionFilters()
                )
            }
            "trakt" -> {
                val id = traktListId?.takeIf { it > 0L } ?: return null
                TraktCollectionSource(
                    title = title?.takeIf { it.isNotBlank() }
                        ?: string(R.string.collections_editor_trakt_list_with_id, id),
                    traktListId = id,
                    mediaType = mediaType?.let { raw ->
                        runCatching { TmdbCollectionMediaType.valueOf(raw.uppercase()) }.getOrNull()
                    } ?: TmdbCollectionMediaType.MOVIE,
                    sortBy = TraktListSort.normalize(sortBy),
                    sortHow = TraktSortHow.normalize(sortHow)
                )
            }
            "addon" -> {
                val sourceAddonId = addonId?.takeIf { it.isNotBlank() } ?: return null
                val sourceType = type?.takeIf { it.isNotBlank() } ?: return null
                val sourceCatalogId = catalogId?.takeIf { it.isNotBlank() } ?: return null
                AddonCatalogCollectionSource(
                    addonId = sourceAddonId,
                    type = sourceType,
                    catalogId = sourceCatalogId,
                    genre = genre
                )
            }
            else -> null // Never impersonate an addon for an unknown explicit origin.
        }
    }

    private fun SerializableTmdbFilters.toDomain() = TmdbCollectionFilters(
        withGenres = withGenres,
        withoutGenres = withoutGenres,
        releaseDateGte = releaseDateGte,
        releaseDateLte = releaseDateLte,
        voteAverageGte = voteAverageGte,
        voteAverageLte = voteAverageLte,
        voteCountGte = voteCountGte,
        withOriginalLanguage = withOriginalLanguage,
        withOriginCountry = withOriginCountry,
        withKeywords = withKeywords,
        withoutKeywords = withoutKeywords,
        withCompanies = withCompanies,
        withoutCompanies = withoutCompanies,
        withNetworks = withNetworks,
        year = year,
        watchRegion = watchRegion,
        withWatchProviders = withWatchProviders,
        withoutWatchProviders = withoutWatchProviders
    )
}
