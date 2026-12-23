package com.nuvio.tv.core.sync

import android.util.Log
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.logging.forLog
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CollectionsDataStore
import com.nuvio.tv.data.remote.supabase.SupabaseCollectionBlob
import io.github.jan.supabase.postgrest.Postgrest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "CollectionSyncService"

internal fun collectionPushPayload(json: String?): JsonElement {
    check(!json.isNullOrBlank()) { "Collection sync requires initialized local snapshot" }
    val payload = Json.parseToJsonElement(json)
    require(payload is JsonArray) { "Invalid collection snapshot" }
    return payload
}

@Singleton
class CollectionSyncService @Inject constructor(
    private val postgrest: Postgrest,
    private val authManager: AuthManager,
    private val collectionsDataStore: CollectionsDataStore,
    private val profileManager: ProfileManager,
    private val syncClientIdentity: SyncClientIdentity,
    private val specialHighlightSync: SpecialHighlightSync
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var isSyncingFromRemote: Boolean = false

    private var pushJob: Job? = null
    private val pullMutex = kotlinx.coroutines.sync.Mutex()

    private fun ownerCurrent(profileId: Int, revision: Long): Boolean =
        profileManager.activeProfileReady.value && profileManager.activeProfileId.value == profileId &&
            profileManager.profileSelectionRevision.value == revision

    private suspend fun <T> withJwtRefreshRetry(block: suspend () -> T): T {
        return try {
            block()
        } catch (e: Exception) {
            if (e is CancellationException || !authManager.refreshSessionIfJwtExpired(e)) throw e
            block()
        }
    }

    /**
     * Push local collections JSON to Supabase via RPC.
     * Uses a SECURITY DEFINER function to handle RLS for linked devices.
     */
    suspend fun pushToRemote(profileId: Int = profileManager.activeProfileId.value): Result<Unit> =
        pushOwned(profileId, profileManager.profileSelectionRevision.value)

    private suspend fun pushOwned(profileId: Int, revision: Long): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            check(ownerCurrent(profileId, revision)) { "Collection sync owner changed" }
            val json = collectionsDataStore.exportCurrentProfileJson(profileId)
            check(ownerCurrent(profileId, revision)) { "Collection sync owner changed" }
            check(collectionsDataStore.legacySyncAllowed(json)) { "Personal collection sync requires compatible protocol" }

            // An uninitialized profile is not an explicit deletion of its collections.
            // Never publish an implicit empty snapshot to a legacy Nuvio server.
            val collectionsJsonElement = collectionPushPayload(json)

            val params = buildJsonObject {
                put("p_profile_id", profileId)
                put("p_collections_json", collectionsJsonElement)
                putSyncOriginClientId(syncClientIdentity)
            }

            withJwtRefreshRetry {
                check(ownerCurrent(profileId, revision)) { "Collection sync owner changed" }
                check(collectionsDataStore.exportCurrentProfileJson(profileId) == json && ownerCurrent(profileId, revision)) { "Collection sync local conflict" }
                postgrest.rpc("sync_push_collections", params)
            }

            Log.d(TAG, "Pushed collections to remote for profile $profileId")
            Result.success(Unit)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to push collections to remote", e.forLog())
            Result.failure(e)
        }
    }

    /**
     * Pull remote collections JSON and apply locally.
     * Returns true if local state was updated.
     */
    suspend fun pullFromRemote(): Result<Boolean> {
        val profileId = profileManager.activeProfileId.value
        val revision = profileManager.profileSelectionRevision.value
        return withContext(Dispatchers.IO) { pullMutex.withLock {
        var phase = "OWNER_CHECK"
        try {
            check(ownerCurrent(profileId, revision)) { "Collection sync owner changed" }
            phase = "READ_LOCAL"
            val localJson = collectionsDataStore.exportCurrentProfileJson(profileId)
            check(ownerCurrent(profileId, revision)) { "Collection sync owner changed" }
            phase = "LEGACY_LOCAL_CHECK"
            check(collectionsDataStore.legacySyncAllowed(localJson)) { "Personal collection sync requires compatible protocol" }

            val params = buildJsonObject {
                put("p_profile_id", profileId)
            }

            phase = "REMOTE_RPC"
            val response = withJwtRefreshRetry {
                check(ownerCurrent(profileId, revision)) { "Collection sync owner changed" }
                postgrest.rpc("sync_pull_collections", params)
            }
            check(ownerCurrent(profileId, revision)) { "Collection sync owner changed" }
            phase = "DECODE_REMOTE"
            val rows = response.decodeList<SupabaseCollectionBlob>()
            check(rows.size <= 1) { "Ambiguous collection sync response" }
            val blob = rows.firstOrNull()
            if (blob == null) {
                Log.d(TAG, "No remote collections for profile $profileId; keeping local")
                return@withLock Result.success(false)
            }

            phase = "VALIDATE_APPLY_REMOTE"
            val remoteJson = blob.collectionsJson.toString()
            isSyncingFromRemote = true
            val changed = try {
                collectionsDataStore.applyRemoteSnapshot(profileId, revision, localJson, remoteJson)
            } finally {
                isSyncingFromRemote = false
            }
            Result.success(changed)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Collection pull failed at phase=$phase; local snapshot retained if not applied")
            Log.e(TAG, "Failed to pull collections from remote", e.forLog())
            Result.failure(e)
        }
        } }
    }

    /**
     * Trigger a debounced push to remote after a local change.
     */
    fun triggerPush(expectedProfileId: Int? = null) {
        val owner = expectedProfileId ?: profileManager.activeProfileId.value
        val revision = profileManager.profileSelectionRevision.value
        if (!ownerCurrent(owner, revision)) return
        specialHighlightSync.refresh()
        if (isSyncingFromRemote) return
        if (!authManager.isAuthenticated) return
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(500)
            if (ownerCurrent(owner, revision)) pushOwned(owner, revision)
        }
    }
}
