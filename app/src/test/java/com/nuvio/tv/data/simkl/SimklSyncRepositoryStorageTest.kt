package com.nuvio.tv.data.simkl

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.ListMembershipChanges
import java.io.IOException
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SimklSyncRepositoryStorageTest {

    private class FakeSimklSyncStorage : SimklSyncStorage {
        val snapshots = mutableMapOf<Int, String>()
        val playbacks = mutableMapOf<Int, String>()
        var saveSnapshotCalls = 0
        var savePlaybackCalls = 0
        var beforeLoad: suspend () -> Unit = {}
        var beforeSave: suspend () -> Unit = {}
        var beforeRemove: suspend () -> Unit = {}

        override suspend fun load(profileId: Int): String? {
            beforeLoad()
            return snapshots[profileId]
        }

        override suspend fun save(profileId: Int, payload: String) {
            beforeSave()
            saveSnapshotCalls++
            snapshots[profileId] = payload
            playbacks.remove(profileId)
        }

        override suspend fun remove(profileId: Int) {
            beforeRemove()
            snapshots.remove(profileId)
            playbacks.remove(profileId)
        }

        override suspend fun loadPlayback(profileId: Int): String? = playbacks[profileId]

        override suspend fun savePlayback(profileId: Int, payload: String) {
            savePlaybackCalls++
            playbacks[profileId] = payload
        }

    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `commitScrobble with pause writes only to playback storage and does not re-serialize base snapshot`() = runTest {
        val storage = FakeSimklSyncStorage()
        val activeProfile = MutableStateFlow(1)
        val auth = connectedAuth()

        // Seed 500 library entries into base snapshot
        val entries = (1..500).map { i ->
            SimklLibraryEntry(
                mediaType = SimklMediaType.MOVIES,
                movie = SimklMedia(title = "Movie $i", ids = mapOf("imdb" to JsonPrimitive("tt$i")))
            )
        }
        val baseSnapshot = SimklSyncSnapshot(
            accountOwnerId = 42L,
            storageRevision = "fixture-revision",
            isInitialized = true,
            entries = entries,
            playback = emptyList()
        )
        storage.snapshots[1] = json.encodeToString(baseSnapshot)

        val repository = scopedRepository(storage, auth, activeProfile, mockk())
        repository.ensureLoaded()

        assertEquals(0, storage.saveSnapshotCalls)
        assertEquals(0, storage.savePlaybackCalls)

        val loadedEntries = repository.state.value.snapshot.entries

        // Execute a pause scrobble
        val pauseResult = SimklScrobbleResult(
            outcome = SimklScrobbleOutcome.PAUSE,
            playbackId = 42L,
            progress = 45.0,
            mediaType = SimklMediaType.MOVIES,
            media = SimklMedia(title = "Movie 1", ids = mapOf("imdb" to JsonPrimitive("tt1"))),
            episode = null
        )
        repository.commitScrobble(pauseResult, auth.currentScope())

        // Verify that savePlayback was called, but saveSnapshot was NEVER called
        assertEquals(1, storage.savePlaybackCalls)
        assertEquals(0, storage.saveSnapshotCalls)
        assertNotNull(storage.playbacks[1])

        // Verify playback state is updated in repository
        val current = repository.state.value.snapshot
        assertEquals(1, current.playback.size)
        assertEquals(45.0, current.playback.first().progress, 0.001)
        // Verify entries collection was reused by reference
        assertTrue(loadedEntries === current.entries)
    }

    @Test
    fun `loadProfile restores playback session from playback override after process restart`() = runTest {
        val storage = FakeSimklSyncStorage()
        val activeProfile = MutableStateFlow(1)
        val auth = connectedAuth()

        // Base snapshot on disk has empty playback
        val baseSnapshot = SimklSyncSnapshot(
            accountOwnerId = 42L,
            storageRevision = "fixture-revision",
            isInitialized = true,
            entries = listOf(
                SimklLibraryEntry(
                    mediaType = SimklMediaType.MOVIES,
                    movie = SimklMedia(title = "Movie 1", ids = mapOf("imdb" to JsonPrimitive("tt1")))
                )
            ),
            playback = emptyList()
        )
        storage.snapshots[1] = json.encodeToString(baseSnapshot)

        // Store the playback override written by a previous pause
        val playbackSession = SimklPlaybackSession(
            id = 999L,
            progress = 62.5,
            type = "movie",
            movie = SimklMedia(title = "Movie 1", ids = mapOf("imdb" to JsonPrimitive("tt1")))
        )
        storage.playbacks[1] = json.encodeToString(SimklPlaybackOverride("fixture-revision", 42L, listOf(playbackSession)))

        val repository = scopedRepository(storage, auth, activeProfile, mockk())
        repository.ensureLoaded()

        // Verify loaded snapshot merged the playback session from playback storage
        val loaded = repository.state.value.snapshot
        assertEquals(1, loaded.playback.size)
        assertEquals(999L, loaded.playback.first().id)
        assertEquals(62.5, loaded.playback.first().progress, 0.001)
    }

    @Test
    fun `removePlaybackSessions updates only playback storage without touching base snapshot`() = runTest {
        val storage = FakeSimklSyncStorage()
        val activeProfile = MutableStateFlow(1)
        val auth = connectedAuth()

        val session = SimklPlaybackSession(
            id = 123L,
            progress = 30.0,
            type = "movie",
            movie = SimklMedia(title = "Movie 1", ids = mapOf("imdb" to JsonPrimitive("tt1")))
        )
        val baseSnapshot = SimklSyncSnapshot(
            accountOwnerId = 42L,
            storageRevision = "fixture-revision",
            isInitialized = true,
            entries = listOf(
                SimklLibraryEntry(
                    mediaType = SimklMediaType.MOVIES,
                    movie = SimklMedia(title = "Movie 1", ids = mapOf("imdb" to JsonPrimitive("tt1")))
                )
            ),
            playback = listOf(session)
        )
        storage.snapshots[1] = json.encodeToString(baseSnapshot)

        val repository = scopedRepository(storage, auth, activeProfile, mockk())
        repository.ensureLoaded()

        repository.removePlaybackSessions(setOf(123L), auth.currentScope())

        assertEquals(1, storage.savePlaybackCalls)
        assertEquals(0, storage.saveSnapshotCalls)
        val current = repository.state.value.snapshot
        assertTrue(current.playback.isEmpty())
    }

    @Test
    fun `failed snapshot save or remove preserves the latest playback override`() = runTest {
        val snapshotKey = stringPreferencesKey("snapshot")
        val playbackKey = stringPreferencesKey("playback")
        val opLog = mutableListOf<String>()
        val storedSnapshot = """{"isInitialized":true}"""
        val storedPlayback = """[{"id":42,"progress":50.0}]"""

        val initialSync = emptyPreferences().toMutablePreferences().apply {
            this[snapshotKey] = storedSnapshot
            this[playbackKey] = storedPlayback
        }.toPreferences()
        val initialPlayback = emptyPreferences().toMutablePreferences().apply {
            this[playbackKey] = storedPlayback
        }.toPreferences()

        val syncStore = RecordingPreferencesDataStore("sync", initialSync, opLog)
        val playbackStore = RecordingPreferencesDataStore("playback", initialPlayback, opLog)
        val factory = mockk<ProfileDataStoreFactory> {
            every { get(1, "simkl_sync") } returns syncStore
            every { get(1, "simkl_playback") } returns playbackStore
        }
        val storage = AndroidSimklSyncStorage(factory)

        syncStore.failEdits = true
        expectStorageFailure { storage.save(1, """{"isInitialized":true,"entries":[]}""") }
        assertEquals(storedSnapshot, syncStore.value[snapshotKey])
        assertEquals(storedPlayback, storage.loadPlayback(1))

        syncStore.failEdits = false
        storage.savePlayback(1, storedPlayback)
        syncStore.failEdits = true
        expectStorageFailure { storage.remove(1) }
        assertEquals(storedSnapshot, syncStore.value[snapshotKey])
        assertEquals(storedPlayback, storage.loadPlayback(1))
    }

    @Test
    fun `snapshot replacements atomically clear playback and ignore the legacy split store`() = runTest {
        val snapshotKey = stringPreferencesKey("snapshot")
        val playbackKey = stringPreferencesKey("playback")
        val opLog = mutableListOf<String>()
        val legacyPlayback = """[{"id":42,"progress":50.0}]"""
        val syncStore = RecordingPreferencesDataStore("sync", emptyPreferences(), opLog)
        val legacyStore = RecordingPreferencesDataStore("legacy", emptyPreferences(), opLog)
        val factory = mockk<ProfileDataStoreFactory> {
            every { get(1, "simkl_sync") } returns syncStore
            every { get(1, "simkl_playback") } returns legacyStore
        }
        val storage = AndroidSimklSyncStorage(factory)
        legacyStore.updateData { it.toMutablePreferences().apply { this[playbackKey] = legacyPlayback }.toPreferences() }
        assertNull(storage.loadPlayback(1))

        storage.savePlayback(1, legacyPlayback)
        opLog.clear()
        storage.save(1, """{"isInitialized":true}""")
        assertEquals(listOf("sync:edit"), opLog)
        assertNull(syncStore.value[playbackKey])
        assertEquals("""{"isInitialized":true}""", syncStore.value[snapshotKey])

        storage.remove(1)
        assertNull(syncStore.value[snapshotKey])
        assertNull(legacyStore.value[playbackKey])
    }

    @Test
    fun `stale receipt for replaced account in same profile does not apply or persist`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val auth = SimklAuthRepositoryTest.FakeStorage()
        val owner = auth.currentScope()
        auth.completePinAuthorization("original", owner)
        val storage = FakeSimklSyncStorage()
        val repository = scopedRepository(storage, auth, activeProfile, mockk())
        repository.ensureLoaded()
        val snapshot = repository.state.value.snapshot
        val item = TrackingMediaReference(
            kind = TrackingMediaKind.MOVIE, title = "Example", ids = TrackingExternalIds(simkl = 1)
        )
        val receipt = SimklApiResponse(
            status = 200,
            body = """{"added":{"movies":[{"title":"Example","ids":{"simkl":1},"to":"completed"}]}}""",
            headers = emptyMap()
        ).toListMutationReceipt(listOf(item), json).copy(owner = owner)
        assertEquals(1, (receipt.mutation as SimklCommittedMutation.MoveToList).items.size)

        auth.clearAuth()
        auth.completePinAuthorization("replacement", auth.currentScope())

        assertFalse(repository.commitMutation(receipt))
        assertFalse(repository.commitMutation(receipt, auth.currentScope()))
        assertEquals(snapshot, repository.state.value.snapshot)
        assertTrue(repository.projection.value.library.items.isEmpty())
        assertEquals(0, storage.saveSnapshotCalls)
    }

    @Test
    fun `refresh stops at first phase when account changes in the same profile`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val auth = SimklAuthRepositoryTest.FakeStorage()
        val owner = auth.currentScope()
        auth.completePinAuthorization("original", owner)
        val storage = FakeSimklSyncStorage()
        var requests = 0
        val remote = object : SimklSyncRemote {
            override suspend fun fetchActivities(): SimklActivities = error("Unexpected activities request")
            override suspend fun fetchPlayback(): List<SimklPlaybackSession> = error("Unexpected playback request")
            override suspend fun fetchAllItems(request: SimklAllItemsRequest): SimklAllItemsResponse =
                error("The production sync must pass its owner")

            override suspend fun fetchAllItems(
                request: SimklAllItemsRequest,
                owner: SimklAuthScope?
            ): SimklAllItemsResponse {
                requests++
                assertEquals(auth.currentScope(), owner)
                auth.clearAuth()
                auth.completePinAuthorization("replacement", auth.currentScope())
                return SimklAllItemsResponse()
            }
        }
        val repository = scopedRepository(storage, auth, activeProfile, SimklSyncEngine(remote))
        repository.ensureLoaded()
        val snapshot = repository.state.value.snapshot

        repository.refresh(TrackingRefreshIntent.USER_INITIATED, owner)

        assertEquals(1, requests)
        assertEquals(snapshot, repository.state.value.snapshot)
        assertFalse(repository.state.value.isLoading)
        assertNull(repository.state.value.errorMessage)
        assertEquals(0, storage.saveSnapshotCalls)
    }

    @Test
    fun `disconnect clears only its captured profile when the active profile changes during removal`() = runTest {
        val activeProfile = MutableStateFlow(1)
        val auth = SimklAuthRepositoryTest.FakeStorage().apply {
            switchProfile(2)
            completePinAuthorization("profile-two", currentScope())
            switchProfile(1)
            completePinAuthorization("profile-one", currentScope())
        }
        val owner = auth.currentScope()
        val payload = json.encodeToString(SimklSyncSnapshot(isInitialized = true))
        val storage = FakeSimklSyncStorage().apply {
            snapshots.putAll(mapOf(1 to payload, 2 to payload))
            playbacks.putAll(mapOf(1 to "[]", 2 to "[]"))
            beforeRemove = {
                activeProfile.value = 2
            }
        }
        val repository = scopedRepository(storage, auth, activeProfile, mockk())

        assertTrue(repository.disconnect(owner))
        assertFalse(repository.disconnect(owner))
        assertEquals(mapOf(2 to payload), storage.snapshots)
        assertEquals(mapOf(2 to "[]"), storage.playbacks)
        auth.switchProfile(2)
        assertTrue(auth.state.value.isAuthenticated)
    }

    private fun scopedRepository(
        storage: SimklSyncStorage,
        auth: SimklAuthStorage,
        activeProfile: MutableStateFlow<Int>,
        engine: SimklSyncEngine,
        client: SimklApiClient = mockk()
    ): SimklSyncRepository {
        val profiles = mockk<ProfileManager> {
            every { activeProfileId } returns activeProfile
            every { selectionMutex } returns Mutex()
            coEvery { savedActiveProfileId() } coAnswers { activeProfile.value }
        }
        val repository = SimklAuthRepository(client, configuration, auth)
        return SimklSyncRepository(engine, storage, repository, auth, profiles)
    }

    @Test
    fun `different unknown and legacy owners cannot restore a snapshot or its watermark`() = runTest {
        val storage = FakeSimklSyncStorage()
        val snapshot = SimklSyncSnapshot(
            accountOwnerId = 42L,
            storageRevision = "fixture-revision",
            isInitialized = true,
            watermark = "old-watermark",
            playback = listOf(SimklPlaybackSession(id = 99, progress = 75.0))
        )
        val auth = connectedAuth()
        storage.snapshots[1] = json.encodeToString(snapshot)
        val repository = scopedRepository(storage, auth, MutableStateFlow(1), mockk())
        repository.ensureLoaded()
        assertEquals("old-watermark", repository.state.value.snapshot.watermark)

        auth.clearAuth()
        auth.completePinAuthorization("replacement", auth.currentScope())
        repository.ensureLoaded()
        assertNull(repository.state.value.snapshot.watermark)
        assertTrue(repository.state.value.snapshot.playback.isEmpty())

        auth.clearAuth()
        auth.completePinAuthorization("another", auth.currentScope())
        auth.saveIdentity("another", 84)
        repository.ensureLoaded()
        assertFalse(repository.state.value.snapshot.isInitialized)

        auth.clearAuth()
        storage.snapshots[1] = json.encodeToString(snapshot.copy(accountOwnerId = null))
        auth.completePinAuthorization("legacy", auth.currentScope())
        auth.saveIdentity("legacy", 42)
        repository.ensureLoaded()
        assertFalse(repository.state.value.snapshot.isInitialized)
        assertNull(repository.state.value.snapshot.watermark)
    }

    @Test
    fun `a mismatched playback owner is discarded even at the same snapshot revision`() = runTest {
        val storage = FakeSimklSyncStorage().apply {
            snapshots[1] = json.encodeToString(SimklSyncSnapshot(
                accountOwnerId = 42, storageRevision = "same-revision", isInitialized = true
            ))
            playbacks[1] = json.encodeToString(SimklPlaybackOverride(
                "same-revision", 84, listOf(SimklPlaybackSession(id = 99, progress = 75.0))
            ))
        }
        val repository = scopedRepository(storage, connectedAuth(), MutableStateFlow(1), mockk())
        repository.ensureLoaded()

        assertTrue(repository.state.value.snapshot.isInitialized)
        assertTrue(repository.state.value.snapshot.playback.isEmpty())
    }

    @Test
    fun `revocation waits for an admitted snapshot transaction and stale writes after it fail`() = runTest {
        val auth = connectedAuth()
        val owner = auth.currentScope()
        val saveEntered = CompletableDeferred<Unit>()
        val finishSave = CompletableDeferred<Unit>()
        val storage = FakeSimklSyncStorage().apply {
            beforeSave = {
                saveEntered.complete(Unit)
                finishSave.await()
            }
        }
        val repository = scopedRepository(storage, auth, MutableStateFlow(1), mockk())
        val receipt = mutationReceipt(owner)
        val saving = async { repository.commitMutation(receipt) }
        saveEntered.await()
        val revocation = async(start = CoroutineStart.UNDISPATCHED) { auth.clearAuth() }
        assertFalse(revocation.isCompleted)
        assertTrue(auth.isCurrent(owner))

        finishSave.complete(Unit)
        assertTrue(saving.await())
        assertTrue(revocation.await())
        auth.completePinAuthorization("replacement", auth.currentScope())
        auth.saveIdentity("replacement", 84)
        assertFalse(repository.commitMutation(receipt))
        assertEquals(1, storage.saveSnapshotCalls)
        assertEquals(42L, json.decodeFromString<SimklSyncSnapshot>(checkNotNull(storage.snapshots[1])).accountOwnerId)
        assertTrue(repository.state.value.snapshot.entries.isEmpty())
    }

    @Test
    fun `account switch during final user settings request rejects the entire snapshot`() = runTest {
        val auth = connectedAuth()
        val owner = auth.currentScope()
        val enteredSettings = CompletableDeferred<Unit>()
        val finishSettings = CompletableDeferred<Unit>()
        val client = client(auth) { path ->
            assertEquals("/users/settings", path)
            enteredSettings.complete(Unit)
            finishSettings.await()
            SimklRawHttpResponse(200, """{"account":{"id":42}}""")
        }
        val remote = object : SimklSyncRemote {
            override suspend fun fetchActivities() =
                SimklActivities(all = "new-watermark", settings = SimklActivitySettings("new-settings"))
            override suspend fun fetchPlayback() = emptyList<SimklPlaybackSession>()
            override suspend fun fetchAllItems(request: SimklAllItemsRequest) = SimklAllItemsResponse()
        }
        val storage = FakeSimklSyncStorage()
        val repository = scopedRepository(storage, auth, MutableStateFlow(1), SimklSyncEngine(remote), client)
        try {
            val refresh = async { repository.refresh(TrackingRefreshIntent.USER_INITIATED, owner) }
            enteredSettings.await()
            auth.clearAuth()
            auth.completePinAuthorization("replacement", auth.currentScope())
            auth.saveIdentity("replacement", 84)
            finishSettings.complete(Unit)
            refresh.await()

            assertEquals(0, storage.saveSnapshotCalls)
            assertNull(auth.state.value.settingsActivityWatermark)
            assertNull(repository.state.value.snapshot.watermark)
        } finally {
            finishSettings.complete(Unit)
            val field = SimklSyncRepository::class.java.getDeclaredField("scope").apply { isAccessible = true }
            (field.get(repository) as kotlinx.coroutines.CoroutineScope).coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
        }
    }

    @Test
    fun `library and history actions suspended in load cannot dispatch for the next profile`() = runTest {
        val selected = MutableStateFlow(1)
        val auth = connectedAuth()
        val loadEntered = CompletableDeferred<Unit>()
        val finishLoad = CompletableDeferred<Unit>()
        val storage = FakeSimklSyncStorage().apply {
            beforeLoad = {
                loadEntered.complete(Unit)
                finishLoad.await()
            }
        }
        val client = client(auth) { error("Unexpected transport: " + it) }
        val repository = scopedRepository(storage, auth, selected, mockk(), client)
        val service = SimklMutationService(client)
        val writer = SimklTrackingHistoryWriter(service, repository)
        val library = SimklLibraryService(repository, service, auth)
        val item = TrackingMediaReference(TrackingMediaKind.MOVIE, ids = TrackingExternalIds(simkl = 1))
        val historyWrite = async(start = CoroutineStart.UNDISPATCHED) {
            rejectedScope { writer.removeFromHistory(1, listOf(item)) }
        }
        val libraryWrite = async(start = CoroutineStart.UNDISPATCHED) {
            rejectedScope {
                library.applyMembershipChanges(
                    LibraryEntryInput("tt123", "movie", "Fixture", simklId = 1),
                    ListMembershipChanges(mapOf(simklLibraryStatusDefinitions.first().key to true)),
                    destructiveRemovalConfirmed = false
                )
            }
        }
        try {
            loadEntered.await()
            selected.value = 2
            finishLoad.complete(Unit)
            assertEquals("auth_scope_changed", historyWrite.await())
            assertEquals("auth_scope_changed", libraryWrite.await())
            assertEquals(0, storage.saveSnapshotCalls)
        } finally {
            finishLoad.complete(Unit)
            historyWrite.cancelAndJoin()
            libraryWrite.cancelAndJoin()
            val field = SimklSyncRepository::class.java.getDeclaredField("scope").apply { isAccessible = true }
            (field.get(repository) as kotlinx.coroutines.CoroutineScope).coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
        }
    }

    @Test
    fun `playback removal stops after a stale delete response and skips the local override`() = runTest {
        val auth = connectedAuth()
        val storage = FakeSimklSyncStorage()
        val media = SimklMedia(ids = mapOf("imdb" to JsonPrimitive("tt123")))
        storage.snapshots[1] = json.encodeToString(SimklSyncSnapshot(
            accountOwnerId = 42, storageRevision = "base", playback = listOf(
                SimklPlaybackSession(id = 1, progress = 30.0, type = "movie", movie = media),
                SimklPlaybackSession(id = 2, progress = 40.0, type = "movie", movie = media)
            )
        ))
        val deleteEntered = CompletableDeferred<Unit>()
        val finishDelete = CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        val client = client(auth) { path ->
            requests += path
            deleteEntered.complete(Unit)
            finishDelete.await()
            SimklRawHttpResponse(200, "")
        }
        val repository = scopedRepository(storage, auth, MutableStateFlow(1), mockk(), client)
        val provider = SimklTrackingProgressProvider(
            repository, client, auth,
            mockk { every { nextUpFromFurthestEpisode } returns MutableStateFlow(false) }
        )
        val removing = async {
            try {
                provider.removeProgress("tt123", null, null)
                null
            } catch (error: SimklApiException) {
                error.errorCode
            }
        }
        try {
            deleteEntered.await()
            auth.clearAuth()
            auth.completePinAuthorization("replacement", auth.currentScope())
            auth.saveIdentity("replacement", 84)
            finishDelete.complete(Unit)

            assertEquals("auth_scope_changed", removing.await())
            assertEquals(listOf("/sync/playback/1"), requests)
            assertEquals(0, storage.savePlaybackCalls)
        } finally {
            finishDelete.complete(Unit)
            removing.cancelAndJoin()
            val field = SimklSyncRepository::class.java.getDeclaredField("scope").apply { isAccessible = true }
            (field.get(repository) as kotlinx.coroutines.CoroutineScope).coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
        }
    }

    @Test
    fun `disconnect cleanup failure is retryable for its profile and cancellation propagates`() = runTest {
        val auth = connectedAuth()
        val storage = FakeSimklSyncStorage().apply {
            snapshots[1] = "old-one"
            snapshots[2] = "old-two"
            beforeRemove = { throw IOException("Disk unavailable") }
        }
        val repository = scopedRepository(storage, auth, MutableStateFlow(1), mockk())
        assertFalse(repository.disconnect(auth.currentScope()))
        assertFalse(auth.state.value.isAuthenticated)
        assertEquals("old-one", storage.snapshots[1])

        storage.beforeRemove = { throw CancellationException("Canceled cleanup") }
        try {
            repository.disconnect(auth.currentScope())
            fail("Expected cleanup cancellation to propagate")
        } catch (_: CancellationException) {
            assertEquals("old-one", storage.snapshots[1])
        }

        storage.beforeRemove = {}
        assertTrue(repository.disconnect(auth.currentScope()))
        assertEquals(mapOf(2 to "old-two"), storage.snapshots)
    }

    private suspend fun rejectedScope(action: suspend () -> Unit): String? = try {
        action()
        null
    } catch (error: SimklApiException) {
        error.errorCode
    }

    private fun mutationReceipt(owner: SimklAuthScope): SimklMutationReceipt {
        val item = TrackingMediaReference(
            TrackingMediaKind.MOVIE, title = "Example", ids = TrackingExternalIds(simkl = 1)
        )
        return SimklApiResponse(
            200, """{"added":{"movies":[{"title":"Example","ids":{"simkl":1},"to":"completed"}]}}""", emptyMap()
        ).toListMutationReceipt(listOf(item), json).copy(owner = owner)
    }

    private suspend fun connectedAuth() = SimklAuthRepositoryTest.FakeStorage().apply {
        completePinAuthorization("fixture", currentScope())
        saveIdentity("fixture", 42)
    }

    private fun client(
        auth: SimklAuthStorage,
        response: suspend (String) -> SimklRawHttpResponse
    ) = SimklApiClient(
        engine = SimklHttpEngine { _, url, _, _ ->
            response(url.substringAfter("api.simkl.com").substringBefore('?'))
        },
        configuration = configuration,
        authorization = auth::authorization,
        onUnauthorized = {},
        sleep = {}
    )

    private val configuration = SimklApiConfiguration("test-client", "nuvio", "1.0")

    private class RecordingPreferencesDataStore(
        private val name: String,
        initial: Preferences = emptyPreferences(),
        private val opLog: MutableList<String>
    ) : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(initial)
        var readCount: Int = 0
            private set
        var failEdits = false

        val value: Preferences
            get() = state.value

        override val data: Flow<Preferences> = state.onEach { readCount += 1 }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock {
                opLog += "$name:edit"
                if (failEdits) throw IOException("Disk unavailable")
                transform(state.value).also { updated ->
                    state.value = updated
                }
            }

        fun resetReadCount() {
            readCount = 0
        }
    }

    private suspend fun expectStorageFailure(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected the storage write to fail")
        } catch (_: IOException) {
            Unit
        }
    }
}
