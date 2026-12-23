package com.nuvio.tv.data.local

import android.util.Log
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.google.gson.Gson
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.model.WatchedMutationKey
import com.nuvio.tv.domain.model.mutationKey
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.sync.withLock
import com.nuvio.tv.core.scout.validForDisk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WatchedItemsPreferences @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "watched_items_preferences"
        private const val TAG = "WatchedItemsPrefs"
    }

    // A reused numeric profile ID receives a different DataStore generation.
    private val owners = ConcurrentHashMap<DataStore<Preferences>, WatchedItemsOwner>()
    private fun owner(profileId: Int, generation: WatchedItemsGeneration? = null): WatchedItemsOwner {
        if (generation != null) {
            require(generation.profileId == profileId) { "Watched generation belongs to another profile" }
            (generation.owner.store as? ProfileStoreLifetime)?.checkActive()
            return generation.owner
        }
        val store = factory.get(profileId, FEATURE)
        val result = owners.computeIfAbsent(store) {
            WatchedItemsOwner(store) { retired -> owners.remove(store, retired) }
        }
        // Retirement can finish before computeIfAbsent publishes its new entry.
        if ((store as? ProfileStoreLifetime)?.retired?.value == true) owners.remove(store, result)
        return result
    }

    internal fun captureGeneration(profileId: Int): WatchedItemsGeneration {
        val owner = owner(profileId)
        return WatchedItemsGeneration(profileId, owner, owner.captureEpoch())
    }

    internal suspend fun decodeStats(profileId: Int): Pair<Long, Long> = owner(profileId).decodeStats()

    private val gson = Gson()
    private val watchedItemsKey = stringSetPreferencesKey("watched_items")
    private val lastSuccessfulPushMsKey = longPreferencesKey("last_successful_watched_push_ms")
    private val deltaCursorKey = longPreferencesKey("watched_items_delta_cursor")
    private val deltaInitializedKey = booleanPreferencesKey("watched_items_delta_initialized")

    suspend fun getLastSuccessfulPushMs(profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null): Long {
        val prefs = owner(profileId, generation).readPreferences(generation?.epoch)
        return prefs[lastSuccessfulPushMsKey] ?: 0L
    }

    /**
     * Advances the stored push point, never lowering it. The comparison happens inside
     * the edit, so two pushes finishing out of order cannot leave the older one on disk.
     * Nothing needs to lower it: deleting a profile removes the whole store.
     */
    suspend fun advanceLastSuccessfulPushMs(timestampMs: Long, profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null) {
        owner(profileId, generation).edit(expectedEpoch = generation?.epoch) { prefs, decoder ->
            val stored = prefs[lastSuccessfulPushMsKey] ?: 0L
            prefs[lastSuccessfulPushMsKey] = maxOf(stored, timestampMs)
        }
    }

    suspend fun getDeltaCursor(profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null): Long {
        val prefs = owner(profileId, generation).readPreferences(generation?.epoch)
        return prefs[deltaCursorKey] ?: 0L
    }

    suspend fun isDeltaInitialized(profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null): Boolean {
        val prefs = owner(profileId, generation).readPreferences(generation?.epoch)
        return prefs[deltaInitializedKey] ?: false
    }

    suspend fun setDeltaState(cursor: Long, initialized: Boolean = true, profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null) {
        owner(profileId, generation).edit(expectedEpoch = generation?.epoch) { prefs, decoder ->
            prefs[deltaCursorKey] = cursor.coerceAtLeast(0L)
            prefs[deltaInitializedKey] = initialized
        }
        Log.d(TAG, "setDeltaState: profile=$profileId cursor=${cursor.coerceAtLeast(0L)} initialized=$initialized")
    }

    internal val allItems: Flow<List<WatchedItem>> = profileManager.activeProfileId.flatMapLatest { pid ->
        val store = try { owner(pid).store } catch (error: kotlinx.coroutines.CancellationException) {
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw error
            null
        }
        val changes = (store as? ProfileStoreLifetime)?.generations
            ?: if (store == null) factory.historyGenerationChanges else null
        if (changes != null) changes.flatMapLatest {
            if (factory.isProfileDeleted(pid)) kotlinx.coroutines.flow.flowOf(emptyList<WatchedItem>())
            else try { observeAllItems(pid) } catch (error: kotlinx.coroutines.CancellationException) {
                if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw error
                kotlinx.coroutines.flow.flowOf(emptyList<WatchedItem>())
            }
        } else observeAllItems(pid)
    }.distinctUntilChanged()

    fun observeAllItems(profileId: Int): Flow<List<WatchedItem>> = owner(profileId).observe()

    fun isWatched(contentId: String, season: Int? = null, episode: Int? = null): Flow<Boolean> {
        return allItems.map { items ->
            items.any { item ->
                item.contentId == contentId &&
                    item.season == season &&
                    item.episode == episode
            }
        }.distinctUntilChanged()
    }

    fun getWatchedEpisodesForContent(
        contentId: String,
        profileId: Int = profileManager.activeProfileId.value
    ): Flow<Set<Pair<Int, Int>>> {
        return observeAllItems(profileId).map { items ->
            items.filter { it.contentId == contentId && it.season != null && it.episode != null }
                .map { it.season!! to it.episode!! }
                .toSet()
        }.distinctUntilChanged()
    }

    fun getWatchedEpisodesWithTimestamps(contentId: String): Flow<Map<Pair<Int, Int>, Long>> {
        return allItems.map { items ->
            items.filter { it.contentId == contentId && it.season != null && it.episode != null }
                .associate { (it.season!! to it.episode!!) to it.watchedAt }
        }.distinctUntilChanged()
    }

    suspend fun markAsWatched(
        item: WatchedItem,
        profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null
    ) {
        owner(profileId, generation).edit(expectedEpoch = generation?.epoch) { preferences, decoder ->
            val current = preferences[watchedItemsKey] ?: emptySet()
            val itemKey = item.mutationKey()
            decoder.decode(current)
            val filtered = current.filterNot { json ->
                decoder.key(json) == itemKey
            }
            preferences[watchedItemsKey] = filtered.toSet() + gson.toJson(item)
        }
    }

    suspend fun markAsWatchedBatch(
        items: List<WatchedItem>,
        profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null
    ) {
        if (items.isEmpty()) return
        owner(profileId, generation).edit(expectedEpoch = generation?.epoch) { preferences, decoder ->
            val current = preferences[watchedItemsKey] ?: emptySet()
            val newKeys = items.map { it.mutationKey() }.toSet()
            decoder.decode(current)
            val filtered = current.filterNot { json ->
                decoder.key(json) in newKeys
            }
            preferences[watchedItemsKey] = filtered.toSet() + items.map { gson.toJson(it) }
        }
    }

    suspend fun unmarkAsWatched(
        contentId: String,
        season: Int? = null,
        episode: Int? = null,
        profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null
    ) {
        val removeKey = WatchedMutationKey(contentId, season, episode)
        owner(profileId, generation).edit(expectedEpoch = generation?.epoch) { preferences, decoder ->
            val current = preferences[watchedItemsKey] ?: emptySet()
            decoder.decode(current)
            val filtered = current.filterNot { json ->
                decoder.key(json) == removeKey
            }
            preferences[watchedItemsKey] = filtered.toSet()
        }
    }

    suspend fun unmarkAsWatchedBatch(
        contentId: String,
        episodes: List<Pair<Int, Int>>,
        profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null
    ) {
        if (episodes.isEmpty()) return
        val removeKeys = episodes.map { (s, e) -> WatchedMutationKey(contentId, s, e) }.toSet()
        owner(profileId, generation).edit(expectedEpoch = generation?.epoch) { preferences, decoder ->
            val current = preferences[watchedItemsKey] ?: emptySet()
            decoder.decode(current)
            val filtered = current.filterNot { json ->
                decoder.key(json) in removeKeys
            }
            preferences[watchedItemsKey] = filtered.toSet()
        }
    }

    suspend fun getAllItems(profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null): List<WatchedItem> =
        owner(profileId, generation).readItems(generation?.epoch)

    suspend fun mergeRemoteItems(remoteItems: List<WatchedItem>, profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null) {
        owner(profileId, generation).edit(expectedEpoch = generation?.epoch) { preferences, decoder ->
            val current = preferences[watchedItemsKey] ?: emptySet()
            val localItems = decoder.decode(current)
            val localKeys = localItems.map { Triple(it.contentId, it.season, it.episode) }.toSet()

            val newItems = remoteItems.filter { remote ->
                Triple(remote.contentId, remote.season, remote.episode) !in localKeys
            }

            if (newItems.isNotEmpty()) {
                preferences[watchedItemsKey] = current + newItems.map { gson.toJson(it) }.toSet()
            }
        }
    }

    suspend fun applyRemoteChanges(
        upserts: List<WatchedItem>,
        deletes: List<Triple<String, Int?, Int?>>,
        pendingUpsertKeys: Set<WatchedMutationKey> = emptySet(),
        pendingDeleteKeys: Set<WatchedMutationKey> = emptySet(),
        profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null
    ) {
        if (upserts.isEmpty() && deletes.isEmpty()) {
            Log.d(TAG, "applyRemoteChanges: no changes for profile $profileId")
            return
        }
        var beforeCount = 0
        var afterCount = 0
        owner(profileId, generation).edit(expectedEpoch = generation?.epoch) { preferences, decoder ->
            val current = preferences[watchedItemsKey] ?: emptySet()
            beforeCount = current.size
            val itemsByKey = linkedMapOf<Triple<String, Int?, Int?>, WatchedItem>()
            decoder.decode(current).forEach { item ->
                itemsByKey[Triple(item.contentId, item.season, item.episode)] = item
            }
            deletes.forEach { (contentId, season, episode) ->
                val mutationKey = WatchedMutationKey(contentId, season, episode)
                if (mutationKey !in pendingUpsertKeys) {
                    itemsByKey.remove(Triple(contentId, season, episode))
                }
            }
            upserts.forEach { item ->
                val mutationKey = item.mutationKey()
                when {
                    mutationKey in pendingDeleteKeys -> itemsByKey.remove(
                        Triple(item.contentId, item.season, item.episode)
                    )
                    mutationKey !in pendingUpsertKeys -> itemsByKey[
                        Triple(item.contentId, item.season, item.episode)
                    ] = item
                }
            }
            preferences[watchedItemsKey] = itemsByKey.values
                .map { gson.toJson(it) }
                .toSet()
            afterCount = itemsByKey.size
        }
        Log.d(TAG, "applyRemoteChanges: profile=$profileId before=$beforeCount after=$afterCount upserts=${upserts.size} deletes=${deletes.size}")
    }

    suspend fun replaceWithRemoteItems(
        remoteItems: List<WatchedItem>,
        pendingUpsertKeys: Set<WatchedMutationKey> = emptySet(),
        pendingDeleteKeys: Set<WatchedMutationKey> = emptySet(),
        lastSuccessfulPushMs: Long? = null,
        profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null
    ): Boolean {
        var preservedLocalItems = false
        owner(profileId, generation).edit(expectedEpoch = generation?.epoch) { preferences, decoder ->
            val current = preferences[watchedItemsKey] ?: emptySet()
            Log.d(TAG, "replaceWithRemoteItems: profile=$profileId current=${current.size} remote=${remoteItems.size}")
            val deduped = linkedMapOf<Triple<String, Int?, Int?>, WatchedItem>()
            remoteItems.filterNot { it.mutationKey() in pendingDeleteKeys }.forEach { item ->
                deduped[Triple(item.contentId, item.season, item.episode)] = item
            }
            val localItems = decoder.decode(current)
            localItems.forEach { localItem ->
                val mutationKey = localItem.mutationKey()
                val itemKey = Triple(localItem.contentId, localItem.season, localItem.episode)
                if (ServerItemRef.isServerId(localItem.contentId)) {
                    deduped[itemKey] = localItem
                    return@forEach
                }
                val preservePendingUpsert = mutationKey in pendingUpsertKeys
                val preserveAfterPush = mutationKey !in pendingDeleteKeys &&
                    itemKey !in deduped &&
                    lastSuccessfulPushMs != null &&
                    localItem.watchedAt > lastSuccessfulPushMs
                if (preservePendingUpsert || preserveAfterPush) {
                    deduped[itemKey] = localItem
                    preservedLocalItems = true
                }
            }
            preferences[watchedItemsKey] = deduped.values
                .map { gson.toJson(it) }
                .toSet()
            Log.d(TAG, "replaceWithRemoteItems: profile=$profileId stored=${deduped.size} preservedLocal=$preservedLocalItems")
        }
        return preservedLocalItems
    }

    suspend fun clearAll(profileId: Int = profileManager.activeProfileId.value, generation: WatchedItemsGeneration? = null) {
        owner(profileId, generation).edit(expectedEpoch = generation?.epoch, reset = true) { preferences, decoder ->
            preferences.remove(watchedItemsKey)
            preferences.remove(deltaCursorKey)
            preferences.remove(deltaInitializedKey)
        }
    }

}

internal const val REPLAY_EVENT_STORE = "danplus_replay_events_v1"
internal const val FAMILY_CONSENT_STORE = "danplus_family_consent_v1"
internal const val REPLAY_RECOVERY_STORE = "danplus_replay_recovery_v1"

/** Local persistence only. Caller must capture actual owner and authorization.
 * No automatic publication, remote sync, legacy conversion or backup restore.
 */
internal class ReplayEventStore(
    private val store: ProfileStoreLifetime,
    private val owner: com.nuvio.tv.core.scout.ReplayHistoryOwner,
    private val current: () -> Boolean
) {
    private val key = stringSetPreferencesKey("events_v1")
    private val aggregateKey = stringSetPreferencesKey("item_counts_v1")
    private val continuationKey = androidx.datastore.preferences.core.stringPreferencesKey("continuation_v1")
    private val codec = Gson()
    internal data class DurableContinuation(
        val version: Int, val process: String, val revision: Long, val generation: Long,
        val checkpoint: com.nuvio.tv.core.scout.ReplayPlaybackEvidence.Continuation
    )
    private data class ItemCount(val item: com.nuvio.tv.core.scout.ReplayHistoryIndex.ItemKey, val count: Int)
    private data class Snapshot(
        val events: Map<java.util.UUID, com.nuvio.tv.core.scout.ReplayHistoryEvent>,
        val counts: Map<com.nuvio.tv.core.scout.ReplayHistoryIndex.ItemKey, Int>
    )
    private fun checkCurrent() {
        store.checkActive()
        check(owner.valid() && current()) { "Replay owner no longer current" }
    }
    private fun decode(prefs: Preferences): Snapshot {
        val events = prefs[key].orEmpty().map { raw ->
            val event = checkNotNull(codec.fromJson(raw, com.nuvio.tv.core.scout.ReplayHistoryEvent::class.java))
            checkNotNull(event.eventId)
            check(codec.toJson(event) == raw) { "Invalid replay record" }
            event
        }
        val validated = checkNotNull(com.nuvio.tv.core.scout.ReplayHistoryIndex.validatedEvents(owner, events)) {
            "Invalid replay history"
        }
        // Events are authoritative. Derived counts never grant ownership or
        // create records. Reconstruct if missing/stale (including older writers).
        return Snapshot(validated, com.nuvio.tv.core.scout.ReplayHistoryIndex.countItems(validated.values))
    }
    private suspend fun readSnapshot(): Snapshot {
        checkCurrent()
        val snapshot = decode(store.data.first())
        checkCurrent()
        return snapshot
    }
    suspend fun snapshot(): List<com.nuvio.tv.core.scout.ReplayHistoryEvent> =
        readSnapshot().events.values.toList()

    suspend fun index(): com.nuvio.tv.core.scout.ReplayHistoryIndex {
        val snapshot = readSnapshot()
        return com.nuvio.tv.core.scout.ReplayHistoryIndex.fromValidated(snapshot.events, snapshot.counts)
    }

    private fun decodeContinuation(raw: String): DurableContinuation {
        val record = requireNotNull(codec.fromJson(raw, DurableContinuation::class.java))
        require(record.version == 1 && record.process.isNotBlank() &&
            record.checkpoint.validForDisk(owner) && codec.toJson(record) == raw) { "Invalid replay continuation" }
        return record
    }
    suspend fun retainDurable(record: DurableContinuation) {
        checkCurrent()
        val raw = codec.toJson(record)
        require(decodeContinuation(raw) == record)
        store.updateData { prefs ->
            checkCurrent()
            if (record.checkpoint.eventId in decode(prefs).events) prefs
            else prefs.toMutablePreferences().apply { this[continuationKey] = raw }.toPreferences()
        }
        checkCurrent()
    }
    // Atomic single-use claim; same process uses exact selection/generation.
    // A new process must still own the same non-retired account/profile store.
    suspend fun takeDurable(process: String, revision: Long, generation: Long):
        com.nuvio.tv.core.scout.ReplayPlaybackEvidence.Continuation? {
        checkCurrent()
        var result: com.nuvio.tv.core.scout.ReplayPlaybackEvidence.Continuation? = null
        store.updateData { prefs ->
            checkCurrent()
            result = null
            val raw = prefs[continuationKey] ?: return@updateData prefs
            val record = decodeContinuation(raw)
            val valid = record.process != process ||
                (record.revision == revision && record.generation == generation)
            if (valid && record.checkpoint.eventId !in decode(prefs).events) result = record.checkpoint
            checkCurrent()
            prefs.toMutablePreferences().apply { remove(continuationKey) }.toPreferences()
        }
        checkCurrent()
        return result
    }

    // Both event bytes and the derived per-item projection commit in one edit.
    // Validate old records on every edit; increase counts only for novel IDs.
    // A legacy/mismatched projection is repaired from valid events, not trusted.
    private suspend fun commit(
        verified: Map<java.util.UUID, com.nuvio.tv.core.scout.ReplayHistoryEvent>,
        authorized: () -> Boolean = { true }
    ) {
        check(authorized()) { "Replay recovery not authorized" }
        checkCurrent()
        store.updateData { prefs ->
            checkCurrent()
            check(authorized()) { "Replay recovery authorization expired" }
            val before = decode(prefs)
            val counts = before.counts.toMutableMap()
            val additions = linkedSetOf<String>()
            for ((id, event) in verified) {
                val previous = before.events[id]
                check(previous == null || previous == event) { "Conflicting replay identity" }
                if (previous == null) {
                    additions.add(codec.toJson(event))
                    val item = com.nuvio.tv.core.scout.ReplayHistoryIndex.itemKey(event)
                    counts[item] = Math.addExact(counts[item] ?: 0, 1)
                }
            }
            val projection = counts.mapTo(linkedSetOf()) { (item, count) -> codec.toJson(ItemCount(item, count)) }
            checkCurrent()
            check(authorized()) { "Replay recovery authorization expired" }
            val clearContinuation = prefs[continuationKey]?.let { raw ->
                // Preserve malformed evidence for diagnosis without blocking an
                // independently verified completion.
                runCatching { decodeContinuation(raw).checkpoint.eventId in verified }.getOrDefault(false)
            } == true
            if (additions.isEmpty() && prefs[aggregateKey] == projection && !clearContinuation) prefs
            else prefs.toMutablePreferences().apply {
                if (additions.isNotEmpty()) this[key] = prefs[key].orEmpty() + additions
                this[aggregateKey] = projection
                if (clearContinuation) remove(continuationKey)
            }.toPreferences()
        }
        checkCurrent()
    }

    // Local artifact codec only. No file picker, network, backup integration,
    // implicit approval, consent import or automatic writing of private data.
    // The caller must retain the receipt separately in a trusted context;
    // a digest supplied by an untrusted artifact is NOT proof of provenance.
    internal data class RecoveryArtifact(val payload: String, val sha256: String) {
        override fun toString() = "ReplayRecoveryArtifact(redacted)"
    }
    private data class RecoveryPayload(
        val version: Int,
        val owner: com.nuvio.tv.core.scout.ReplayHistoryOwner,
        val events: List<com.nuvio.tv.core.scout.ReplayHistoryEvent>
    )
    private fun recoveryDigest(payload: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(java.util.Locale.ROOT, it.toInt() and 0xff) }

    suspend fun exportRecoveryArtifact(): RecoveryArtifact {
        val verified = readSnapshot()
        val payload = codec.toJson(RecoveryPayload(1, owner, verified.events.values.sortedBy { it.eventId }))
        checkCurrent()
        return RecoveryArtifact(payload, recoveryDigest(payload))
    }

    // Only the independently retained, explicitly approved receipt is accepted.
    // Owner and live approval are checked before parsing and during the edit.
    // Conflicts fail atomically; the existing event store is never replaced.
    suspend fun restoreRecoveryArtifact(
        payload: String,
        approvedSha256: String,
        authorized: () -> Boolean
    ) {
        checkCurrent()
        check(authorized()) { "Replay recovery not authorized" }
        commit(verifyRecoveryArtifact(RecoveryArtifact(payload, approvedSha256)), authorized)
    }

    internal fun verifyRecoveryArtifact(artifact: RecoveryArtifact):
        Map<java.util.UUID, com.nuvio.tv.core.scout.ReplayHistoryEvent> {
        checkCurrent()
        val payload = artifact.payload
        val approvedSha256 = artifact.sha256
        require(approvedSha256.matches(Regex("[0-9A-F]{64}")) &&
            recoveryDigest(payload) == approvedSha256) { "Replay recovery integrity mismatch" }
        val decoded = requireNotNull(codec.fromJson(payload, RecoveryPayload::class.java))
        require(decoded.version == 1 && decoded.owner == owner) { "Replay recovery owner or version mismatch" }
        require(codec.toJson(decoded) == payload) { "Invalid replay recovery artifact" }
        val events = requireNotNull(decoded.events)
        require(events.all { it.eventId != null }) { "Missing replay event identity" }
        val verified = requireNotNull(com.nuvio.tv.core.scout.ReplayHistoryIndex.validatedEvents(owner, events))
        require(verified.size == events.size) { "Duplicate recovery event" }
        checkCurrent()
        return verified
    }

    // Explicit same-owner recovery of verified events only. Never replace
    // existing records or infer historical events. Import transport is separate.
    suspend fun mergeRecovered(events: List<com.nuvio.tv.core.scout.ReplayHistoryEvent>) {
        checkCurrent()
        val verified = requireNotNull(com.nuvio.tv.core.scout.ReplayHistoryIndex.validatedEvents(owner, events.toList()))
        commit(verified)
    }

    suspend fun append(event: com.nuvio.tv.core.scout.ReplayHistoryEvent) {
        checkCurrent()
        require(event.valid() && event.owner == owner)
        commit(mapOf(event.eventId to event))
    }
}

/** Explicit private copy; no external transport, reset or consent import. */
internal class ReplayLocalRecoveryVault(
    private val vault: ProfileStoreLifetime,
    private val source: ReplayEventStore,
    private val current: () -> Boolean
) {
    private val payload = androidx.datastore.preferences.core.stringPreferencesKey("payload_v1")
    private val receipt = androidx.datastore.preferences.core.stringPreferencesKey("receipt_v1")
    internal data class Preview(val artifact: ReplayEventStore.RecoveryArtifact, val count: Int) {
        override fun toString() = "ReplayLocalRecoveryPreview(redacted)"
    }
    private fun checkOwner() { vault.checkActive(); check(current()) { "Replay recovery owner changed" } }
    private fun decode(prefs: Preferences): Preview? {
        val bytes = prefs[payload]
        val hash = prefs[receipt]
        if (bytes == null && hash == null) return null
        val artifact = ReplayEventStore.RecoveryArtifact(requireNotNull(bytes),requireNotNull(hash))
        return Preview(artifact, source.verifyRecoveryArtifact(artifact).size)
    }
    suspend fun preview(): Preview? {
        checkOwner()
        val saved = decode(vault.data.first())
        checkOwner()
        return saved
    }
    suspend fun save(authorized: () -> Boolean) {
        checkOwner(); check(authorized())
        val artifact = source.exportRecoveryArtifact()
        val records = source.verifyRecoveryArtifact(artifact)
        vault.updateData { prefs ->
            checkOwner(); check(authorized())
            val before = decode(prefs)
            if (before != null) {
                val old = source.verifyRecoveryArtifact(before.artifact)
                check(old.all { (id,event) -> records[id] == event }) { "Recovery copy would lose verified events" }
            }
            checkOwner(); check(authorized())
            prefs.toMutablePreferences().apply {
                this[payload] = artifact.payload
                this[receipt] = artifact.sha256
            }.toPreferences()
        }
        checkOwner()
    }
    suspend fun restore(approved: Preview, authorized: () -> Boolean) {
        checkOwner(); check(authorized())
        check(requireNotNull(preview()) == approved) { "Recovery copy changed after approval" }
        source.restoreRecoveryArtifact(approved.artifact.payload, approved.artifact.sha256) {
            authorized() && current() && !vault.retired.value
        }
        checkOwner()
    }
}

internal data class FamilyConsentPreference(val revision: Long, val enabled: Boolean)

/** Persisted preference, not permission to publish or a stored publication.
 * Compare-and-set rejects stale decisions after revocation. No shadow recovery.
 */
internal class FamilyConsentStore(
    private val store: ProfileStoreLifetime,
    private val owner: com.nuvio.tv.core.scout.ReplayHistoryOwner,
    private val current: () -> Boolean
) {
    private val identity = androidx.datastore.preferences.core.stringPreferencesKey("owner_v1")
    private val revision = longPreferencesKey("revision_v1")
    private val enabled = booleanPreferencesKey("enabled_v1")
    private val encoded = Gson().toJson(owner)
    private fun checkCurrent() {
        store.checkActive()
        check(owner.valid() && current()) { "Consent owner no longer current" }
    }
    private fun decode(prefs: Preferences): FamilyConsentPreference {
        if (prefs.asMap().isEmpty()) return FamilyConsentPreference(0, false)
        check(prefs[identity] == encoded) { "Consent owner mismatch" }
        val rev = checkNotNull(prefs[revision])
        check(rev > 0)
        return FamilyConsentPreference(rev, checkNotNull(prefs[enabled]))
    }
    suspend fun read(): FamilyConsentPreference {
        checkCurrent()
        val value = decode(store.data.first())
        checkCurrent()
        return value
    }
    suspend fun choose(expectedRevision: Long, allow: Boolean): FamilyConsentPreference {
        checkCurrent()
        val saved = store.updateData { prefs ->
            checkCurrent()
            val before = decode(prefs)
            check(before.revision == expectedRevision && before.revision < Long.MAX_VALUE) { "Stale consent decision" }
            prefs.toMutablePreferences().apply {
                this[identity] = encoded
                this[revision] = before.revision + 1
                this[enabled] = allow
            }.toPreferences()
        }
        checkCurrent()
        return decode(saved)
    }
}

/** Process-scoped local completion writer. A confirmed event must not be
 * cancelled merely because navigation disposes the playback ViewModel.
 * The captured profile/account/revision/generation remains mandatory.
 */
internal data class ReplayCommitBinding(
    val profile: com.nuvio.tv.core.scout.ProfileHistoryOwner,
    val owner: com.nuvio.tv.core.scout.ReplayHistoryOwner
)

@Singleton
class ReplayEventCommitter internal constructor(
    private val auth: com.nuvio.tv.core.auth.AuthManager,
    private val profiles: ProfileManager,
    private val factory: ProfileDataStoreFactory,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val onFailure: () -> Unit
) {
    @Inject constructor(
        auth: com.nuvio.tv.core.auth.AuthManager,
        profiles: ProfileManager,
        factory: ProfileDataStoreFactory
    ) : this(auth, profiles, factory,
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO),
        { Log.w("ReplayHistory", "Local replay event not saved") })

    private fun readBinding(): ReplayCommitBinding? {
        val account = auth.currentUserId?.takeIf { it.isNotBlank() } ?: return null
        if (!auth.hasLiveSession()) return null
        val profile = com.nuvio.tv.core.scout.profileHistoryOwner(
            profiles.activeProfileId.value, profiles.profileSelectionRevision.value,
            profiles.profileHistoryGenerationChanges.value, profiles.activeProfileReady.value,
            profiles.profiles.value.map { it.id to it.serverProfileId }) ?: return null
        val stable = profile.stableId ?: return null
        return ReplayCommitBinding(profile, com.nuvio.tv.core.scout.ReplayHistoryOwner(account, stable))
            .takeIf { auth.currentUserId == account && auth.hasLiveSession() }
    }

    internal fun capture(): ReplayCommitBinding? {
        val binding = readBinding() ?: return null
        return binding.takeIf { readBinding() == binding }
    }

    internal fun isCurrent(binding: ReplayCommitBinding): Boolean = capture() == binding

    // Process-only and single-use. Exact account/profile generation binding.
    private var replayContinuation: Pair<ReplayCommitBinding,
        com.nuvio.tv.core.scout.ReplayPlaybackEvidence.Continuation>? = null

    @Synchronized
    internal fun retainContinuation(binding: ReplayCommitBinding,
        checkpoint: com.nuvio.tv.core.scout.ReplayPlaybackEvidence.Continuation) {
        if (!isCurrent(binding) || checkpoint.owner != binding.owner) {
            replayContinuation = null
            return
        }
        replayContinuation = binding to checkpoint
    }

    @Synchronized
    internal fun takeContinuation(binding: ReplayCommitBinding):
        com.nuvio.tv.core.scout.ReplayPlaybackEvidence.Continuation? {
        val saved = replayContinuation
        replayContinuation = null
        return saved?.second?.takeIf { saved.first == binding && isCurrent(binding) }
    }

    private val durableMutex = kotlinx.coroutines.sync.Mutex()
    private val processIdentity = java.util.UUID.randomUUID().toString()

    private fun eventStore(binding: ReplayCommitBinding): ReplayEventStore {
        check(isCurrent(binding))
        val lifetime = factory.get(binding.profile.id, REPLAY_EVENT_STORE) as? ProfileStoreLifetime
            ?: error("Replay storage unavailable")
        return ReplayEventStore(lifetime, binding.owner) { isCurrent(binding) }
    }
    // Ordered admission before any storage operation. All work is off the player thread.
    internal fun retainDurableContinuation(binding: ReplayCommitBinding,
        checkpoint: com.nuvio.tv.core.scout.ReplayPlaybackEvidence.Continuation): kotlinx.coroutines.Job? {
        if (!isCurrent(binding) || !checkpoint.validForDisk(binding.owner)) return null
        return scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            durableMutex.withLock {
                yield()
                try {
                    if (isCurrent(binding)) eventStore(binding).retainDurable(
                        ReplayEventStore.DurableContinuation(1, processIdentity,
                            binding.profile.revision, binding.profile.generation, checkpoint))
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { onFailure() }
            }
        }
    }
    internal suspend fun takeDurableContinuation(binding: ReplayCommitBinding):
        com.nuvio.tv.core.scout.ReplayPlaybackEvidence.Continuation? = durableMutex.withLock {
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (!isCurrent(binding)) null else eventStore(binding).takeDurable(processIdentity,
                    binding.profile.revision, binding.profile.generation)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { onFailure(); null }
    }

    internal fun submit(binding: ReplayCommitBinding,
        event: com.nuvio.tv.core.scout.ReplayHistoryEvent): kotlinx.coroutines.Job? {
        if (!event.valid() || event.owner != binding.owner || !isCurrent(binding)) return null
        return scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            durableMutex.withLock {
                yield()
                try {
                    if (isCurrent(binding)) eventStore(binding).append(event)
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { onFailure() }
            }
        }
    }
}
