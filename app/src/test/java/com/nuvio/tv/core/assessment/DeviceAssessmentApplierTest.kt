package com.nuvio.tv.core.assessment

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.FrameRateMatchingMode
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamResolution
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DeviceAssessmentApplierTest {
    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        private val mutex = Mutex()
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            mutex.withLock { transform(data.value).also { data.value = it } }
    }

    private suspend fun withStore(block: suspend (PlayerSettingsDataStore) -> Unit) {
        val memory = MemoryStore()
        val manager = mockk<ProfileManager>()
        every { manager.activeProfileId } returns MutableStateFlow(0)
        every { manager.activeProfileReady } returns MutableStateFlow(true)
        every { manager.profileSelectionRevision } returns MutableStateFlow(0L)
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(0, "player_settings") } returns memory
        every { factory.get(0, com.nuvio.tv.data.local.PLAYBACK_DIAGNOSTICS_FEATURE) } returns MemoryStore()
        val settings = PlayerSettingsDataStore(factory, manager, mockk(relaxed = true))
        try {
            // Let the real one-time migration transaction finish before choosing custom values.
            withTimeout(5_000) {
                memory.data.first {
                    it[booleanPreferencesKey("migration_target_buffer_size_reduced_done")] == true
                }
            }
            block(settings)
        } finally {
            val scopeField = PlayerSettingsDataStore::class.java.getDeclaredField("ioScope")
                .apply { isAccessible = true }
            (scopeField.get(settings) as CoroutineScope).cancel()
        }
    }

    @Test
    fun assessmentReadsMigratedInactiveProfile() = runBlocking {
        val active = MemoryStore()
        val inactive = MemoryStore()
        val manager = mockk<ProfileManager>()
        every { manager.activeProfileId } returns MutableStateFlow(0)
        every { manager.activeProfileReady } returns MutableStateFlow(true)
        every { manager.profileSelectionRevision } returns MutableStateFlow(0L)
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(0, "player_settings") } returns active
        every { factory.get(1, "player_settings") } returns inactive
        every { factory.get(1, com.nuvio.tv.data.local.PLAYBACK_DIAGNOSTICS_FEATURE) } returns MemoryStore()
        val store = PlayerSettingsDataStore(factory, manager, mockk(relaxed = true))
        try {
            withTimeout(5_000) { store.assessmentInputValuesForProfile(1).first() }
            assertEquals(true, inactive.data.value[booleanPreferencesKey("migration_target_buffer_size_reduced_done")])
            assertEquals(store.playerSettingsForProfile(1).first(), store.assessmentInputValuesForProfile(1).first().first)
        } finally {
            val field = PlayerSettingsDataStore::class.java.getDeclaredField("ioScope").apply { isAccessible = true }
            (field.get(store) as CoroutineScope).cancel()
        }
    }

    @Test
    fun `reverting a recommendation preserves custom buffer settings including zero rewind`() = runBlocking {
        withStore { store ->
            for (backBufferMs in listOf(0, 9_000, 120_000)) {
                store.setBufferBackBufferDurationMs(backBufferMs)
                store.setBufferRetainBackBufferFromKeyframe(true)
                store.setStripHdr10PlusSei(false)
                val before = store.playerSettings.first()
                DeviceAssessmentApplier.apply(store, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048)
                assertEquals(backBufferMs, JSONObject(store.assessmentRevertSnapshot.first()!!)
                    .getInt("backBufferDurationMs"))
                assertTrue(store.playerSettings.first().stripHdr10PlusSei)
                assertTrue(DeviceAssessmentApplier.revert(store))
                val restored = store.playerSettings.first()
                assertEquals(before.bufferSettings, restored.bufferSettings)
                assertEquals(before.stripHdr10PlusSei, restored.stripHdr10PlusSei)
                assertEquals(before.nuvioPerformanceModeEnabled, restored.nuvioPerformanceModeEnabled)
                assertNull(store.assessmentRevertSnapshot.first())
            }
        }
    }

    @Test
    fun `revert restores rewind changed indirectly by the native preset setter`() = runBlocking {
        withStore { store ->
            store.setBufferBackBufferDurationMs(23_000)
            val before = store.playerSettings.first()
            DeviceAssessmentApplier.apply(store,
                AssessmentApplyPlan(nuvioPerformanceModeEnabled = false), null, 2_048)
            assertNotEquals(23_000, store.playerSettings.first().bufferSettings.backBufferDurationMs)
            assertTrue(DeviceAssessmentApplier.revert(store))
            assertEquals(before.bufferSettings, store.playerSettings.first().bufferSettings)
        }
    }

    @Test
    fun `legacy snapshots retain the current rewind when the original value is unavailable`() = runBlocking {
        withStore { store ->
            DeviceAssessmentApplier.apply(store, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048)
            val legacy = JSONObject(store.assessmentRevertSnapshot.first()!!)
            legacy.remove("backBufferDurationMs")
            store.setAssessmentRevertSnapshot(legacy.toString())
            store.setBufferBackBufferDurationMs(17_000)
            assertTrue(DeviceAssessmentApplier.revert(store))
            assertEquals(17_000, store.playerSettings.first().bufferSettings.backBufferDurationMs)
            assertFalse(store.playerSettings.first().stripHdr10PlusSei)
            assertNull(store.assessmentRevertSnapshot.first())
        }
    }

    private fun oldFormatSnapshot(s: PlayerSettings) = JSONObject().apply {
        put("timestampMs", 1L)
        put("nuvioPerformanceModeEnabled", s.nuvioPerformanceModeEnabled)
        put("bufferEngineEnabled", s.bufferEngineEnabled)
        put("parallelNetworkEnabled", s.parallelNetworkEnabled)
        put("bufferBudgetManaged", s.bufferBudgetManaged)
        put("allowLargeTargetBuffer", s.allowLargeTargetBuffer)
        put("targetBufferSizeMb", s.bufferSettings.targetBufferSizeMb)
        put("minBufferMs", s.bufferSettings.minBufferMs)
        put("maxBufferMs", s.bufferSettings.maxBufferMs)
        put("backBufferDurationMs", s.bufferSettings.backBufferDurationMs)
        put("bufferForPlaybackMs", s.bufferSettings.bufferForPlaybackMs)
        put("bufferForPlaybackAfterRebufferMs", s.bufferSettings.bufferForPlaybackAfterRebufferMs)
        put("useParallelConnections", s.useParallelConnections)
        put("parallelConnectionCount", s.parallelConnectionCount)
        put("parallelChunkSizeKb", s.parallelChunkSizeKb)
        put("enableHttp2", s.enableHttp2)
        put("vodCacheEnabled", s.vodCacheEnabled)
        put("vodCacheSizeMode", s.vodCacheSizeMode.name)
        put("frameRateMatchingMode", s.frameRateMatchingMode.name)
        put("resolutionMatchingEnabled", s.resolutionMatchingEnabled)
        put("dv7HandlingMode", s.dv7HandlingMode.name)
        put("dv5ToDv81Enabled", s.dv5ToDv81Enabled)
        put("stripHdr10PlusSei", s.stripHdr10PlusSei)
        put("forceOpticalPassthrough", s.forceOpticalPassthrough)
        put("deniedCodecHandling", "TRANSCODE_AC3")
        put("allowAc3Passthrough", false)
        put("allowEac3Passthrough", false)
        put("allowTrueHdPassthrough", false)
        put("allowDtsPassthrough", false)
        put("allowDtsHdPassthrough", false)
        put("matPassthroughEnabled", true)
    }

    @Test
    fun `old snapshot with audio format fields reverts the kept fields and ignores the rest`() = runBlocking {
        withStore { store ->
            store.setBufferBackBufferDurationMs(21_000)
            store.setStripHdr10PlusSei(false)
            store.setForceOpticalPassthrough(true)
            val before = store.playerSettings.first()
            store.setAssessmentRevertSnapshot(oldFormatSnapshot(before).toString())
            store.setStripHdr10PlusSei(true)
            store.setForceOpticalPassthrough(false)
            val changed = store.playerSettings.first()

            assertTrue(DeviceAssessmentApplier.revert(store))

            val restored = store.playerSettings.first()
            assertFalse(restored.stripHdr10PlusSei)
            assertTrue(restored.forceOpticalPassthrough)
            assertEquals(before.bufferSettings, restored.bufferSettings)
            assertEquals(changed.surroundFormatMode, restored.surroundFormatMode)
            assertEquals(changed.deniedCodecHandling, restored.deniedCodecHandling)
            assertEquals(changed.allowAc3Passthrough, restored.allowAc3Passthrough)
            assertEquals(changed.allowEac3Passthrough, restored.allowEac3Passthrough)
            assertEquals(changed.allowTruehdPassthrough, restored.allowTruehdPassthrough)
            assertEquals(changed.allowDtsPassthrough, restored.allowDtsPassthrough)
            assertEquals(changed.allowDtshdPassthrough, restored.allowDtshdPassthrough)
            assertNull(store.assessmentRevertSnapshot.first())
        }
    }

    @Test
    fun `new snapshots no longer capture audio format settings`() = runBlocking {
        withStore { store ->
            DeviceAssessmentApplier.apply(store, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048)
            val snapshot = JSONObject(store.assessmentRevertSnapshot.first()!!)
            assertTrue(snapshot.has("forceOpticalPassthrough"))
            listOf("deniedCodecHandling", "allowAc3Passthrough", "allowEac3Passthrough", "allowTrueHdPassthrough",
                "allowDtsPassthrough", "allowDtsHdPassthrough", "matPassthroughEnabled")
                .forEach { assertFalse(it, snapshot.has(it)) }
        }
    }

    @Test
    fun `Connections back to Automatic keeps the saved count and chunk size`() = runBlocking {
        withStore { store ->
            store.setParallelNetworkEnabled(true)
            store.setUseParallelConnections(true)
            store.setParallelConnectionCount(4)
            store.setParallelChunkSizeKb(16 * 1024)
            val outcome = DeviceAssessmentApplier.apply(store,
                AssessmentApplyPlan(parallelNetworkEnabled = false), null, 2_048)
            assertEquals(1, outcome.writtenCount)
            val after = store.playerSettings.first()
            assertFalse(after.parallelNetworkEnabled)
            assertTrue(after.useParallelConnections)
            assertEquals(4, after.parallelConnectionCount)
            assertEquals(16 * 1024, after.parallelChunkSizeKb)
            assertTrue(DeviceAssessmentApplier.revert(store))
            assertTrue(store.playerSettings.first().parallelNetworkEnabled)
        }
    }

    @Test
    fun `memory check ignores parallel connections that Custom network leaves unused`() = runBlocking {
        for (customNetwork in listOf(false, true)) {
            withStore { store ->
                store.setBufferBudgetManaged(false)
                store.setBufferTargetSizeMb(300)
                store.setUseParallelConnections(true)
                store.setParallelConnectionCount(4)
                store.setParallelChunkSizeKb(16 * 1024)
                store.setParallelNetworkEnabled(customNetwork)
                DeviceAssessmentApplier.apply(store, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 300)
                val target = store.playerSettings.first().bufferSettings.targetBufferSizeMb
                if (customNetwork) assertTrue(target < 300) else assertEquals(300, target)
            }
        }
    }

    @Test
    fun `revert without a snapshot leaves settings alone`() = runBlocking {
        withStore { store ->
            store.setBufferBackBufferDurationMs(19_000)
            val before = store.playerSettings.first()
            assertFalse(DeviceAssessmentApplier.revert(store))
            assertEquals(before, store.playerSettings.first())
            assertFalse(store.ciAuraActive.first())
        }
    }

    @Test
    fun `successive CI-AURA applies preserve original manual baseline and disable cleanly on restore`() = runBlocking {
        withStore { store ->
            assertFalse(store.ciAuraActive.first())
            store.setBufferBackBufferDurationMs(19_000)
            store.setStripHdr10PlusSei(false)
            store.setForceOpticalPassthrough(true)
            store.setFrameRateMatchingMode(FrameRateMatchingMode.OFF)
            val originalManual = store.playerSettings.first()

            // First CI-AURA apply captures manual baseline and activates CI-AURA flag.
            DeviceAssessmentApplier.apply(
                store,
                AssessmentApplyPlan(stripHdr10PlusSei = true, forceOpticalPassthrough = false),
                null,
                2_048
            )
            assertTrue(store.ciAuraActive.first())
            val baselineAfterFirst = store.assessmentRevertSnapshot.first()
            assertNotNull(baselineAfterFirst)
            assertTrue(DeviceAssessmentApplier.hasValidManualSnapshot(baselineAfterFirst))

            // Second CI-AURA apply changes additional fields without overwriting the preserved manual baseline.
            DeviceAssessmentApplier.apply(
                store,
                AssessmentApplyPlan(frameRateMatchingMode = FrameRateMatchingMode.START_STOP, stripHdr10PlusSei = false),
                null,
                2_048
            )
            assertTrue(store.ciAuraActive.first())
            assertEquals(baselineAfterFirst, store.assessmentRevertSnapshot.first())

            // Restoring manual configuration restores all original manual values and disables CI-AURA.
            assertTrue(DeviceAssessmentApplier.revert(store))
            val restored = store.playerSettings.first()
            assertFalse(store.ciAuraActive.first())
            assertNull(store.assessmentRevertSnapshot.first())
            assertEquals(originalManual.stripHdr10PlusSei, restored.stripHdr10PlusSei)
            assertEquals(originalManual.forceOpticalPassthrough, restored.forceOpticalPassthrough)
            assertEquals(originalManual.frameRateMatchingMode, restored.frameRateMatchingMode)
            assertEquals(originalManual.bufferSettings, restored.bufferSettings)
            assertEquals(originalManual.surroundFormatMode, restored.surroundFormatMode)
            assertEquals(originalManual.allowAc3Passthrough, restored.allowAc3Passthrough)

            // Manual mode stays completely independent after restoration (no auto re-apply).
            store.setStripHdr10PlusSei(true)
            assertTrue(store.playerSettings.first().stripHdr10PlusSei)
            assertFalse(store.ciAuraActive.first())
        }
    }

    @Test
    fun `invalid or corrupt manual snapshot refuses restore without overwriting preferences`() = runBlocking {
        withStore { store ->
            store.setStripHdr10PlusSei(true)
            store.setBufferBackBufferDurationMs(14_000)
            store.setCiAuraActive(true)
            store.setAssessmentRevertSnapshot("{corrupt-json")
            val beforeCorrupt = store.playerSettings.first()
            assertFalse(DeviceAssessmentApplier.hasValidManualSnapshot("{corrupt-json"))
            assertFalse(DeviceAssessmentApplier.revert(store))
            assertEquals(beforeCorrupt, store.playerSettings.first())
            assertTrue(store.ciAuraActive.first())

            val incomplete = JSONObject().put("minBufferMs", 10_000).toString()
            store.setAssessmentRevertSnapshot(incomplete)
            assertFalse(DeviceAssessmentApplier.hasValidManualSnapshot(incomplete))
            assertFalse(DeviceAssessmentApplier.revert(store))
            assertEquals(beforeCorrupt, store.playerSettings.first())
            assertTrue(store.ciAuraActive.first())
        }
    }

    @Test
    fun `profile isolation keeps manual baseline and ciAuraActive separate per profile`() = runBlocking {
        val p0 = MemoryStore()
        val p1 = MemoryStore()
        val manager = mockk<ProfileManager>()
        every { manager.activeProfileId } returns MutableStateFlow(0)
        every { manager.activeProfileReady } returns MutableStateFlow(true)
        every { manager.profileSelectionRevision } returns MutableStateFlow(0L)
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(0, "player_settings") } returns p0
        every { factory.get(1, "player_settings") } returns p1
        every { factory.get(0, com.nuvio.tv.data.local.PLAYBACK_DIAGNOSTICS_FEATURE) } returns MemoryStore()
        every { factory.get(1, com.nuvio.tv.data.local.PLAYBACK_DIAGNOSTICS_FEATURE) } returns MemoryStore()
        val store = PlayerSettingsDataStore(factory, manager, mockk(relaxed = true))
        try {
            withTimeout(5_000) {
                p0.data.first { it[booleanPreferencesKey("migration_target_buffer_size_reduced_done")] == true }
                store.playerSettingsForProfile(1).first()
            }
            store.setStripHdr10PlusSei(false, profileId = 0)
            store.setStripHdr10PlusSei(true, profileId = 1)
            val p1Before = store.playerSettingsForProfile(1).first()

            DeviceAssessmentApplier.apply(store, AssessmentApplyPlan(stripHdr10PlusSei = true), null, 2_048, profileId = 0)
            assertTrue(store.ciAuraActiveForProfile(0).first())
            assertFalse(store.ciAuraActiveForProfile(1).first())
            assertNotNull(store.assessmentRevertSnapshotForProfile(0).first())
            assertNull(store.assessmentRevertSnapshotForProfile(1).first())
            assertEquals(p1Before, store.playerSettingsForProfile(1).first())

            assertTrue(DeviceAssessmentApplier.revert(store, profileId = 0))
            assertFalse(store.ciAuraActiveForProfile(0).first())
            assertFalse(store.playerSettingsForProfile(0).first().stripHdr10PlusSei)
            assertEquals(p1Before, store.playerSettingsForProfile(1).first())
        } finally {
            val field = PlayerSettingsDataStore::class.java.getDeclaredField("ioScope").apply { isAccessible = true }
            (field.get(store) as CoroutineScope).cancel()
        }
    }

    @Test
    fun `mergeBaselineSnapshot keeps original source baseline across successive applies`() = runBlocking {
        withStore { store ->
            val before = store.playerSettings.first()
            val manualPrefs = DebridStreamPreferences(preferredResolutions = listOf(DebridStreamResolution.P1080))
            val firstAfter = manualPrefs.copy(preferredResolutions = listOf(DebridStreamResolution.P2160))
            val secondAfter = firstAfter.copy(preferredResolutions = listOf(DebridStreamResolution.P720))

            val firstSnap = DeviceAssessmentApplier.mergeBaselineSnapshot(
                existingRaw = null,
                before = before,
                sourcePlan = AssessmentSourcePlan(manualPrefs, firstAfter),
                audioChanged = false
            )
            val mergedSnap = DeviceAssessmentApplier.mergeBaselineSnapshot(
                existingRaw = firstSnap,
                before = before.copy(stripHdr10PlusSei = !before.stripHdr10PlusSei),
                sourcePlan = AssessmentSourcePlan(firstAfter, secondAfter),
                audioChanged = false
            )
            val parsed = JSONObject(mergedSnap)
            assertEquals(before.stripHdr10PlusSei, parsed.getBoolean("stripHdr10PlusSei"))
            assertTrue(parsed.getJSONObject("sourcePreferencesBefore").toString().contains("P1080"))
            assertTrue(parsed.getJSONObject("sourcePreferencesAfter").toString().contains("P720"))
        }
    }

    private fun baseValidSnapshotJson(store: PlayerSettingsDataStore): String = runBlocking {
        val s = store.playerSettings.first()
        DeviceAssessmentApplier.mergeBaselineSnapshot(
            existingRaw = null,
            before = s,
            sourcePlan = null,
            audioChanged = false
        )
    }

    @Test
    fun `invalid boolean or integer or audio enum or incomplete source objects fail validation without writing`() = runBlocking {
        withStore { store ->
            store.setStripHdr10PlusSei(false)
            store.setBufferBackBufferDurationMs(15_000)
            store.setCiAuraActive(true)
            val beforeSettings = store.playerSettings.first()
            val beforeCiAura = store.ciAuraActive.first()

            // 1. Invalid boolean in snapshot.
            val badBoolSnap = JSONObject(baseValidSnapshotJson(store)).apply {
                put("stripHdr10PlusSei", "not_a_boolean")
            }.toString()
            store.setAssessmentRevertSnapshot(badBoolSnap)
            assertFalse(DeviceAssessmentApplier.hasValidManualSnapshot(badBoolSnap))
            assertFalse(DeviceAssessmentApplier.revert(store))
            assertEquals(beforeSettings, store.playerSettings.first())
            assertEquals(beforeCiAura, store.ciAuraActive.first())
            assertEquals(badBoolSnap, store.assessmentRevertSnapshot.first())

            // 2. Invalid integer (including invalid backBufferDurationMs).
            val badIntSnap = JSONObject(baseValidSnapshotJson(store)).apply {
                put("minBufferMs", "12000")
            }.toString()
            store.setAssessmentRevertSnapshot(badIntSnap)
            assertFalse(DeviceAssessmentApplier.hasValidManualSnapshot(badIntSnap))
            assertFalse(DeviceAssessmentApplier.revert(store))
            assertEquals(beforeSettings, store.playerSettings.first())
            assertEquals(beforeCiAura, store.ciAuraActive.first())
            assertEquals(badIntSnap, store.assessmentRevertSnapshot.first())

            val badBackBufferSnap = JSONObject(baseValidSnapshotJson(store)).apply {
                put("backBufferDurationMs", "invalid_int")
            }.toString()
            store.setAssessmentRevertSnapshot(badBackBufferSnap)
            assertFalse(DeviceAssessmentApplier.hasValidManualSnapshot(badBackBufferSnap))
            assertFalse(DeviceAssessmentApplier.revert(store))
            assertEquals(beforeSettings, store.playerSettings.first())
            assertEquals(beforeCiAura, store.ciAuraActive.first())

            // 3. Invalid audio enum / malformed assessmentAudioPresetV1.
            val badAudioEnumSnap = JSONObject(baseValidSnapshotJson(store)).apply {
                put(
                    "assessmentAudioPresetV1",
                    JSONObject().apply {
                        put("mode", "INVALID_MODE")
                        put("channels", "CH_2_0")
                        put("handling", "DECODE_PCM")
                        put("systemPassthrough", false)
                        put("dtsHdTv", false)
                        put("arcSoundbar", false)
                        put("ac3", false)
                        put("eac3", false)
                        put("trueHd", false)
                        put("dts", false)
                        put("dtsHd", false)
                    }
                )
            }.toString()
            store.setAssessmentRevertSnapshot(badAudioEnumSnap)
            assertFalse(DeviceAssessmentApplier.hasValidManualSnapshot(badAudioEnumSnap))
            assertFalse(DeviceAssessmentApplier.revert(store))
            assertEquals(beforeSettings, store.playerSettings.first())
            assertEquals(beforeCiAura, store.ciAuraActive.first())
            assertEquals(badAudioEnumSnap, store.assessmentRevertSnapshot.first())

            // 4. Incomplete sourcePreferencesBefore / sourcePreferencesAfter pair.
            val incompleteSourceSnap = JSONObject(baseValidSnapshotJson(store)).apply {
                put("sourcePreferencesBefore", JSONObject().put("maxResults", 8))
                put("sourcePreferencesAfter", JSONObject().put("maxResults", 12))
            }.toString()
            store.setAssessmentRevertSnapshot(incompleteSourceSnap)
            assertFalse(DeviceAssessmentApplier.hasValidManualSnapshot(incompleteSourceSnap))
            assertFalse(DeviceAssessmentApplier.revert(store))
            assertEquals(beforeSettings, store.playerSettings.first())
            assertEquals(beforeCiAura, store.ciAuraActive.first())
            assertEquals(incompleteSourceSnap, store.assessmentRevertSnapshot.first())
        }
    }

    @Test
    fun `apply with active CI-AURA and invalid snapshot throws StaleAssessment without writing`() = runBlocking {
        withStore { store ->
            store.setStripHdr10PlusSei(false)
            store.setCiAuraActive(true)
            val invalidSnap = JSONObject(baseValidSnapshotJson(store)).apply {
                put("stripHdr10PlusSei", "invalid_bool")
            }.toString()
            store.setAssessmentRevertSnapshot(invalidSnap)
            val beforeSettings = store.playerSettings.first()

            assertThrows(DeviceAssessmentApplier.StaleAssessment::class.java) {
                runBlocking {
                    DeviceAssessmentApplier.apply(
                        store,
                        AssessmentApplyPlan(stripHdr10PlusSei = true),
                        null,
                        2_048
                    )
                }
            }
            assertEquals(beforeSettings, store.playerSettings.first())
            assertTrue(store.ciAuraActive.first())
            assertEquals(invalidSnap, store.assessmentRevertSnapshot.first())
        }
    }

    @Test
    fun `app-generated snapshot with source preferences is valid while invalid enum elements are rejected`() = runBlocking {
        withStore { store ->
            val before = store.playerSettings.first()
            val manualPrefs = DebridStreamPreferences(preferredResolutions = listOf(DebridStreamResolution.P1080))
            val recommendedPrefs = manualPrefs.copy(preferredResolutions = listOf(DebridStreamResolution.P2160))
            val validGenerated = DeviceAssessmentApplier.mergeBaselineSnapshot(
                existingRaw = null,
                before = before,
                sourcePlan = AssessmentSourcePlan(manualPrefs, recommendedPrefs),
                audioChanged = false
            )
            assertTrue(DeviceAssessmentApplier.hasValidManualSnapshot(validGenerated))

            val corruptedElementSnap = JSONObject(validGenerated).apply {
                val srcBefore = getJSONObject("sourcePreferencesBefore")
                srcBefore.put("preferredResolutions", org.json.JSONArray().put("INVALID_RES_9999P"))
            }.toString()
            assertFalse(DeviceAssessmentApplier.hasValidManualSnapshot(corruptedElementSnap))

            val nullElementSnap = JSONObject(validGenerated).apply {
                val srcBefore = getJSONObject("sourcePreferencesBefore")
                srcBefore.put("preferredReleaseGroups", org.json.JSONArray().put(JSONObject.NULL))
            }.toString()
            assertFalse(DeviceAssessmentApplier.hasValidManualSnapshot(nullElementSnap))
        }
    }
}
