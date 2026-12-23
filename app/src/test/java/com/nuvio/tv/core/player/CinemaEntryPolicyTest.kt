package com.nuvio.tv.core.player

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.nuvio.tv.data.local.CinemaSettingsStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CinemaEntryPolicyTest {
    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    @Test fun releaseGateHonorsExplicitDenialAndAdvancedDoesNotBecomeAutomatic() {
        val active = CinemaPreferences(enabled = true, selectionMode = CinemaSelectionMode.AUTOMATIC)
        assertNull(active.automaticEntry(homologated = false))
        assertEquals(active, active.automaticEntry())
        assertEquals(active, active.automaticEntry(homologated = true))
        assertNull(active.copy(enabled = false).automaticEntry(homologated = true))
        assertNull(active.copy(selectionMode = CinemaSelectionMode.ADVANCED).automaticEntry(homologated = true))
    }

    private fun assessmentPlan(resolution: com.nuvio.tv.domain.model.DebridStreamResolution?,
        base: com.nuvio.tv.domain.model.DebridStreamPreferences = com.nuvio.tv.domain.model.DebridStreamPreferences()
    ) = com.nuvio.tv.core.assessment.assessSourcePreferences(base,
        com.nuvio.tv.core.assessment.AssessmentSourceCapabilities(resolution, null,
            mapOf(com.nuvio.tv.domain.model.DebridStreamEncode.HEVC to true),
            mapOf(com.nuvio.tv.domain.model.DebridStreamEncode.HEVC to true), null),
        com.nuvio.tv.core.assessment.AssessmentSourceHeadroom.ENOUGH)

    @Test fun presetNeedsEvaluatedResolutionAndRespectsAdvancedVetoes() {
        val fullHd = com.nuvio.tv.domain.model.DebridStreamResolution.P1080
        val ultraHd = com.nuvio.tv.domain.model.DebridStreamResolution.P2160
        val before = CinemaPreferences(enabled = true, language = CinemaLanguage.SUBTITLED,
            fallback = CinemaFallback.ASK, selectionMode = CinemaSelectionMode.ADVANCED, allowRemux = true)
        val full = requireNotNull(CinemaPresetProposal.fromAssessment(1, 3, before, assessmentPlan(fullHd), CinemaQuality.ECONOMY))
        assertEquals(before.copy(quality = CinemaQuality.ECONOMY, limitToFullHd = true, allowRemux = false), full.after)
        val balanced = requireNotNull(CinemaPresetProposal.fromAssessment(1, 3, before, assessmentPlan(ultraHd), CinemaQuality.BALANCED))
        assertEquals(before.copy(quality = CinemaQuality.BALANCED, limitToFullHd = false, allowRemux = false), balanced.after)
        assertNull(CinemaPresetProposal.fromAssessment(1, 3, before, assessmentPlan(null), CinemaQuality.ECONOMY))
        assertNull(CinemaPresetProposal.fromAssessment(1, 3, before, assessmentPlan(fullHd), CinemaQuality.BALANCED))
        assertNull(CinemaPresetProposal.fromAssessment(1, 3, before, assessmentPlan(ultraHd), CinemaQuality.MAXIMUM))
        val veto = com.nuvio.tv.domain.model.DebridStreamPreferences(excludedQualities =
            listOf(com.nuvio.tv.domain.model.DebridStreamQuality.WEB_DL))
        assertNull(CinemaPresetProposal.fromAssessment(1, 3, before, assessmentPlan(ultraHd, veto), CinemaQuality.BALANCED))
    }

    @Test fun remuxReadinessUsesMeasuredStabilityAudioAndFiltersWithoutReleasingMaximumGate() {
        val hd = com.nuvio.tv.domain.model.DebridStreamResolution.P1080
        val uhd = com.nuvio.tv.domain.model.DebridStreamResolution.P2160
        val stable = com.nuvio.tv.core.network.StreamSweepEngine.classifyStability(180.0, 90.0, .10, 4)
        val short = com.nuvio.tv.core.network.StreamSweepEngine.classifyStability(180.0, 90.0, null, 0)
        val variable = com.nuvio.tv.core.network.StreamSweepEngine.classifyStability(180.0, 90.0, .60, 4)
        val audio = mockk<com.nuvio.tv.core.assessment.AudioTransportEvidence>(relaxed = true)
        every { audio.trueHdSupported } returns true
        val plan = assessmentPlan(uhd)
        assertEquals(CinemaRemuxReadiness.NO_ASSESSMENT, cinemaRemuxReadiness(null, stable, audio))
        assertEquals(CinemaRemuxReadiness.RESOLUTION_NOT_PROVEN, cinemaRemuxReadiness(assessmentPlan(hd), stable, audio))
        assertEquals(CinemaRemuxReadiness.NETWORK_UNMEASURED, cinemaRemuxReadiness(plan, short, audio))
        assertEquals(CinemaRemuxReadiness.NETWORK_LIMITED, cinemaRemuxReadiness(plan, variable, audio))
        assertEquals(CinemaRemuxReadiness.AUDIO_NOT_DETECTED, cinemaRemuxReadiness(plan, stable, null))
        assertEquals(CinemaRemuxReadiness.CANDIDATE, cinemaRemuxReadiness(plan, stable, audio))
        val blocked = assessmentPlan(uhd, com.nuvio.tv.domain.model.DebridStreamPreferences(
            excludedQualities = listOf(com.nuvio.tv.domain.model.DebridStreamQuality.BLURAY_REMUX)))
        assertEquals(CinemaRemuxReadiness.FILTER_BLOCKED, cinemaRemuxReadiness(blocked, stable, audio))
        assertNull(CinemaPresetProposal.fromAssessment(1, 3, CinemaPreferences(), plan, CinemaQuality.MAXIMUM))
    }

    @Test fun presetCommitRequiresConsentCurrentOwnerAssessmentAndUnchangedSnapshot() = runTest {
        val stores = mapOf(1 to MemoryStore(), 2 to MemoryStore())
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(any(), "cinema_inteligente") } answers { stores.getValue(firstArg()) }
        val store = CinemaSettingsStore(factory)
        val before = CinemaPreferences(enabled = true, quality = CinemaQuality.MAXIMUM, allowRemux = true,
            language = CinemaLanguage.DUBBED, fallback = CinemaFallback.ASK)
        store.save(1, before)
        val plan = assessmentPlan(com.nuvio.tv.domain.model.DebridStreamResolution.P1080)
        val proposal = requireNotNull(CinemaPresetProposal.fromAssessment(1, 3, before, plan, CinemaQuality.ECONOMY))
        val original = stores.getValue(1).data.value
        assertFalse(store.applyAssessedPreset(proposal, false, { 1 to 3L }, { true }))
        assertFalse(store.applyAssessedPreset(proposal, true, { 2 to 3L }, { true }))
        assertFalse(store.applyAssessedPreset(proposal, true, { 1 to 4L }, { true }))
        assertFalse(store.applyAssessedPreset(proposal, true, { 1 to 3L }, { false }))
        assertEquals(original, stores.getValue(1).data.value)
        assertTrue(store.applyAssessedPreset(proposal, true, { 1 to 3L }, { true }))
        assertFalse(store.applyAssessedPreset(proposal, true, { 1 to 3L }, { true }))
        assertEquals("ECONOMY", stores.getValue(1).data.value[androidx.datastore.preferences.core.stringPreferencesKey("quality")])
        assertEquals("ASK", stores.getValue(1).data.value[androidx.datastore.preferences.core.stringPreferencesKey("fallback")])
        assertEquals("DUBBED", stores.getValue(1).data.value[androidx.datastore.preferences.core.stringPreferencesKey("language")])
        assertEquals("ADVANCED", stores.getValue(1).data.value[androidx.datastore.preferences.core.stringPreferencesKey("selection_mode")])
        assertEquals(emptyPreferences(), stores.getValue(2).data.value)
        assertNull(store.automaticEntryPreferences(1))
    }

    @Test fun presetUndoPreservesLaterLanguageAndRejectsChangedTechnicalValues() = runTest {
        val memory = MemoryStore()
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(1, "cinema_inteligente") } returns memory
        val store = CinemaSettingsStore(factory)
        val before = CinemaPreferences(enabled = true, quality = CinemaQuality.MAXIMUM, allowRemux = true)
        store.save(1, before)
        val plan = assessmentPlan(com.nuvio.tv.domain.model.DebridStreamResolution.P1080)
        val proposal = requireNotNull(CinemaPresetProposal.fromAssessment(1, 3, before, plan, CinemaQuality.ECONOMY))
        assertTrue(store.applyAssessedPreset(proposal, true, { 1 to 3L }, { true }))
        store.rememberLanguage(1, CinemaLanguage.DUBBED)
        assertFalse(store.revertAssessedPreset(proposal, false) { 1 to 3L })
        assertFalse(store.revertAssessedPreset(proposal, true) { 1 to 4L })
        assertTrue(store.revertAssessedPreset(proposal, true) { 1 to 3L })
        assertEquals(before.copy(language = CinemaLanguage.DUBBED), store.preferences(1).first())
        assertFalse(store.revertAssessedPreset(proposal, true) { 1 to 3L })
        store.save(1, proposal.after.copy(allowRemux = true))
        assertFalse(store.revertAssessedPreset(proposal, true) { 1 to 3L })
    }

    @Test fun automaticEntryUsesExistingProfileStoreWithoutChangingPreferences() = runTest {
        val stores = mapOf(1 to MemoryStore(), 2 to MemoryStore())
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(any(), "cinema_inteligente") } answers { stores.getValue(firstArg()) }
        val store = CinemaSettingsStore(factory)
        val config = CinemaPreferences(enabled = true, selectionMode = CinemaSelectionMode.AUTOMATIC,
            quality = CinemaQuality.MAXIMUM, language = CinemaLanguage.SUBTITLED, allowRemux = true)
        store.save(1, config)
        val saved = stores.getValue(1).data.value
        assertNull(store.automaticEntryPreferences(1, homologated = false))
        assertEquals(config, store.automaticEntryPreferences(1))
        assertEquals(config, store.automaticEntryPreferences(1, homologated = true))
        assertNull(store.automaticEntryPreferences(2, homologated = true))
        assertEquals(saved, stores.getValue(1).data.value)
        assertEquals(emptyPreferences(), stores.getValue(2).data.value)
    }
}
