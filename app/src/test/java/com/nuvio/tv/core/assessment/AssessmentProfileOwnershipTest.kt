package com.nuvio.tv.core.assessment

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Test

class AssessmentProfileOwnershipTest {
    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        private val mutex = Mutex()
        var afterUpdate: (suspend (Preferences) -> Unit)? = null
        var failWrite = false
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            if (failWrite) throw java.io.IOException("synthetic diagnostic failure")
            val next = mutex.withLock { transform(data.value).also { data.value = it } }
            afterUpdate?.invoke(next)
            return next
        }
    }
    private class Fixture(val settings: PlayerSettingsDataStore, val active: MutableStateFlow<Int>,
        val first: MemoryStore, val second: MemoryStore,
        val diagnosticFirst: MemoryStore, val diagnosticSecond: MemoryStore)
    private suspend fun fixture(block: suspend (Fixture) -> Unit) {
        val first = MemoryStore(); val second = MemoryStore(); val active = MutableStateFlow(1)
        val manager = mockk<ProfileManager>(); every { manager.activeProfileId } returns active
        every { manager.activeProfileReady } returns MutableStateFlow(true)
        every { manager.profileSelectionRevision } returns MutableStateFlow(0L)
        every { manager.profileHistoryGenerationChanges } returns MutableStateFlow(0L)
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(1, "player_settings") } returns first
        every { factory.get(2, "player_settings") } returns second
        val diagnosticFirst = MemoryStore(); val diagnosticSecond = MemoryStore()
        every { factory.get(1, com.nuvio.tv.data.local.PLAYBACK_DIAGNOSTICS_FEATURE) } returns diagnosticFirst
        every { factory.get(2, com.nuvio.tv.data.local.PLAYBACK_DIAGNOSTICS_FEATURE) } returns diagnosticSecond
        val settings = PlayerSettingsDataStore(factory, manager, mockk(relaxed = true))
        try {
            val done = booleanPreferencesKey("migration_target_buffer_size_reduced_done")
            withTimeout(5_000) {
                first.data.first { it[done] == true }
                active.value = 2; second.data.first { it[done] == true }
                settings.setStripHdr10PlusSei(false)
                active.value = 1; settings.setStripHdr10PlusSei(false)
                settings.playerSettings.first()
            }
            block(Fixture(settings, active, first, second, diagnosticFirst, diagnosticSecond))
        } finally {
            first.afterUpdate = null
            second.afterUpdate = null
            diagnosticFirst.afterUpdate = null
            diagnosticSecond.afterUpdate = null
            runCatching {
                val field = PlayerSettingsDataStore::class.java.getDeclaredField("ioScope").apply { isAccessible = true }
                val scope = field.get(settings) as CoroutineScope
                scope.cancel()
                scope.coroutineContext[Job]?.cancelAndJoin()
            }
        }
    }
    @Test fun `profile switch after snapshot does not redirect subsequent apply writes`() = runBlocking {
        fixture { f ->
            f.first.afterUpdate = { prefs ->
                if (prefs[stringPreferencesKey("assessment_revert_snapshot")] != null) {
                    f.first.afterUpdate = null
                    f.active.value = 2
                }
            }
            DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048)
            assertEquals("Original profile must receive its requested write", true, f.first.data.value[booleanPreferencesKey("strip_hdr10plus_sei")])
            assertEquals("Other profile must remain untouched", false, f.second.data.value[booleanPreferencesKey("strip_hdr10plus_sei")])
        }
    }

    @Test fun `explicit profile keeps snapshot reads and writes together`() = runBlocking {
        fixture { f ->
            f.settings.setBufferBackBufferDurationMs(19_000)
            f.active.value = 2; f.settings.setBufferBackBufferDurationMs(4_000)
            DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048, profileId = 1)
            assertTrue(f.settings.playerSettingsForProfile(1).first().stripHdr10PlusSei)
            assertFalse(f.settings.playerSettingsForProfile(2).first().stripHdr10PlusSei)
            val snapshot = org.json.JSONObject(f.settings.assessmentRevertSnapshotForProfile(1).first()!!)
            assertEquals(19_000, snapshot.getInt("backBufferDurationMs"))
            assertNull(f.settings.assessmentRevertSnapshotForProfile(2).first())
        }
    }
    @Test fun `profile switch during revert restores and clears only original profile`() = runBlocking {
        fixture { f ->
            f.settings.setBufferBackBufferDurationMs(19_000)
            val before = f.settings.playerSettings.first()
            DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048)
            val otherBefore = f.second.data.value
            f.first.afterUpdate = { f.first.afterUpdate = null; f.active.value = 2 }
            assertTrue(DeviceAssessmentApplier.revert(f.settings))
            val after = f.settings.playerSettingsForProfile(1).first()
            assertEquals(before.bufferSettings, after.bufferSettings); assertFalse(after.stripHdr10PlusSei)
            assertNull(f.settings.assessmentRevertSnapshotForProfile(1).first())
            assertEquals(otherBefore, f.second.data.value)
        }
    }
    @Test fun `failed apply retains snapshot and releases mutation for revert`() = runBlocking {
        fixture { f ->
            f.first.afterUpdate = { prefs ->
                if (prefs[stringPreferencesKey("assessment_revert_snapshot")] != null) {
                    f.first.afterUpdate = null; throw java.io.IOException("write interruption")
                }
            }
            try { DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048); fail("expected failure") }
            catch (_: java.io.IOException) { }
            assertNotNull(f.settings.assessmentRevertSnapshotForProfile(1).first())
            f.active.value = 2
            assertTrue(withTimeout(5_000) { DeviceAssessmentApplier.revert(f.settings, profileId = 1) })
            assertNull(f.settings.assessmentRevertSnapshotForProfile(2).first())
        }
    }
    @Test fun `cancelled apply retains original rollback and releases mutation`() = runBlocking {
        fixture { f ->
            val entered = CompletableDeferred<Unit>()
            f.first.afterUpdate = { prefs ->
                if (prefs[stringPreferencesKey("assessment_revert_snapshot")] != null) {
                    f.first.afterUpdate = null; entered.complete(Unit); awaitCancellation()
                }
            }
            val job = launch { DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048) }
            withTimeout(5_000) { entered.await() }; job.cancelAndJoin(); f.active.value = 2
            assertNotNull(f.settings.assessmentRevertSnapshotForProfile(1).first())
            assertTrue(withTimeout(5_000) { DeviceAssessmentApplier.revert(f.settings, profileId = 1) })
            assertFalse(f.settings.playerSettingsForProfile(2).first().stripHdr10PlusSei)
        }
    }
    @Test fun `concurrent assessments serialize while retaining captured profiles`() = runBlocking {
        fixture { f ->
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            f.first.afterUpdate = { prefs ->
                if (prefs[stringPreferencesKey("assessment_revert_snapshot")] != null) {
                    f.first.afterUpdate = null; entered.complete(Unit); release.await()
                }
            }
            val first = async { DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048) }
            withTimeout(5_000) { entered.await() }; f.active.value = 2
            val second = async(start = CoroutineStart.UNDISPATCHED) { DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048) }
            assertNull(f.settings.assessmentRevertSnapshotForProfile(2).first())
            f.active.value = 1; release.complete(Unit)
            withTimeout(5_000) { first.await(); second.await() }
            assertTrue(f.settings.playerSettingsForProfile(1).first().stripHdr10PlusSei)
            assertTrue(f.settings.playerSettingsForProfile(2).first().stripHdr10PlusSei)
            assertNotNull(f.settings.assessmentRevertSnapshotForProfile(2).first())
        }
    }
    @Test fun `ordinary setters still use active profile and explicit setters stay pinned`() = runBlocking {
        fixture { f ->
            f.active.value = 2; f.settings.setStripHdr10PlusSei(true)
            f.settings.setBufferBackBufferDurationMs(90_000, profileId = 1)
            assertFalse(f.settings.playerSettingsForProfile(1).first().stripHdr10PlusSei)
            assertTrue(f.settings.playerSettingsForProfile(2).first().stripHdr10PlusSei)
            assertEquals(90_000, f.settings.playerSettingsForProfile(1).first().bufferSettings.backBufferDurationMs)
            assertNotEquals(90_000, f.settings.playerSettingsForProfile(2).first().bufferSettings.backBufferDurationMs)
        }
    }
    @Test fun `cancelled waiter cannot begin a second profile mutation`() = runBlocking {
        fixture { f ->
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            f.first.afterUpdate = { prefs ->
                if (prefs[stringPreferencesKey("assessment_revert_snapshot")] != null) {
                    f.first.afterUpdate = null; entered.complete(Unit); release.await()
                }
            }
            val first = async { DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048) }
            withTimeout(5_000) { entered.await() }; f.active.value = 2
            val second = launch(start = CoroutineStart.UNDISPATCHED) { DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048) }
            second.cancelAndJoin(); release.complete(Unit); withTimeout(5_000) { first.await() }
            assertNull(f.settings.assessmentRevertSnapshotForProfile(2).first())
            assertFalse(f.settings.playerSettingsForProfile(2).first().stripHdr10PlusSei)
        }
    }

    @Test fun `network guard rechecks after waiting and precedes rollback and settings writes`() = runBlocking {
        fixture { f ->
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            f.first.afterUpdate = { prefs ->
                if (prefs[stringPreferencesKey("assessment_revert_snapshot")] != null) {
                    f.first.afterUpdate = null; entered.complete(Unit); release.await()
                }
            }
            val first = async { DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048, 1) }
            withTimeout(5_000) { entered.await() }
            val untouched = f.second.data.value; var current = true
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { DeviceAssessmentApplier.applyIfCurrent(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048, 2) { current } }
            }
            current = false; release.complete(Unit)
            withTimeout(5_000) { first.await() }
            val failure = withTimeout(5_000) { second.await() }.exceptionOrNull()
            assertTrue(failure is DeviceAssessmentApplier.StaleAssessment)
            assertEquals(untouched, f.second.data.value)
        }
    }


    @Test fun `validated Apply rejects changed saved settings before snapshot`() = runBlocking {
        fixture { f ->
            val source = com.nuvio.tv.core.player.LastPlaybackDiagnostics.EMPTY
            val inputs = AssessmentInputs.capture(f.settings.playerSettingsForProfile(1).first(), source)
            f.settings.setBufferBackBufferDurationMs(19_000, profileId = 1)
            val before = f.first.data.value
            val failure = runCatching { DeviceAssessmentApplier.applyValidated(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048, 1, inputs) { true } }.exceptionOrNull()
            assertTrue(failure is DeviceAssessmentApplier.StaleAssessment); assertEquals(before, f.first.data.value)
        }
    }
    @Test fun `validated Apply rejects changed saved source before snapshot`() = runBlocking {
        fixture { f ->
            val source = com.nuvio.tv.core.player.LastPlaybackDiagnostics.EMPTY
            val inputs = AssessmentInputs.capture(f.settings.playerSettingsForProfile(1).first(), source)
            f.settings.setLastPlaybackDiagnostics(source.copy(timestampMs = 100, streamUrl = "https://example.invalid/source"))
            val before = f.first.data.value
            val failure = runCatching { DeviceAssessmentApplier.applyValidated(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048, 1, inputs) { true } }.exceptionOrNull()
            assertTrue(failure is DeviceAssessmentApplier.StaleAssessment); assertEquals(before, f.first.data.value)
        }
    }
    @Test fun `queued validated Apply reads current store even when UI guard stays true`() = runBlocking {
        fixture { f ->
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            f.first.afterUpdate = { prefs -> if (prefs[stringPreferencesKey("assessment_revert_snapshot")] != null) {
                f.first.afterUpdate = null; entered.complete(Unit); release.await()
            } }
            val inputs = AssessmentInputs.capture(f.settings.playerSettingsForProfile(1).first(), com.nuvio.tv.core.player.LastPlaybackDiagnostics.EMPTY)
            val first = async { DeviceAssessmentApplier.apply(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048, 1) }
            withTimeout(5_000) { entered.await() }
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                runCatching { DeviceAssessmentApplier.applyValidated(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = false), null, 2_048, 1, inputs) { true } }
            }
            release.complete(Unit); withTimeout(5_000) { first.await() }
            val failure = withTimeout(5_000) { second.await() }.exceptionOrNull()
            assertTrue(failure is DeviceAssessmentApplier.StaleAssessment)
            assertTrue(f.settings.playerSettingsForProfile(1).first().stripHdr10PlusSei)
        }
    }
    @Test fun `fresh validated Apply writes and retains rollback`() = runBlocking {
        fixture { f ->
            val before = f.settings.playerSettingsForProfile(1).first()
            val inputs = AssessmentInputs.capture(before, com.nuvio.tv.core.player.LastPlaybackDiagnostics.EMPTY)
            assertEquals(1, DeviceAssessmentApplier.applyValidated(f.settings, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048, 1, inputs) { true }.writtenCount)
            assertTrue(f.settings.playerSettingsForProfile(1).first().stripHdr10PlusSei)
            assertNotNull(f.settings.assessmentRevertSnapshotForProfile(1).first())
            assertTrue(DeviceAssessmentApplier.revert(f.settings, 1)); assertFalse(f.settings.playerSettingsForProfile(1).first().stripHdr10PlusSei)
        }
    }
    @Test fun `guard rechecks after suspending settings read before snapshot`() = runBlocking {
        val store = mockk<PlayerSettingsDataStore>(); var current = true
        val settings = com.nuvio.tv.data.local.PlayerSettings()
        every { store.playerSettingsForProfile(1) } returns flow { current = false; emit(settings) }
        val failure = runCatching { DeviceAssessmentApplier.applyIfCurrent(store, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048, 1) { current } }.exceptionOrNull()
        assertTrue(failure is DeviceAssessmentApplier.StaleAssessment)
        io.mockk.coVerify(exactly = 0) { store.setAssessmentRevertSnapshot(any(), any()) }
    }


    @Test fun `profile input values use same saved emission and original decoder`() = runBlocking {
        fixture { f ->
            val source = com.nuvio.tv.core.player.LastPlaybackDiagnostics(timestampMs = 900, streamUrl = "https://example.invalid/renewed")
            f.settings.setLastPlaybackDiagnostics(source); f.settings.setBufferBackBufferDurationMs(19_000)
            val (settings, diagnostics) = f.settings.assessmentInputValuesForProfile(1).first()
            assertEquals(f.settings.playerSettingsForProfile(1).first(), settings)
            assertEquals(source, diagnostics); assertEquals(19_000, settings.bufferSettings.backBufferDurationMs)
            assertEquals(com.nuvio.tv.core.player.LastPlaybackDiagnostics.EMPTY, f.settings.assessmentInputValuesForProfile(2).first().second)
        }
    }

    @Test fun diagnosticMigrationAndWritesAreIsolatedAndRetryable() = runBlocking {
        fixture { f ->
            val key = stringPreferencesKey("last_playback_diagnostics_json")
            val sample = com.nuvio.tv.core.player.LastPlaybackDiagnostics(timestampMs=123,streamUrl="https://example.invalid/test")
            f.first.updateData { it.toMutablePreferences().apply { this[key] = sample.toJson() } }
            val legacy = f.first.data.value
            f.diagnosticFirst.failWrite = true
            assertEquals(com.nuvio.tv.core.player.LastPlaybackDiagnostics.EMPTY,
                f.settings.lastPlaybackDiagnosticsForProfile(1).first())
            assertEquals(legacy,f.first.data.value)
            f.diagnosticFirst.failWrite = false
            assertEquals(sample,f.settings.lastPlaybackDiagnosticsForProfile(1).first())
            assertNull(f.first.data.value[key])
            val clean = f.first.data.value
            val updated = sample.copy(timestampMs=456)
            f.settings.setLastPlaybackDiagnostics(updated)
            assertEquals(clean,f.first.data.value)
            assertEquals(updated,f.settings.lastPlaybackDiagnosticsForProfile(1).first())
            assertEquals(com.nuvio.tv.core.player.LastPlaybackDiagnostics.EMPTY,
                f.settings.lastPlaybackDiagnosticsForProfile(2).first())
            f.active.value = 2
            f.settings.setLastPlaybackDiagnostics(sample.copy(timestampMs=789),1) { false }
            assertEquals(updated,f.settings.lastPlaybackDiagnosticsForProfile(1).first())
            f.active.value = 1
            f.settings.setLastPlaybackDiagnostics(sample)
            assertEquals(updated,f.settings.lastPlaybackDiagnosticsForProfile(1).first())
            f.diagnosticFirst.failWrite = true
            assertTrue(runCatching { f.settings.setLastPlaybackDiagnostics(updated.copy(timestampMs=900)) }.exceptionOrNull() is java.io.IOException)
            assertEquals(clean,f.first.data.value)
        }
    }
    @Test fun passiveDeliveryLedgerUsesOnlyOwnedLocalDiagnosticStoreAndExpires() = runBlocking {
        fixture { f ->
            val tracker=com.nuvio.tv.core.network.DiagnosticNetworkTracker()
            tracker.start();tracker.available("a");tracker.capabilities("a","wifi");tracker.links("a","route")
            val token=tracker.token("a")
            val endpoint=com.nuvio.tv.ui.screens.player.PlaybackEndpoint("https","private.example",443)
            val scope=requireNotNull(tracker.deliveryScope(token,token,1,7,endpoint))
            val value=requireNotNull(com.nuvio.tv.core.player.CinemaDeliveryObservation.create(scope,1000L,3000L,8000000.0,3))
            var now=4000L;var authorized=false
            val clock={now};val allowed={authorized}
            val key=stringPreferencesKey("cinema_delivery_local_v1")
            val original=f.first.data.value
            assertFalse(f.settings.saveCinemaDelivery(value,clock,allowed))
            assertNull(f.diagnosticFirst.data.value[key])
            authorized=true
            assertFalse(f.settings.saveCinemaDelivery(value,clock,allowed))
            assertFalse(f.settings.cinemaDeliveryConsent(1).first())
            assertFalse(f.settings.setCinemaDeliveryConsent(1,false,true,{ true }))
            assertFalse(f.settings.setCinemaDeliveryConsent(1,false,true,{ false },homologated=true))
            assertTrue(f.settings.setCinemaDeliveryConsent(1,false,true,{ true },homologated=true))
            assertTrue(f.settings.cinemaDeliveryConsent(1).first())
            assertFalse(f.settings.setCinemaDeliveryConsent(1,false,true,{ true },homologated=true))
            assertTrue(f.settings.saveCinemaDelivery(value,clock,allowed))
            assertEquals(original,f.first.data.value)
            val raw=requireNotNull(f.diagnosticFirst.data.value[key])
            assertFalse(raw.contains("private.example"));assertFalse(raw.contains("https"))
            assertEquals(value,f.settings.readCinemaDelivery(scope,clock,allowed))
            now=5000L
            assertFalse(f.settings.saveCinemaDelivery(value,clock,allowed))
            assertEquals(raw,f.diagnosticFirst.data.value[key])
            f.active.value=2
            assertNull(f.settings.readCinemaDelivery(scope,clock,allowed))
            assertFalse(f.settings.saveCinemaDelivery(value,clock,allowed))
            assertNull(f.diagnosticSecond.data.value[key])
            f.active.value=1;authorized=false
            assertNull(f.settings.readCinemaDelivery(scope,clock,allowed))
            authorized=true
            tracker.links("a","changed")
            val fresh=tracker.token("a")
            val other=requireNotNull(tracker.deliveryScope(fresh,fresh,1,7,endpoint))
            assertNull(f.settings.readCinemaDelivery(other,clock,allowed))
            now=61001L
            assertNull(f.settings.readCinemaDelivery(scope,clock,allowed))
            now=2000L
            assertNull(f.settings.readCinemaDelivery(scope,clock,allowed))
            now=4000L
            f.diagnosticFirst.failWrite=true
            val newer=requireNotNull(com.nuvio.tv.core.player.CinemaDeliveryObservation.create(scope,2000L,4000L,9000000.0,3))
            assertFalse(f.settings.saveCinemaDelivery(newer,clock,allowed))
            assertEquals(raw,f.diagnosticFirst.data.value[key])
            f.diagnosticFirst.failWrite=false
            f.active.value=2
            assertFalse(f.settings.setCinemaDeliveryConsent(1,true,false,{ true },homologated=true))
            f.active.value=1
            assertTrue(f.settings.setCinemaDeliveryConsent(1,true,false,{ true },homologated=true))
            assertFalse(f.settings.cinemaDeliveryConsent(1).first())
            assertNull(f.diagnosticFirst.data.value[key])
            assertNull(f.settings.readCinemaDelivery(scope,clock,allowed))
            assertFalse(f.settings.saveCinemaDelivery(newer,clock,allowed))
        }
    }
}
