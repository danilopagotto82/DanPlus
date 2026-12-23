package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.google.gson.Gson
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.WindowsFileLockRetryRule
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.WatchedItem
import io.mockk.every
import io.mockk.mockk
import io.mockk.coEvery
import io.mockk.spyk
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.sync.WatchedItemsSyncService
import com.nuvio.tv.core.tracking.TrackingProgressProviderRegistry
import io.github.jan.supabase.postgrest.Postgrest
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files
import kotlin.coroutines.coroutineContext

class WatchedItemsOwnershipTest {
    @get:Rule val fileLockRetry = WindowsFileLockRetryRule()
    private fun item(id: String, timestamp: Long = 1) = WatchedItem(id, "movie", "fixture", watchedAt = timestamp)
    private val key = stringSetPreferencesKey("watched_items")
    private fun preferences(factory: ProfileDataStoreFactory): WatchedItemsPreferences {
        val manager = mockk<ProfileManager>()
        every { manager.activeProfileId } returns MutableStateFlow(1)
        return WatchedItemsPreferences(factory, manager)
    }
    private fun actual(block: suspend (ProfileDataStoreFactory, WatchedItemsPreferences) -> Unit) = runBlocking {
        withTimeout(30_000) {
            val dir = Files.createTempDirectory("watched-ownership-").toFile()
            val context = mockk<Context>()
            every { context.filesDir } returns dir
            every { context.applicationContext } returns context
            val factory = ProfileDataStoreFactory(context)
            try { block(factory, preferences(factory)) }
            finally { factory.clearProfileScopedData(); dir.deleteRecursively() }
        }
    }

    @Test fun `actual DataStore concurrent collectors mark and metadata share one incremental decode`() = actual { _, prefs ->
        prefs.markAsWatched(item("first"), 1)
        val outputs = List(6) { Channel<List<WatchedItem>>(Channel.UNLIMITED) }
        val jobs = outputs.map { output -> CoroutineScope(coroutineContext).launch { prefs.observeAllItems(1).collect { output.send(it) } } }
        try {
            outputs.forEach { assertEquals(listOf(item("first")), it.receive()) }
            val baseline = prefs.decodeStats(1)
            prefs.markAsWatched(item("next"), 1)
            outputs.forEach { assertEquals(listOf(item("first"), item("next")), it.receive()) }
            assertEquals(baseline.first + 1 to baseline.second + 1, prefs.decodeStats(1))
            prefs.advanceLastSuccessfulPushMs(55, 1)
            prefs.setDeltaState(42, profileId = 1)
            assertEquals(baseline.first + 1 to baseline.second + 1, prefs.decodeStats(1))
            prefs.markAsWatched(item("next"), 1)
            assertEquals(baseline.first + 1 to baseline.second + 1, prefs.decodeStats(1))
            delay(100)
            outputs.forEach { assertTrue(it.tryReceive().isFailure) }
        } finally { jobs.forEach { it.cancelAndJoin() } }
    }

    @Test fun `actual DataStore batch unmark timestamp and malformed preserve order and decode deltas`() = actual { factory, prefs ->
        val store = factory.get(1, "watched_items_preferences")
        store.edit { it[key] = linkedSetOf(Gson().toJson(item("a")), "{broken", "null") }
        assertEquals(listOf(item("a")), prefs.getAllItems(1))
        assertEquals(3L, prefs.decodeStats(1).second)
        prefs.markAsWatchedBatch(listOf(item("b"), item("c")), 1)
        assertEquals(5L, prefs.decodeStats(1).second)
        prefs.markAsWatched(item("a", 9), 1)
        assertEquals(listOf(item("b"), item("c"), item("a", 9)), prefs.getAllItems(1))
        assertEquals(6L, prefs.decodeStats(1).second)
        prefs.unmarkAsWatched("b", profileId = 1)
        assertEquals(listOf(item("c"), item("a", 9)), prefs.getAllItems(1))
        assertEquals(6L, prefs.decodeStats(1).second)
        assertTrue("{broken" in store.data.first()[key]!!)
    }

    @Test fun `cold load concurrent one shots and unsubscribed restart read persisted history`() = actual { factory, prefs ->
        val persisted = listOf(item("cold"))
        factory.get(1, "watched_items_preferences").edit { it[key] = persisted.mapTo(linkedSetOf()) { value -> Gson().toJson(value) } }
        val results = coroutineScope { List(6) { async { prefs.getAllItems(1) } }.awaitAll() }
        results.forEach { assertEquals(persisted, it) }
        assertEquals(1L, prefs.decodeStats(1).second)
        assertEquals(persisted, prefs.observeAllItems(1).first())
        prefs.markAsWatched(item("later"), 1)
        assertEquals(listOf(item("cold"), item("later")), prefs.observeAllItems(1).first())
    }

    @Test fun `actual DataStore 5431 snapshot is shared and ordinary mark only adds one parse`() = actual { factory, prefs ->
        val gson = Gson()
        val history = (0 until 5431).map { item("large$it", it.toLong()) }
        factory.get(1, "watched_items_preferences").edit { it[key] = history.mapTo(linkedSetOf()) { value -> gson.toJson(value) } }
        coroutineScope {
            List(6) { async { assertEquals(history, prefs.observeAllItems(1).first()) } }.awaitAll()
        }
        assertEquals(5431L, prefs.decodeStats(1).second)
        prefs.markAsWatched(item("new"), 1)
        assertEquals(5432L, prefs.decodeStats(1).second)
        assertEquals(5432, prefs.getAllItems(1).size)
    }

    @Test fun `escaped composite identifiers are replaced and removed by exact decoded key`() = actual { _, prefs ->
        val id = "quoted\"|_"
        prefs.markAsWatched(item(id), 1)
        prefs.markAsWatched(item(id, 9), 1)
        assertEquals(listOf(item(id, 9)), prefs.getAllItems(1))
        prefs.unmarkAsWatched(id, profileId = 1)
        assertTrue(prefs.getAllItems(1).isEmpty())
    }

    @Test fun `deliberately delayed shared upstream cannot stale a fresh read or new subscriber`() = runBlocking {
        withTimeout(15_000) {
            val backing = TestPreferencesStore()
            val release = CompletableDeferred<Unit>()
            val observing = CompletableDeferred<Unit>()
            val delayed = object : DataStore<Preferences> {
                override val data: Flow<Preferences> = flow {
                    emit(backing.value)
                    observing.complete(Unit)
                    release.await()
                    emitAll(backing.data)
                }
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = backing.updateData(transform)
            }
            val lifetime = ProfileStoreLifetime(delayed)
            val factory = mockk<ProfileDataStoreFactory>()
            every { factory.get(any(), any()) } returns lifetime
            val prefs = preferences(factory)
            prefs.markAsWatched(item("before"), 1)
            val output = Channel<List<WatchedItem>>(Channel.UNLIMITED)
            val collector = launch { prefs.observeAllItems(1).collect { output.send(it) } }
            try {
                assertEquals(listOf(item("before")), output.receive())
                observing.await()
                prefs.markAsWatched(item("after"), 1)
                val expected = listOf(item("before"), item("after"))
                assertEquals(expected, prefs.getAllItems(1))
                assertEquals(expected, prefs.observeAllItems(1).first())
                release.complete(Unit)
                assertEquals(expected, output.receive())
            } finally { collector.cancelAndJoin(); lifetime.retire() }
        }
    }

    @Test fun `delete recreate and global reset retire held flows and reject old store edits`() = actual { factory, prefs ->
        prefs.markAsWatched(item("deleted"), 2)
        val held = prefs.observeAllItems(2)
        val oldStore = factory.get(2, "watched_items_preferences")
        assertEquals(listOf(item("deleted")), held.first())
        factory.clearProfile(2)
        assertEquals(emptyList<WatchedItem>(), held.first())
        assertThrows(CancellationException::class.java) { factory.get(2, "watched_items_preferences") }
        factory.markProfileCreated(2)
        prefs.markAsWatched(item("recreated"), 2)
        assertEquals(listOf(item("recreated")), prefs.getAllItems(2))
        assertEquals(emptyList<WatchedItem>(), held.first())
        try { oldStore.edit { it[key] = setOf(Gson().toJson(item("late"))) }; fail("retired edit admitted") }
        catch (_: CancellationException) { }
        val resetHeld = prefs.observeAllItems(2)
        factory.clearProfileScopedData()
        assertEquals(emptyList<WatchedItem>(), resetHeld.first())
        assertEquals(emptyList<WatchedItem>(), prefs.getAllItems(2))
    }

    @Test fun `clearAll drops cached data and delta state but preserves push time and subsequent marks`() = actual { _, prefs ->
        prefs.markAsWatched(item("clear"), 1)
        prefs.advanceLastSuccessfulPushMs(50, 1)
        prefs.setDeltaState(8, profileId = 1)
        val held = prefs.observeAllItems(1)
        assertEquals(listOf(item("clear")), held.first())
        prefs.clearAll(1)
        assertEquals(emptyList<WatchedItem>(), prefs.getAllItems(1))
        assertEquals(emptyList<WatchedItem>(), held.first())
        assertEquals(50L, prefs.getLastSuccessfulPushMs(1))
        assertEquals(0L, prefs.getDeltaCursor(1)); assertFalse(prefs.isDeltaInitialized(1))
        prefs.markAsWatched(item("new"), 1)
        assertEquals(listOf(item("new")), held.first())
    }

    @Test fun `clear history invalidates suspended snapshot delta and push metadata commits`() = actual { _, prefs ->
        prefs.markAsWatched(item("old"), 1)
        val generation = prefs.captureGeneration(1)
        prefs.clearAll(1)
        prefs.markAsWatched(item("current"), 1)
        for (commit in listOf<suspend () -> Unit>(
            { prefs.replaceWithRemoteItems(listOf(item("late")), profileId = 1, generation = generation); Unit },
            { prefs.applyRemoteChanges(listOf(item("late")), emptyList(), profileId = 1, generation = generation) },
            { prefs.setDeltaState(99, profileId = 1, generation = generation) },
            { prefs.advanceLastSuccessfulPushMs(99, 1, generation) }
        )) {
            try { commit(); fail("retired sync generation admitted") }
            catch (_: CancellationException) { }
        }
        assertEquals(listOf(item("current")), prefs.getAllItems(1))
        assertEquals(0L, prefs.getDeltaCursor(1))
        assertEquals(0L, prefs.getLastSuccessfulPushMs(1))
    }

    @Test fun `recreated profile rejects captured remote generation without changing new data`() = actual { factory, prefs ->
        prefs.markAsWatched(item("old"), 2)
        val generation = prefs.captureGeneration(2)
        factory.clearProfile(2)
        factory.markProfileCreated(2)
        prefs.markAsWatched(item("new"), 2)
        try { prefs.mergeRemoteItems(listOf(item("late")), 2, generation); fail("old remote generation admitted") }
        catch (_: CancellationException) { }
        assertEquals(listOf(item("new")), prefs.getAllItems(2))
    }

    @Test fun `actual snapshot service rejects remote response delivered after clear history`() = actual { _, prefs ->
        val received = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val auth = mockk<AuthManager>(relaxed = true)
        coEvery { auth.refreshSessionIfJwtExpired(any()) } returns false
        val postgrest = mockk<Postgrest>()
        coEvery { postgrest.rpc(any(), any<JsonObject>()) } throws IllegalStateException("fixture cursor unavailable")
        val settings = mockk<TraktSettingsDataStore>()
        coEvery { settings.getWatchProgressSource(1) } returns WatchProgressSource.NUVIO_SYNC
        val manager = mockk<ProfileManager>()
        every { manager.activeProfileId } returns MutableStateFlow(1)
        val service = spyk(WatchedItemsSyncService(auth, postgrest, prefs, TrackingProgressProviderRegistry(emptySet()), settings, manager, mockk(relaxed = true), mockk(relaxed = true)))
        coEvery { service.pullFromRemote(1) } coAnswers {
            received.complete(Unit)
            release.await()
            Result.success(listOf(item("late remote")))
        }
        prefs.markAsWatched(item("old"), 1)
        val sync = CoroutineScope(coroutineContext).async { service.syncSnapshotFromRemote(1) }
        received.await()
        prefs.clearAll(1)
        prefs.markAsWatched(item("current"), 1)
        release.complete(Unit)
        assertTrue(sync.await().isFailure)
        assertEquals(listOf(item("current")), prefs.getAllItems(1))
        assertEquals(0L, prefs.getDeltaCursor(1))
    }

    @Test fun `active profile collector rebinds after global reset with unchanged profile number`() = actual { factory, prefs ->
        prefs.markAsWatched(item("old"), 1)
        val output = Channel<List<WatchedItem>>(Channel.UNLIMITED)
        val collector = CoroutineScope(coroutineContext).launch { prefs.allItems.collect { output.send(it) } }
        try {
            assertEquals(listOf(item("old")), output.receive())
            factory.clearProfileScopedData()
            assertEquals(emptyList<WatchedItem>(), output.receive())
            prefs.markAsWatched(item("new"), 1)
            var latest = output.receive()
            while (latest.isEmpty()) latest = output.receive()
            assertEquals(listOf(item("new")), latest)
        } finally { collector.cancelAndJoin() }
    }

    @Test fun `retirement waits for admitted edit and forbids every later edit`() = runBlocking {
        val admitted = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val lifetime = ProfileStoreLifetime(TestPreferencesStore())
        val edit = async { lifetime.edit { admitted.complete(Unit); finish.await(); it[key] = setOf("fixture") } }
        admitted.await()
        val retire = async { lifetime.retire() }
        yield(); assertFalse(retire.isCompleted)
        finish.complete(Unit); edit.await(); retire.await()
        assertEquals(emptyPreferences(), lifetime.data.first())
        try { lifetime.edit { it[key] = setOf("late") }; fail("late edit admitted") }
        catch (_: CancellationException) { }
    }

    @Test fun `upstream failure reaches observers and later subscription can restart`() = runBlocking {
        val backing = TestPreferencesStore()
        var broken = true
        val source = object : DataStore<Preferences> {
            override val data = flow { if (broken) error("fixture failure") else emitAll(backing.data) }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = backing.updateData(transform)
        }
        val lifetime = ProfileStoreLifetime(source)
        val owner = WatchedItemsOwner(lifetime) { }
        try {
            try { withTimeout(5000) { owner.observe().first() }; fail("failure hidden") }
            catch (error: IllegalStateException) { assertEquals("fixture failure", error.message) }
            broken = false
            delay(50)
            assertEquals(emptyList<WatchedItem>(), withTimeout(5000) { owner.observe().first() })
        } finally { lifetime.retire() }
    }

    @Test fun `active upstream cancellation reaches reader rather than orphaning shared cache`() = runBlocking {
        val source = object : DataStore<Preferences> {
            override val data = flow<Preferences> { throw CancellationException("fixture upstream cancelled") }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = emptyPreferences()
        }
        val lifetime = ProfileStoreLifetime(source)
        val owner = WatchedItemsOwner(lifetime) { }
        try {
            try { withTimeout(5000) { owner.observe().first() }; fail("upstream cancellation hidden") }
            catch (error: CancellationException) { assertEquals("fixture upstream cancelled", error.message) }
        } finally { lifetime.retire() }
    }
}

/** Focused new persistence fixtures, separate from the historical ownership suite. */
class ReplayConsentPersistenceTest {
    @get:Rule val fileLockRetry = WindowsFileLockRetryRule()
    private val owner = com.nuvio.tv.core.scout.ReplayHistoryOwner("fixture-account", "fixture-profile")
    private fun event(n: Long) = com.nuvio.tv.core.scout.ReplayHistoryEvent(
        java.util.UUID(0, n), owner, "fixture-film", true, null, null, n)
    private fun actual(block: suspend (ProfileDataStoreFactory) -> Unit) = runBlocking {
        withTimeout(30_000) {
            val dir = Files.createTempDirectory("replay-consent-fixture-").toFile()
            val context = mockk<Context>()
            every { context.filesDir } returns dir
            every { context.applicationContext } returns context
            val factory = ProfileDataStoreFactory(context)
            try { block(factory) }
            finally { factory.clearProfileScopedData(); dir.deleteRecursively() }
        }
    }
    @Test fun replayAppendIsIdempotentAndRejectsConflicts() = actual { factory ->
        val store = factory.get(2, REPLAY_EVENT_STORE) as ProfileStoreLifetime
        val history = ReplayEventStore(store, owner) { true }
        history.append(event(1)); history.append(event(2)); history.append(event(1))
        assertEquals(listOf(event(2), event(1)), ReplayEventStore(store, owner) { true }.index().page(0))
        try { history.append(event(1).copy(completedAtMs = 99)); fail("conflicting ID accepted") }
        catch (_: IllegalStateException) {}
        assertEquals(2, history.index().total)
    }
    @Test fun consentRevocationPersistsAndRejectsStaleGrant() = actual { factory ->
        val store = factory.get(2, FAMILY_CONSENT_STORE) as ProfileStoreLifetime
        val consent = FamilyConsentStore(store, owner) { true }
        assertEquals(FamilyConsentPreference(0, false), consent.read())
        assertEquals(FamilyConsentPreference(1, true), consent.choose(0, true))
        assertEquals(FamilyConsentPreference(2, false), consent.choose(1, false))
        val reopened = FamilyConsentStore(store, owner) { true }
        assertEquals(FamilyConsentPreference(2, false), reopened.read())
        try { reopened.choose(1, true); fail("stale grant accepted") }
        catch (_: IllegalStateException) {}
        assertFalse(reopened.read().enabled)
        val other = FamilyConsentStore(store, owner.copy(stableProfileId = "other")) { true }
        try { other.read(); fail("other owner read admitted") } catch (_: IllegalStateException) {}
    }
    @Test fun retiredStoresRejectLateWritesAndNewSlotStartsEmpty() = actual { factory ->
        val replay = ReplayEventStore(factory.get(2, REPLAY_EVENT_STORE) as ProfileStoreLifetime, owner) { true }
        val consent = FamilyConsentStore(factory.get(2, FAMILY_CONSENT_STORE) as ProfileStoreLifetime, owner) { true }
        replay.append(event(1)); consent.choose(0, true)
        factory.clearProfile(2); factory.markProfileCreated(2)
        try { replay.append(event(2)); fail("retired replay write") } catch (_: CancellationException) {}
        try { consent.choose(1, true); fail("retired consent write") } catch (_: CancellationException) {}
        val replacement = owner.copy(stableProfileId = "replacement")
        assertEquals(0, ReplayEventStore(factory.get(2, REPLAY_EVENT_STORE) as ProfileStoreLifetime, replacement) { true }.index().total)
        assertEquals(FamilyConsentPreference(0, false), FamilyConsentStore(factory.get(2, FAMILY_CONSENT_STORE) as ProfileStoreLifetime, replacement) { true }.read())
    }
    @Test fun deniedCurrentAndMalformedRecordFailClosed() = actual { factory ->
        val store = factory.get(2, REPLAY_EVENT_STORE) as ProfileStoreLifetime
        var current = true
        val history = ReplayEventStore(store, owner) { current }
        history.append(event(1)); current = false
        try { history.index(); fail("stale owner read") } catch (_: IllegalStateException) {}
        current = true
        store.edit { it[stringSetPreferencesKey("events_v1")] = setOf("malformed") }
        assertTrue(runCatching { history.index() }.isFailure)
        assertTrue(runCatching { history.append(event(2)) }.isFailure)
        assertEquals(setOf("malformed"), store.data.first()[stringSetPreferencesKey("events_v1")])
    }
}

class ReplayRecoveryTest {
    @get:Rule val fileLockRetry = WindowsFileLockRetryRule()
    @Test fun explicitRecoveryMergesWithoutTruncationAndReopensDisk() = runBlocking {
        withTimeout(30_000) {
            val dir = Files.createTempDirectory("replay-recovery-fixture-").toFile()
            val file = java.io.File(dir, "fixture.preferences_pb")
            val owner = com.nuvio.tv.core.scout.ReplayHistoryOwner("fixture-account", "fixture-profile")
            val events = (1..701).map {
                com.nuvio.tv.core.scout.ReplayHistoryEvent(java.util.UUID(0, it.toLong()), owner, "movie", true, null, null, it.toLong())
            }
            suspend fun open(block: suspend (ReplayEventStore) -> Unit) {
                val job = SupervisorJob()
                val scope = CoroutineScope(Dispatchers.IO + job)
                try {
                    val backing = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
                    block(ReplayEventStore(ProfileStoreLifetime(backing), owner) { true })
                } finally { job.cancelAndJoin() }
            }
            try {
                open { history ->
                    history.append(events.first())
                    history.mergeRecovered(events)
                    history.mergeRecovered(events.take(2))
                    assertEquals(701, history.index().total)
                    try { history.mergeRecovered(listOf(events.first().copy(completedAtMs = 99))); fail("conflict accepted") }
                    catch (_: IllegalStateException) {}
                    try { history.mergeRecovered(listOf(events.first().copy(owner = owner.copy(stableProfileId = "other")))); fail("foreign owner accepted") }
                    catch (_: IllegalArgumentException) {}
                    assertEquals(701, history.index().total)
                }
                open { history ->
                    assertEquals(events.toSet(), history.snapshot().toSet())
                    assertEquals(events.last(), history.index().page(0).first())
                }
            } finally { dir.deleteRecursively() }
        }
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FamilyConsentIntegrationTest {
    @get:Rule val main = com.nuvio.tv.MainDispatcherRule()
    @Test fun savedOptInRefreshRevocationAndStaleSelection() = kotlinx.coroutines.test.runTest {
        val profile = com.nuvio.tv.domain.model.UserProfile(1, "Fixture", "#000000", serverProfileId = "stable")
        val profiles = mockk<ProfileManager>()
        val revision = MutableStateFlow(1L)
        every { profiles.activeProfileId } returns MutableStateFlow(1)
        every { profiles.activeProfileReady } returns MutableStateFlow(true)
        every { profiles.activeProfile } returns profile
        every { profiles.profiles } returns MutableStateFlow(listOf(profile))
        every { profiles.profileSelectionRevision } returns revision
        every { profiles.profileHistoryGenerationChanges } returns MutableStateFlow(1L)
        val auth = mockk<AuthManager>()
        every { auth.currentUserId } returns "fixture-account"
        every { auth.hasLiveSession() } returns true
        every { auth.authState } returns MutableStateFlow<com.nuvio.tv.domain.model.AuthState>(
            com.nuvio.tv.domain.model.AuthState.FullAccount("fixture-account", "fixture@example.invalid"))
        val locks = mockk<ProfileLockStateDataStore>()
        every { locks.pinEnabled } returns flowOf(mapOf(1 to false))
        val limits = mockk<com.nuvio.tv.core.ratinglimit.RatingLimitGate>()
        every { limits.limits } returns MutableStateFlow(emptyMap())
        every { limits.limitFor(1) } returns null
        val factory = mockk<ProfileDataStoreFactory>()
        val lifetime = ProfileStoreLifetime(TestPreferencesStore())
        every { factory.get(1, FAMILY_CONSENT_STORE) } returns lifetime
        val library = mockk<LibraryPreferences>()
        coEvery { library.getAllItems(1) } returns emptyList()
        val watched = mockk<WatchedItemsPreferences>()
        every { watched.captureGeneration(1) } returns mockk()
        coEvery { watched.getAllItems(1, any()) } returns emptyList()
        val scout = mockk<ScoutStore>()
        coEvery { scout.profileOf(1) } returns com.nuvio.tv.domain.model.ScoutProfile(1)
        io.mockk.mockkStatic(android.os.SystemClock::class)
        try {
            every { android.os.SystemClock.elapsedRealtime() } returns 100L
            val service = com.nuvio.tv.core.scout.FamilyMatchLocalService(auth, profiles, locks, limits, library, watched, scout, factory)
            kotlinx.coroutines.yield()
            val owner = requireNotNull(service.capture())
            val disabled = requireNotNull(service.readConsent(owner))
            assertEquals(FamilyConsentPreference(0, false), disabled)
            val first = requireNotNull(service.publishAndCompare(owner, disabled))
            assertEquals(FamilyConsentPreference(1, true), first.preference)
            assertEquals(first.preference, service.readConsent(owner))
            val refreshed = requireNotNull(service.publishAndCompare(owner, first.preference))
            assertEquals(first.preference, refreshed.preference)
            assertTrue(service.revoke(owner))
            assertEquals(FamilyConsentPreference(2, false), service.readConsent(owner))
            assertFalse(service.stillCurrent(owner, refreshed.stamp))
            assertNull(service.publishAndCompare(owner, first.preference))
            revision.value = 2
            assertNull(service.readConsent(owner))
            assertFalse(service.revoke(owner))
            val newOwner = requireNotNull(service.capture())
            assertEquals(FamilyConsentPreference(2, false), service.readConsent(newOwner))
            io.mockk.coVerify(exactly = 2) { library.getAllItems(1) }
        } finally { io.mockk.unmockkStatic(android.os.SystemClock::class); lifetime.retire() }
    }
}

class ReplayRetentionScaleTest {
    @get:Rule val fileLockRetry = WindowsFileLockRetryRule()
    @Test fun tenThousandEventsMergeAppendAndColdReopenWithoutTruncation() = runBlocking {
        withTimeout(120_000) {
            val dir = Files.createTempDirectory("replay-scale-fixture-").toFile()
            val file = java.io.File(dir, "fixture.preferences_pb")
            val owner = com.nuvio.tv.core.scout.ReplayHistoryOwner("fixture-account", "fixture-profile")
            fun event(n: Long) = com.nuvio.tv.core.scout.ReplayHistoryEvent(
                java.util.UUID(0, n), owner, "film", true, null, null, n)
            val events = (1L..10000L).map(::event)
            suspend fun open(block: suspend (ReplayEventStore) -> Unit) {
                val job = SupervisorJob()
                try {
                    val backing = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job),
                        produceFile = { file })
                    block(ReplayEventStore(ProfileStoreLifetime(backing), owner) { true })
                } finally { job.cancelAndJoin() }
            }
            fun ms(start: Long) = (System.nanoTime() - start) / 1000000
            try {
                open { store ->
                    val start = System.nanoTime()
                    store.mergeRecovered(events)
                    println("REPLAY_SCALE merge_10000_ms=" + ms(start))
                    val append = System.nanoTime()
                    store.append(event(10001)); store.append(event(10001))
                    println("REPLAY_SCALE append_and_retry_ms=" + ms(append))
                    store.mergeRecovered(events.take(100))
                    assertEquals(10001, store.index().total)
                    try { store.mergeRecovered(listOf(event(1).copy(completedAtMs = 99999))); fail("conflict accepted") }
                    catch (_: IllegalStateException) {}
                }
                val reopen = System.nanoTime()
                open { store ->
                    val index = store.index()
                    println("REPLAY_SCALE cold_reopen_and_index_ms=" + ms(reopen) + " file_bytes=" + file.length())
                    assertEquals(10001, index.total)
                    assertEquals(event(10001), index.page(0).first())
                    assertEquals(event(1), index.page(10000).single())
                    assertEquals((events + event(10001)).toSet(), store.snapshot().toSet())
                }
            } finally { dir.deleteRecursively() }
        }
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ReplayEventCommitterTest {
    private class Fixture(scope: CoroutineScope) {
        val revision = MutableStateFlow(1L)
        val generation = MutableStateFlow(1L)
        var account: String? = "fixture-account"
        val auth = mockk<AuthManager>()
        val profiles = mockk<ProfileManager>()
        val factory = mockk<ProfileDataStoreFactory>()
        val lifetime = ProfileStoreLifetime(TestPreferencesStore())
        var failures = 0
        val profile = com.nuvio.tv.domain.model.UserProfile(1, "Fixture", "#000000", serverProfileId = "stable")
        init {
            every { auth.currentUserId } answers { account }
            every { auth.hasLiveSession() } answers { account != null }
            every { profiles.activeProfileId } returns MutableStateFlow(1)
            every { profiles.activeProfileReady } returns MutableStateFlow(true)
            every { profiles.profileSelectionRevision } returns revision
            every { profiles.profileHistoryGenerationChanges } returns generation
            every { profiles.profiles } returns MutableStateFlow(listOf(profile))
            every { factory.get(1, REPLAY_EVENT_STORE) } returns lifetime
        }
        val writer = ReplayEventCommitter(auth, profiles, factory, scope) { failures++ }
        val binding = requireNotNull(writer.capture())
        val event = com.nuvio.tv.core.scout.ReplayHistoryEvent(java.util.UUID(0, 1),
            binding.owner, "fixture-movie", true, null, null, 1)
        suspend fun stored() = ReplayEventStore(lifetime, binding.owner) { true }.index().total
    }
    @Test fun acceptedCompletionSurvivesNavigationCancellationAndRetryIsIdempotent() = kotlinx.coroutines.test.runTest {
        val appJob = SupervisorJob()
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val f = Fixture(CoroutineScope(appJob + dispatcher))
        val navigation = Job()
        try {
            var write: Job? = null
            CoroutineScope(navigation + dispatcher).launch(start = CoroutineStart.UNDISPATCHED) {
                write = f.writer.submit(f.binding, f.event)
                awaitCancellation()
            }
            navigation.cancel()
            assertTrue(requireNotNull(write).isActive)
            requireNotNull(write).join()
            requireNotNull(f.writer.submit(f.binding, f.event)).join()
            assertEquals(1, f.stored())
            assertEquals(0, f.failures)
        } finally { navigation.cancel(); appJob.cancelAndJoin(); f.lifetime.retire() }
    }
    @Test fun queuedCompletionRejectsStaleProfileGenerationOrAccountBeforeStorage() = kotlinx.coroutines.test.runTest {
        val appJob = SupervisorJob()
        val f = Fixture(CoroutineScope(appJob + kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)))
        try {
            val queued = requireNotNull(f.writer.submit(f.binding, f.event))
            f.revision.value = 3
            queued.join()
            assertNull(f.writer.submit(f.binding, f.event))
            val second = requireNotNull(f.writer.capture())
            val later = requireNotNull(f.writer.submit(second, f.event))
            f.generation.value = 2
            later.join()
            val third = requireNotNull(f.writer.capture())
            val after = requireNotNull(f.writer.submit(third, f.event))
            f.account = "fixture-other"
            after.join()
            assertNull(f.writer.submit(third, f.event))
            io.mockk.verify(exactly = 0) { f.factory.get(1, REPLAY_EVENT_STORE) }
            assertEquals(0, f.stored())
            assertEquals(0, f.failures)
        } finally { appJob.cancelAndJoin(); f.lifetime.retire() }
    }
    @Test fun continuationIsSingleUseAndBoundToLiveProfileGeneration() = kotlinx.coroutines.test.runTest {
        val appJob = SupervisorJob()
        val f = Fixture(CoroutineScope(appJob + kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)))
        try {
            val evidence = com.nuvio.tv.core.scout.ReplayPlaybackEvidence(
                f.binding.owner, "fixture-movie", true, null, null)
            for (p in 0L..5000L step 500L) evidence.sample(p,120000,p+100,true,1f)
            val saved = requireNotNull(evidence.checkpoint("fixture-file"))
            f.writer.retainContinuation(f.binding,saved)
            assertEquals(saved,f.writer.takeContinuation(f.binding))
            assertNull(f.writer.takeContinuation(f.binding))
            f.writer.retainContinuation(f.binding,saved)
            f.generation.value = 2
            val current = requireNotNull(f.writer.capture())
            assertNull(f.writer.takeContinuation(current))
            assertNull(f.writer.takeContinuation(f.binding))
        } finally { appJob.cancelAndJoin(); f.lifetime.retire() }
    }
    @Test fun foreignOwnerCannotEnterWriter() = kotlinx.coroutines.test.runTest {
        val appJob = SupervisorJob()
        val f = Fixture(CoroutineScope(appJob + kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)))
        try {
            assertNull(f.writer.submit(f.binding, f.event.copy(owner = f.binding.owner.copy(stableProfileId = "other"))))
            assertNull(f.writer.submit(f.binding, f.event.copy(completedAtMs = 0)))
            io.mockk.verify(exactly = 0) { f.factory.get(1, REPLAY_EVENT_STORE) }
            assertEquals(0, f.stored())
        } finally { appJob.cancelAndJoin(); f.lifetime.retire() }
    }
}

class ReplayIncrementalAggregateTest {
    @get:Rule val fileLockRetry = WindowsFileLockRetryRule()
    private val owner = com.nuvio.tv.core.scout.ReplayHistoryOwner("fixture-account", "fixture-profile")
    private val eventsKey = stringSetPreferencesKey("events_v1")
    private val countsKey = stringSetPreferencesKey("item_counts_v1")
    private val codec = Gson()
    private fun event(n: Long, movie: Boolean = true, episode: Int? = null) =
        com.nuvio.tv.core.scout.ReplayHistoryEvent(java.util.UUID(0,n), owner, "same", movie,
            if (movie) null else 1, episode, n)
    private fun expectedCounts(prefs: Preferences, expected: List<Int>) {
        val counts = requireNotNull(prefs[countsKey]).map {
            com.google.gson.JsonParser.parseString(it).asJsonObject.get("count").asInt
        }.sorted()
        assertEquals(expected.sorted(), counts)
    }
    @Test fun legacyRecordsIncrementAndReopenWithoutDuplicatingEventsOrEpisodes() = runBlocking {
        withTimeout(30000) {
            val dir = Files.createTempDirectory("replay-aggregate-fixture-").toFile()
            val file = java.io.File(dir,"history.preferences_pb")
            val original = listOf(event(1),event(2,false,1),event(3,false,2))
            suspend fun open(block: suspend (DataStore<Preferences>, ReplayEventStore) -> Unit) {
                val job = SupervisorJob()
                try {
                    val backing = PreferenceDataStoreFactory.create(scope=CoroutineScope(Dispatchers.IO+job),
                        produceFile={file})
                    block(backing,ReplayEventStore(ProfileStoreLifetime(backing),owner){true})
                } finally { job.cancelAndJoin() }
            }
            try {
                open { backing, store ->
                    val legacy = original.mapTo(linkedSetOf()) { codec.toJson(it) }
                    backing.edit { it[eventsKey]=legacy }
                    assertEquals(3,store.index().total)
                    assertNull(backing.data.first()[countsKey])
                    store.mergeRecovered(listOf(original.first(),event(4),event(5,false,1),event(5,false,1)))
                    val after = backing.data.first()
                    assertTrue(after[eventsKey]!!.containsAll(legacy))
                    expectedCounts(after,listOf(2,2,1))
                    store.append(event(4))
                    assertEquals(after,backing.data.first())
                }
                open { backing,store ->
                    val index = store.index()
                    assertEquals(5,index.total)
                    assertEquals(com.nuvio.tv.core.scout.ReplayHistoryIndex.Summary(2,3,2),index.summary)
                    assertEquals(2,index.sessionsFor(event(5,false,1)))
                    assertEquals(1,index.sessionsFor(event(3,false,2)))
                    expectedCounts(backing.data.first(),listOf(2,2,1))
                    assertEquals((original+listOf(event(4),event(5,false,1))).toSet(),store.snapshot().toSet())
                }
            } finally {dir.deleteRecursively()}
        }
    }
    @Test fun staleDerivedCountsNeverChangeTruthAndRepairOnNextValidMutation() = runBlocking {
        val backing=TestPreferencesStore()
        val lifetime=ProfileStoreLifetime(backing)
        try {
            val store=ReplayEventStore(lifetime,owner){true}
            store.append(event(1))
            // Simulate an older compatible writer adding an event but leaving
            // the new derived field stale.
            backing.edit { it[eventsKey]=it[eventsKey].orEmpty()+codec.toJson(event(2)) }
            expectedCounts(backing.value,listOf(1))
            assertEquals(2,store.index().sessionsFor(event(1)))
            expectedCounts(backing.value,listOf(1))
            store.append(event(2))
            expectedCounts(backing.value,listOf(2))
            assertEquals(2,store.snapshot().size)
        } finally {lifetime.retire()}
    }
    @Test fun conflictingRecoveryAndForeignOrMalformedDataDoNotRewriteProjection() = runBlocking {
        val backing=TestPreferencesStore()
        val lifetime=ProfileStoreLifetime(backing)
        var current=true
        try {
            val store=ReplayEventStore(lifetime,owner){current}
            store.append(event(1))
            val saved=backing.value
            assertTrue(runCatching {store.mergeRecovered(listOf(event(2),event(1).copy(completedAtMs=99)))}.isFailure)
            assertEquals(saved,backing.value)
            assertTrue(runCatching {store.append(event(3).copy(owner=owner.copy(stableProfileId="other")))}.isFailure)
            assertEquals(saved,backing.value)
            current=false
            assertTrue(runCatching {store.append(event(3))}.isFailure)
            assertEquals(saved,backing.value)
            current=true
            backing.edit {it[eventsKey]=setOf("malformed")}
            val corrupt=backing.value
            assertTrue(runCatching {store.append(event(4))}.isFailure)
            assertEquals(corrupt,backing.value)
        } finally {lifetime.retire()}
    }
}


class ReplayLocalArtifactTest {
    @get:Rule val fileLockRetry = WindowsFileLockRetryRule()
    private val owner = com.nuvio.tv.core.scout.ReplayHistoryOwner("fixture-account", "fixture-profile")
    private fun event(id: Long, who: com.nuvio.tv.core.scout.ReplayHistoryOwner = owner) =
        com.nuvio.tv.core.scout.ReplayHistoryEvent(java.util.UUID(0,id),who,"fixture-movie",true,null,null,id)

    @Test fun exportFileRecoveryMergeAndColdReopen() = runBlocking {
        withTimeout(30000) {
            val dir = Files.createTempDirectory("replay-local-artifact-fixture-").toFile()
            suspend fun open(name: String, block: suspend (ReplayEventStore) -> Unit) {
                val job = SupervisorJob()
                val scope = CoroutineScope(Dispatchers.IO + job)
                try {
                    val backing = PreferenceDataStoreFactory.create(scope = scope,
                        produceFile = { java.io.File(dir,name) })
                    block(ReplayEventStore(ProfileStoreLifetime(backing),owner){true})
                } finally { job.cancelAndJoin() }
            }
            try {
                var receipt = ""
                val file = java.io.File(dir,"fixture.json")
                open("source.preferences_pb") { source ->
                    source.append(event(1)); source.append(event(2))
                    val artifact = source.exportRecoveryArtifact()
                    file.writeText(artifact.payload,Charsets.UTF_8)
                    receipt = artifact.sha256
                    assertEquals(64,receipt.length)
                    assertEquals(receipt,source.exportRecoveryArtifact().sha256)
                }
                open("target.preferences_pb") { target ->
                    target.append(event(3))
                    target.restoreRecoveryArtifact(file.readText(Charsets.UTF_8),receipt){true}
                    target.restoreRecoveryArtifact(file.readText(Charsets.UTF_8),receipt){true}
                    assertEquals(3,target.index().total)
                }
                open("target.preferences_pb") { target ->
                    assertEquals(setOf(event(1),event(2),event(3)),target.snapshot().toSet())
                    assertEquals(2,target.index().summary.repeatedSessions)
                }
            } finally { dir.deleteRecursively() }
        }
    }

    @Test fun rejectsTamperForeignOwnerMissingApprovalAndConflictWithoutMutation() = runBlocking {
        val backing = TestPreferencesStore()
        val lifetime = ProfileStoreLifetime(backing)
        val otherLifetime = ProfileStoreLifetime(TestPreferencesStore())
        try {
            val target = ReplayEventStore(lifetime,owner){true}
            val foreign = owner.copy(stableProfileId="other")
            val source = ReplayEventStore(otherLifetime,foreign){true}
            target.append(event(1))
            val artifact = target.exportRecoveryArtifact()
            val saved = backing.value
            assertTrue(runCatching {target.restoreRecoveryArtifact(artifact.payload+" ",artifact.sha256){true}}.isFailure)
            assertTrue(runCatching {target.restoreRecoveryArtifact(artifact.payload,artifact.sha256){false}}.isFailure)
            source.append(event(2,foreign))
            val different = source.exportRecoveryArtifact()
            assertTrue(runCatching {target.restoreRecoveryArtifact(different.payload,different.sha256){true}}.isFailure)
            val conflictLifetime = ProfileStoreLifetime(TestPreferencesStore())
            try {
                val conflictSource = ReplayEventStore(conflictLifetime,owner){true}
                conflictSource.append(event(1).copy(completedAtMs=99))
                conflictSource.append(event(3))
                val conflict = conflictSource.exportRecoveryArtifact()
                assertTrue(runCatching {target.restoreRecoveryArtifact(conflict.payload,conflict.sha256){true}}.isFailure)
            } finally {conflictLifetime.retire()}
            assertEquals(saved,backing.value)
        } finally {lifetime.retire();otherLifetime.retire()}
    }

    @Test fun approvalRevokedInsideEditAndStaleOwnerDoNotWrite() = runBlocking {
        val backing = TestPreferencesStore()
        val lifetime = ProfileStoreLifetime(backing)
        val sourceLifetime = ProfileStoreLifetime(TestPreferencesStore())
        var current = true
        try {
            val source = ReplayEventStore(sourceLifetime,owner){true}
            source.append(event(1))
            val artifact = source.exportRecoveryArtifact()
            val target = ReplayEventStore(lifetime,owner){current}
            val saved = backing.value
            var approvals = 0
            assertTrue(runCatching {
                target.restoreRecoveryArtifact(artifact.payload,artifact.sha256){++approvals < 3}
            }.isFailure)
            assertEquals(saved,backing.value)
            current = false
            assertTrue(runCatching {target.restoreRecoveryArtifact(artifact.payload,artifact.sha256){true}}.isFailure)
            assertEquals(saved,backing.value)
        } finally {lifetime.retire();sourceLifetime.retire()}
    }
}

class ReplayDurableContinuationTest {
    @get:Rule val fileLockRetry = WindowsFileLockRetryRule()
    private val owner = com.nuvio.tv.core.scout.ReplayHistoryOwner("fixture-account","fixture-profile")
    private val media = "0123456789abcdef0123456789abcdef01234567:0:120000"
    private fun checkpoint(): com.nuvio.tv.core.scout.ReplayPlaybackEvidence.Continuation {
        val e = com.nuvio.tv.core.scout.ReplayPlaybackEvidence(owner,"fixture-film",true,null,null)
        for (p in 0L..60000L step 500L) e.sample(p,120000,p+100,true,1f)
        return requireNotNull(e.checkpoint(media))
    }
    @Test fun coldReopenClaimsOnceAndDoesNotCreditGap() = runBlocking {
        withTimeout(30000) {
            val dir = Files.createTempDirectory("replay-durable-fixture-").toFile()
            suspend fun open(block: suspend (ReplayEventStore) -> Unit) {
                val job = SupervisorJob()
                try {
                    val backing = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job),
                        produceFile = { java.io.File(dir,"fixture.preferences_pb") })
                    block(ReplayEventStore(ProfileStoreLifetime(backing),owner){true})
                } finally { job.cancelAndJoin() }
            }
            try {
                val saved = checkpoint()
                open { it.retainDurable(ReplayEventStore.DurableContinuation(1,"first",2,3,saved)) }
                open {
                    val loaded = requireNotNull(it.takeDurable("second",0,0))
                    assertEquals(saved,loaded)
                    assertNull(it.takeDurable("second",0,0))
                    val next = com.nuvio.tv.core.scout.ReplayPlaybackEvidence(owner,"fixture-film",true,null,null)
                    assertTrue(next.resumeFrom(loaded,media,75000,120000,15000))
                    for (p in 75000L..120000L step 500L) next.sample(p,120000,p+100,true,1f)
                    assertNull(next.finish(120000,120000,1))
                }
            } finally { dir.deleteRecursively() }
        }
    }
    @Test fun completionRetiresPartialAndLateCheckpointCannotRearmIt() = runBlocking {
        val lifetime = ProfileStoreLifetime(TestPreferencesStore())
        try {
            val store = ReplayEventStore(lifetime,owner){true}
            val saved = checkpoint()
            val record = ReplayEventStore.DurableContinuation(1,"process",1,1,saved)
            store.retainDurable(record)
            val event = com.nuvio.tv.core.scout.ReplayHistoryEvent(saved.eventId,owner,"fixture-film",true,null,null,1)
            store.append(event)
            store.retainDurable(record)
            assertNull(store.takeDurable("process",1,1))
            assertEquals(listOf(event),store.snapshot())
        } finally { lifetime.retire() }
    }
    @Test fun staleRevisionForeignAndMalformedCheckpointFailClosed() = runBlocking {
        val backing = TestPreferencesStore()
        val lifetime = ProfileStoreLifetime(backing)
        try {
            val store = ReplayEventStore(lifetime,owner){true}
            val saved = checkpoint()
            val record = ReplayEventStore.DurableContinuation(1,"process",1,1,saved)
            store.retainDurable(record)
            assertNull(store.takeDurable("process",2,1))
            val baseline = backing.value
            assertTrue(runCatching { store.retainDurable(record.copy(checkpoint=saved.copy(mediaIdentity="url-not-proof"))) }.isFailure)
            assertTrue(runCatching { store.retainDurable(record.copy(checkpoint=saved.copy(owner=owner.copy(stableProfileId="foreign")))) }.isFailure)
            assertEquals(baseline,backing.value)
            backing.edit { it[stringPreferencesKey("continuation_v1")] = "malformed" }
            val corrupt = backing.value
            assertTrue(runCatching { store.takeDurable("new",0,0) }.isFailure)
            assertEquals(corrupt,backing.value)
        } finally { lifetime.retire() }
    }
}

class ReplayLocalRecoveryVaultTest {
    private val owner = com.nuvio.tv.core.scout.ReplayHistoryOwner("fixture-account","fixture-profile")
    private fun event(n: Long) = com.nuvio.tv.core.scout.ReplayHistoryEvent(java.util.UUID(0,n),owner,"fixture-film",true,null,null,n)
    @Test fun confirmedLocalCopyMergePreservesExistingAndCannotBeReduced() = runBlocking {
        val live = ProfileStoreLifetime(TestPreferencesStore())
        val vault = ProfileStoreLifetime(TestPreferencesStore())
        val otherLive = ProfileStoreLifetime(TestPreferencesStore())
        try {
            val source = ReplayEventStore(live,owner){true}
            source.append(event(1)); source.append(event(2))
            val recovery = ReplayLocalRecoveryVault(vault,source){true}
            assertNull(recovery.preview())
            assertTrue(runCatching { recovery.save{false} }.isFailure)
            recovery.save{true}
            val approved = requireNotNull(recovery.preview())
            assertEquals(2,approved.count)
            val target = ReplayEventStore(otherLive,owner){true}
            target.append(event(3))
            val merge = ReplayLocalRecoveryVault(vault,target){true}
            assertTrue(runCatching { merge.save{true} }.isFailure)
            assertEquals(approved,merge.preview())
            assertTrue(runCatching { merge.restore(approved){false} }.isFailure)
            assertEquals(listOf(event(3)),target.snapshot())
            merge.restore(approved){true}
            merge.restore(approved){true}
            assertEquals(setOf(event(1),event(2),event(3)),target.snapshot().toSet())
            merge.save{true}
            assertEquals(3,requireNotNull(merge.preview()).count)
            assertTrue(runCatching { merge.restore(approved){true} }.isFailure)
        } finally { live.retire(); vault.retire(); otherLive.retire() }
    }
    @Test fun corruptReceiptAndRetiredOwnerCannotRestoreOrOverwrite() = runBlocking {
        val backing = TestPreferencesStore()
        val vault = ProfileStoreLifetime(backing)
        val live = ProfileStoreLifetime(TestPreferencesStore())
        var current = true
        try {
            val source = ReplayEventStore(live,owner){current}
            source.append(event(1))
            val recovery = ReplayLocalRecoveryVault(vault,source){current}
            recovery.save{true}
            val approved = requireNotNull(recovery.preview())
            backing.edit { it[stringPreferencesKey("receipt_v1")] = "0".repeat(64) }
            val corrupt = backing.value
            assertTrue(runCatching { recovery.restore(approved){true} }.isFailure)
            assertTrue(runCatching { recovery.save{true} }.isFailure)
            assertEquals(corrupt,backing.value)
            current = false
            assertTrue(runCatching { recovery.preview() }.isFailure)
        } finally { vault.retire(); live.retire() }
    }
}
