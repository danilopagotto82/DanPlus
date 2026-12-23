package com.nuvio.tv.data.simkl

import android.util.Log
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Singleton
class SimklSyncRepository @Inject constructor(
    private val engine: SimklSyncEngine,
    private val storage: SimklSyncStorage,
    private val authRepository: SimklAuthRepository,
    private val authStorage: SimklAuthStorage,
    private val profileManager: ProfileManager
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val snapshotMutex = Mutex()
    private val refreshGate = SimklRefreshGate()
    private val published = MutableStateFlow<Published?>(null)
    private val pendingCleanup = mutableSetOf<Int>()

    val state: StateFlow<SimklSyncState> = ownedFlow(SimklSyncState(), Published::state)
    internal val projection: StateFlow<SimklSnapshotProjection> =
        ownedFlow(SimklSnapshotProjection.Empty, Published::projection)

    // Read through the owner gate even before the Flow collectors have observed a profile switch.
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private fun <T> ownedFlow(empty: T, select: (Published) -> T): StateFlow<T> = object : StateFlow<T> {
        override val value: T get() = currentPublication()?.let(select) ?: empty
        override val replayCache: List<T> get() = listOf(value)

        override suspend fun collect(collector: FlowCollector<T>): Nothing {
            combine(published, authStorage.scopedAuth, profileManager.activeProfileId) { _, _, _ -> value }
                .distinctUntilChanged()
                .collect { collector.emit(it) }
            awaitCancellation()
        }
    }

    init {
        scope.launch {
            authRepository.observeActiveProfile(profileManager.activeProfileId).collect { (owner, auth) ->
                if (owner != null && auth.isAuthenticated) {
                    try {
                        ensureLoaded(owner)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "Unable to load Simkl snapshot", error)
                    }
                }
            }
        }
    }

    internal fun isMarkerProjectionCurrent(candidate: SimklSnapshotProjection, owner: SimklAuthScope): Boolean =
        currentPublication(owner)?.projection === candidate

    internal fun currentEntryIndex(): SimklEntryIndex? = currentPublication()?.projection?.entryIndex

    internal fun requireActionOwner(profileId: Int = profileManager.activeProfileId.value): SimklAuthScope {
        val auth = authStorage.scopedAuth.value
        val owner = auth.scope
        if (owner.profileId != profileId || !isCurrent(owner)) throw simklScopeChanged()
        if (!auth.state.isAuthenticated) {
            throw SimklApiException(401, "authentication_required", "Simkl authentication is required")
        }
        return owner
    }

    internal fun isCurrent(owner: SimklAuthScope): Boolean =
        owner.profileId == profileManager.activeProfileId.value && authStorage.isCurrent(owner)

    suspend fun ensureLoaded() {
        ensureLoaded(authStorage.currentScope())
    }

    private suspend fun ensureLoaded(owner: SimklAuthScope): Published? = withContext(Dispatchers.IO) {
        currentPublication(owner) ?: snapshotMutex.withLock { loadProfile(owner) }
    }

    internal suspend fun snapshotForAction(owner: SimklAuthScope): Pair<SimklSyncSnapshot, SimklEntryIndex> {
        val data = ensureLoaded(owner) ?: throw simklScopeChanged()
        if (!isCurrent(owner)) throw simklScopeChanged()
        return data.state.snapshot to data.projection.entryIndex
    }

    fun refreshAsync(intent: TrackingRefreshIntent) = refreshAsync(intent, authStorage.currentScope())

    internal fun refreshAsync(intent: TrackingRefreshIntent, owner: SimklAuthScope) {
        scope.launch { refresh(intent, owner) }
    }

    suspend fun refresh(intent: TrackingRefreshIntent) = refresh(intent, authStorage.currentScope())

    internal suspend fun refresh(intent: TrackingRefreshIntent, owner: SimklAuthScope) = withContext(Dispatchers.IO) {
        if (ensureLoaded(owner) == null) return@withContext
        refreshGate.runIfNeeded(
            profileGeneration = owner.generation,
            shouldRun = {
                val current = currentPublication(owner)?.state
                current != null && shouldRunSimklRefresh(
                    intent = intent,
                    lastCheckedAtEpochMs = current.snapshot.lastCheckedAtEpochMs,
                    nowEpochMs = System.currentTimeMillis(),
                    hasError = current.errorMessage != null
                )
            }
        ) {
            refreshSnapshot(owner)
        }
    }

    internal suspend fun disconnect(owner: SimklAuthScope): Boolean = withContext(Dispatchers.IO) {
        snapshotMutex.withLock {
            profileManager.selectionMutex.withLock selection@{
                if (!isCurrent(owner) || profileManager.savedActiveProfileId() != owner.profileId) {
                    return@selection false
                }
                val auth = authStorage.scopedAuth.value
                if (auth.state.isAuthenticated) {
                    if (!authRepository.disconnect(owner)) return@selection false
                    pendingCleanup.add(owner.profileId)
                } else if (owner.profileId !in pendingCleanup) {
                    return@selection false
                }
                authStorage.scopeMutex.withLock {
                    removePendingSnapshot(owner.profileId)
                }
            }
        }
    }

    private suspend fun removePendingSnapshot(profileId: Int): Boolean {
        return try {
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                storage.remove(profileId)
                pendingCleanup.remove(profileId)
            }
            currentCoroutineContext().ensureActive()
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Unable to remove the Simkl snapshot", error)
            false
        }
    }

    internal suspend fun removePlaybackSessions(sessionIds: Set<Long>, owner: SimklAuthScope): Boolean =
        updateSnapshot(owner) { current ->
            current.state.snapshot.let { snapshot ->
                SimklIndexedSnapshotUpdate(snapshot.copy(playback = snapshot.playback.filterNot { it.id in sessionIds }), null)
            }
        }

    internal suspend fun commitScrobble(result: SimklScrobbleResult, owner: SimklAuthScope): Boolean =
        updateSnapshot(owner) { current ->
            current.state.snapshot.applyScrobbleResultWithIndex(
                result = result,
                committedAtEpochMs = System.currentTimeMillis(),
                entryIndex = current.projection.entryIndex
            )
        }

    internal suspend fun commitMutation(
        receipt: SimklMutationReceipt,
        owner: SimklAuthScope? = receipt.owner
    ): Boolean {
        if (owner == null || (receipt.owner != null && receipt.owner != owner)) return false
        return updateSnapshot(owner) { current ->
            SimklIndexedSnapshotUpdate(
                current.state.snapshot.applyMutationReceipt(
                    receipt = receipt,
                    committedAtEpochMs = System.currentTimeMillis(),
                    entryIndex = current.projection.entryIndex
                ),
                null
            )
        }
    }

    private suspend fun updateSnapshot(
        owner: SimklAuthScope,
        update: (Published) -> SimklIndexedSnapshotUpdate
    ): Boolean = withContext(Dispatchers.IO) {
        snapshotMutex.withLock {
            val current = loadProfile(owner) ?: return@withLock false
            val (snapshot, entryIndex) = update(current)
            if (snapshot == current.state.snapshot) {
                return@withLock withCurrentOwner(owner) { true } ?: false
            }
            val onlyPlaybackChanged = snapshot.entries === current.state.snapshot.entries
            val projection = if (onlyPlaybackChanged) current.projection.withUpdatedPlayback(snapshot)
                else buildProjection(snapshot, entryIndex)
            saveSnapshot(owner, current.state.copy(snapshot = snapshot), projection, onlyPlaybackChanged)
        }
    }

    // Callers hold snapshotMutex, then acquire selection and auth locks in that order.
    private suspend fun <T> withCurrentOwner(
        owner: SimklAuthScope,
        block: suspend (SimklAuthState) -> T
    ): T? = profileManager.selectionMutex.withLock {
        if (profileManager.savedActiveProfileId() != owner.profileId) return@withLock null
        authStorage.scopeMutex.withLock auth@{
            val current = authStorage.scopedAuth.value
            if (!isCurrent(owner) || current.scope != owner || !current.state.isAuthenticated) return@auth null
            block(current.state)
        }
    }

    private suspend fun loadProfile(owner: SimklAuthScope): Published? {
        currentPublication(owner)?.let { return it }
        return withCurrentOwner(owner) { auth ->
            val cleanupComplete = owner.profileId !in pendingCleanup || removePendingSnapshot(owner.profileId)
            val accountId = auth.accountId
            val base = if (accountId != null && cleanupComplete) {
                storage.load(owner.profileId)?.let { payload ->
                    decode<SimklSyncSnapshot>(payload)?.takeIf { it.accountOwnerId == accountId }
                }
            } else null
            val revision = base?.storageRevision
            val playback = if (revision != null) {
                storage.loadPlayback(owner.profileId)?.let { payload ->
                    decode<SimklPlaybackOverride>(payload)?.takeIf {
                        it.accountOwnerId == accountId && it.storageRevision == revision
                    }?.playback
                }
            } else null
            val snapshot = base?.let { if (playback == null) it else it.copy(playback = playback) }
                ?: SimklSyncSnapshot()
            Published(owner, SimklSyncState(snapshot = snapshot, hasLoaded = true), buildProjection(snapshot))
                .also { published.value = it }
        }
    }

    private suspend fun saveSnapshot(
        owner: SimklAuthScope,
        state: SimklSyncState,
        projection: SimklSnapshotProjection,
        onlyPlaybackChanged: Boolean = false
    ): Boolean = withCurrentOwner(owner) { auth ->
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            var snapshot = state.snapshot
            val accountId = auth.accountId
            if (accountId != null) {
                val revision = snapshot.storageRevision
                if (onlyPlaybackChanged && snapshot.accountOwnerId == accountId && revision != null) {
                    val override = SimklPlaybackOverride(revision, accountId, snapshot.playback)
                    storage.savePlayback(owner.profileId, encode(override))
                } else {
                    snapshot = snapshot.copy(accountOwnerId = accountId, storageRevision = UUID.randomUUID().toString())
                    storage.save(owner.profileId, encode(snapshot))
                }
                pendingCleanup.remove(owner.profileId)
            }
            published.value = Published(owner, state.copy(snapshot = snapshot), projection)
        }
        currentCoroutineContext().ensureActive()
        true
    } ?: false

    private suspend fun refreshSnapshot(owner: SimklAuthScope) = snapshotMutex.withLock {
        val current = currentPublication(owner) ?: return@withLock
        val initial = current.state.snapshot
        val loading = current.copy(state = current.state.copy(isLoading = true, errorMessage = null))
        published.value = loading
        try {
            val result = engine.synchronize(initial, owner) { isCurrent(owner) }
            val merged = result.copy(playback = mergeFetchedPlayback(result.playback, initial.playback))
            val projection = when {
                merged.entries === initial.entries && merged.playback === initial.playback -> current.projection
                merged.entries === initial.entries -> current.projection.withUpdatedPlayback(merged)
                else -> buildProjection(merged)
            }
            if (!isCurrent(owner)) return@withLock
            authRepository.synchronizeUserSettings(merged.activities?.settings?.all, owner)
            saveSnapshot(owner, SimklSyncState(snapshot = merged, hasLoaded = true), projection)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (isCurrent(owner)) {
                Log.w(TAG, "Simkl sync failed", error)
                published.value = current.copy(state = current.state.copy(
                    errorMessage = error.message ?: "Unable to sync Simkl"
                ))
            }
        } finally {
            if (published.value === loading) published.value = current
        }
    }

    fun invalidateProjections(animeIdPreference: SimklAnimeIdPreference? = null) {
        animeIdPreference?.let { SimklAnimeIdPreferenceHolder.current = it }
        val owner = authStorage.currentScope()
        scope.launch {
            snapshotMutex.withLock {
                val current = currentPublication(owner) ?: return@withLock
                val projection = buildProjection(current.state.snapshot)
                if (isCurrent(owner)) {
                    published.value = current.copy(
                        state = current.state.copy(projectionVersion = current.state.projectionVersion + 1L),
                        projection = projection
                    )
                }
            }
        }
    }

    private fun currentPublication(owner: SimklAuthScope? = null): Published? =
        published.value?.takeIf { data ->
            val auth = authStorage.scopedAuth.value
            (owner == null || data.owner == owner) && data.owner == auth.scope &&
                auth.state.isAuthenticated && isCurrent(data.owner)
        }

    private suspend fun buildProjection(
        snapshot: SimklSyncSnapshot,
        entryIndex: SimklEntryIndex? = null
    ): SimklSnapshotProjection =
        withContext(Dispatchers.Default) { SimklSnapshotProjection.create(snapshot, entryIndex) }

    private suspend inline fun <reified T> decode(payload: String): T? = withContext(Dispatchers.Default) {
        try {
            json.decodeFromString<T>(payload)
        } catch (_: IllegalArgumentException) {
            Log.w(TAG, "Unable to decode Simkl snapshot data")
            null
        }
    }

    private suspend inline fun <reified T> encode(value: T): String =
        withContext(Dispatchers.Default) { json.encodeToString(value) }

    private data class Published(
        val owner: SimklAuthScope,
        val state: SimklSyncState,
        val projection: SimklSnapshotProjection
    )

    private companion object {
        const val TAG = "SimklSync"
    }
}

@Serializable
internal data class SimklPlaybackOverride(
    val storageRevision: String,
    val accountOwnerId: Long,
    val playback: List<SimklPlaybackSession>
)
