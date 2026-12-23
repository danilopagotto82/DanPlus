package com.nuvio.tv.core.assessment

import com.nuvio.tv.core.formatcheck.ClipResult
import com.nuvio.tv.core.formatcheck.FormatSettingNote
import com.nuvio.tv.core.formatcheck.FormatCheckSession
import com.nuvio.tv.core.formatcheck.FormatVerdict
import com.nuvio.tv.core.formatcheck.SavedFormatCheck
import com.nuvio.tv.core.network.StreamSweepEngine
import com.nuvio.tv.ui.screens.player.AudioCapabilityReport.DirectSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CiAuraContractsTest {
    @Test
    fun fastBaselineWithZeroStabilityPassesSeparatesSpeedFromStability() {
        val result = StreamSweepEngine.classifyStability(
            baselineMbps = 542.29,
            targetMbps = 137.125,
            stabilityCoV = null,
            stabilityPassCount = 0
        )
        assertTrue(result.speedSufficient)
        assertFalse(result.stabilityMeasured)
        assertEquals(StreamSweepEngine.StabilityStatus.SPEED_SUFFICIENT_STABILITY_UNMEASURED, result.status)
        assertEquals(0, result.passCount)
        assertNull(result.stabilityCoV)
    }

    @Test
    fun stabilityMeasuredRequiresAtLeastTwoPasses() {
        val singlePass = StreamSweepEngine.classifyStability(
            baselineMbps = 200.0,
            targetMbps = 100.0,
            stabilityCoV = 0.08,
            stabilityPassCount = 1
        )
        assertFalse(singlePass.stabilityMeasured)
        assertEquals(StreamSweepEngine.StabilityStatus.SPEED_SUFFICIENT_STABILITY_UNMEASURED, singlePass.status)

        val stable = StreamSweepEngine.classifyStability(
            baselineMbps = 200.0,
            targetMbps = 100.0,
            stabilityCoV = 0.12,
            stabilityPassCount = 2
        )
        assertTrue(stable.stabilityMeasured)
        assertEquals(StreamSweepEngine.StabilityStatus.MEASURED_STABLE, stable.status)

        val variable = StreamSweepEngine.classifyStability(
            baselineMbps = 200.0,
            targetMbps = 100.0,
            stabilityCoV = 0.38,
            stabilityPassCount = 3
        )
        assertTrue(variable.stabilityMeasured)
        assertEquals(StreamSweepEngine.StabilityStatus.MEASURED_VARIABLE, variable.status)
    }

    @Test
    fun bytesFirstBinaryCapacityRespectsOverheadAndLowMemory() {
        val estMbps = AssessmentBufferRecommendation.estimatedTotalMbps(109.7, AssessmentBitrateScope.VIDEO_TRACK)!!
        assertEquals(137.125, estMbps, 0.0001)

        val usable500MiB = AssessmentBufferRules.usableBufferBytes(500, overheadBytes = 0L)
        assertEquals(524_288_000L, usable500MiB)
        assertEquals(30, AssessmentBufferRules.capacitySecondsBinary(usable500MiB, estMbps))
        assertEquals(29, AssessmentBufferRules.capacitySeconds(500, estMbps))

        val underPressure = AssessmentBufferRules.usableBufferBytes(200, overheadBytes = 64L * 1024 * 1024)
        assertEquals(136L * 1024 * 1024, underPressure)
        assertEquals(8, AssessmentBufferRules.capacitySecondsBinary(underPressure, estMbps))
        assertEquals(10, AssessmentBufferRules.recommendedMaxBufferSeconds(8))
        assertNull(AssessmentBufferRules.capacitySecondsBinary(0L, estMbps))
    }

    @Test
    fun conservativeProfileFallbackNeverFabricatesStabilityRecommendation() {
        val profiles = listOf(
            IntentProfileOption(ProfileKind.BALANCED, "Balanced", "", 3000, 5000, 20000),
            IntentProfileOption(ProfileKind.STALL_RESISTANT, "Resistant", "", 5000, 8000, 29000)
        )
        assertNull(
            AssessmentBufferRecommendation.chooseWithStabilityFallback(
                stability = null,
                stabilityPassCount = 0,
                measuredMbps = 542.29,
                bitrateMbps = 109.7,
                bitrateScope = AssessmentBitrateScope.VIDEO_TRACK,
                profiles = profiles
            )
        )
        assertEquals(
            ProfileKind.BALANCED,
            AssessmentBufferRecommendation.chooseWithStabilityFallback(
                stability = 0.10,
                stabilityPassCount = 2,
                measuredMbps = 542.29,
                bitrateMbps = 109.7,
                bitrateScope = AssessmentBitrateScope.VIDEO_TRACK,
                profiles = profiles
            )
        )
    }

    @Test
    fun audioTransportEvidenceNeverInfersNativeAtmosWithoutExplicitConfirmation() {
        val direct = DirectSupport(ac3 = true, eac3 = true, trueHd = true, dts = true, dtsHd = true)
        val unconfirmed = AssessmentAudioInstallation(
            routeFingerprint = "hdmi-avr-01",
            topology = AssessmentAudioTopology.RECEIVER,
            connection = AssessmentAudioConnection.DIRECT_HDMI,
            atmosDdPlus = AssessmentSupportAnswer.UNKNOWN,
            atmosTrueHd = AssessmentSupportAnswer.UNKNOWN,
            model = "Denon AVR-S510BT"
        )
        val evidence = unconfirmed.audioTransportEvidence(direct)
        assertTrue(evidence.eac3Supported)
        assertTrue(evidence.trueHdSupported)
        assertFalse(evidence.nativeAtmosConfirmed)
        assertEquals(AssessmentEvidenceProvenance.DETECTED_DEVICE, evidence.provenance)

        val confirmed = unconfirmed.copy(
            atmosDdPlus = AssessmentSupportAnswer.YES,
            atmosTrueHd = AssessmentSupportAnswer.YES
        )
        val confirmedEvidence = confirmed.audioTransportEvidence(direct)
        assertTrue(confirmedEvidence.nativeAtmosConfirmed)
        assertEquals(AssessmentEvidenceProvenance.USER_CONFIRMED, confirmedEvidence.provenance)
    }

    @Test
    fun deepAssessmentHandoffIsOneShotAndCancellable() {
        FormatCheckSession.cancelDeepAssessmentHandoff()
        assertFalse(FormatCheckSession.deepReturnPending.value)
        assertNull(FormatCheckSession.consumeDeepCompletedEvidence())

        FormatCheckSession.requestOpenForDeepAssessment()
        assertTrue(FormatCheckSession.deepReturnPending.value)
        val required = setOf("hevc_4k", "dts_51")

        // Partial result (missing dts_51) must not complete handoff
        val partial = SavedFormatCheck(
            atMs = 1_700_000_000_000L,
            withTvAnswers = true,
            audioRouteKey = "type:hdmi",
            results = listOf(ClipResult("hevc_4k", FormatVerdict.CONFIRMED)),
            assessmentFingerprint = "fp-01"
        )
        assertFalse(FormatCheckSession.completeDeepAssessment(partial, required))
        assertTrue(FormatCheckSession.deepReturnPending.value)
        assertNull(FormatCheckSession.consumeDeepCompletedEvidence())

        // Incompatible format properly evaluated (FAILED) counts as evaluated, not NOT_TESTED
        val saved = SavedFormatCheck(
            atMs = 1_700_000_000_001L,
            withTvAnswers = true,
            audioRouteKey = "type:hdmi",
            results = listOf(
                ClipResult("hevc_4k", FormatVerdict.CONFIRMED),
                ClipResult("dts_51", FormatVerdict.FAILED)
            ),
            assessmentFingerprint = "fp-01"
        )
        assertTrue(FormatCheckSession.isCompleteFor(saved, "fp-01", "type:hdmi", required))
        assertFalse(FormatCheckSession.isCompleteFor(saved, "fp-stale", "type:hdmi", required))
        assertFalse(FormatCheckSession.isCompleteFor(saved, "fp-01", "type:optical", required))
        assertTrue(FormatCheckSession.completeDeepAssessment(saved, required))
        assertFalse(FormatCheckSession.deepReturnPending.value)
        assertEquals(saved, FormatCheckSession.consumeDeepCompletedEvidence())
        assertNull(FormatCheckSession.consumeDeepCompletedEvidence())
        assertFalse(FormatCheckSession.completeDeepAssessment(saved, required))
    }

    @Test
    fun binaryCapacityRejectsInvalidBitrateAndSeparatesUserConfirmedAtmosFromVerifiedPlayback() {
        assertNull(AssessmentBufferRules.capacitySecondsBinary(500L * 1024 * 1024, null))
        assertNull(AssessmentBufferRules.capacitySecondsBinary(500L * 1024 * 1024, 0.0))
        assertNull(AssessmentBufferRules.capacitySecondsBinary(500L * 1024 * 1024, -12.0))
        assertNull(AssessmentBufferRules.capacitySecondsBinary(500L * 1024 * 1024, Double.NaN))
        assertNull(AssessmentBufferRules.capacitySecondsBinary(500L * 1024 * 1024, Double.POSITIVE_INFINITY))

        // Zero and one qualifying passes never produce a stability-derived recommendation
        val profiles = listOf(
            IntentProfileOption(ProfileKind.BALANCED, "Balanced", "", 3000, 5000, 20000),
            IntentProfileOption(ProfileKind.STALL_RESISTANT, "Resistant", "", 5000, 8000, 29000)
        )
        assertNull(
            AssessmentBufferRecommendation.chooseWithStabilityFallback(
                0.08, 0, 542.29, 109.7, AssessmentBitrateScope.VIDEO_TRACK, profiles
            )
        )
        assertNull(
            AssessmentBufferRecommendation.chooseWithStabilityFallback(
                0.08, 1, 542.29, 109.7, AssessmentBitrateScope.VIDEO_TRACK, profiles
            )
        )

        // Verified clip playback on E-AC3 never upgrades user-confirmed Atmos to VERIFIED_PLAYBACK
        val direct = DirectSupport(ac3 = true, eac3 = true, trueHd = true, dts = true, dtsHd = true)
        val receiverWithAtmos = AssessmentAudioInstallation(
            routeFingerprint = "hdmi-avr-01",
            topology = AssessmentAudioTopology.RECEIVER,
            connection = AssessmentAudioConnection.EARC,
            atmosDdPlus = AssessmentSupportAnswer.YES,
            atmosTrueHd = AssessmentSupportAnswer.YES
        )
        val userOnly = receiverWithAtmos.audioTransportEvidence(direct, verifiedPlayback = null)
        assertTrue(userOnly.nativeAtmosConfirmed)
        assertEquals(AssessmentEvidenceProvenance.USER_CONFIRMED, userOnly.provenance)
        assertEquals(AssessmentEvidenceProvenance.USER_CONFIRMED, userOnly.atmosProvenance)
        assertFalse(userOnly.verifiedPlaybackEac3)

        val saved = SavedFormatCheck(
            atMs = 1_700_000_000_002L,
            withTvAnswers = true,
            audioRouteKey = "type:hdmi",
            results = listOf(
                ClipResult("fc47", FormatVerdict.CONFIRMED, passthrough = true),
                ClipResult("fc43", FormatVerdict.FAILED, passthrough = true),
                ClipResult("fc45", FormatVerdict.PLAYED, passthrough = true, settingNotes = listOf(FormatSettingNote.FORCE_AC3))
            ),
            assessmentFingerprint = "fp-01"
        )
        val verifiedClips = AssessmentDeepEvidence.verifiedAudioPlayback(saved)
        assertTrue(verifiedClips.eac3)
        assertFalse(verifiedClips.trueHd)
        assertFalse(verifiedClips.dts)

        val mixed = receiverWithAtmos.audioTransportEvidence(direct, verifiedPlayback = verifiedClips)
        assertEquals(AssessmentEvidenceProvenance.VERIFIED_PLAYBACK, mixed.provenance)
        assertTrue(mixed.verifiedPlaybackEac3)
        assertFalse(mixed.verifiedPlaybackTrueHd)
        assertTrue(mixed.nativeAtmosConfirmed)
        assertEquals(AssessmentEvidenceProvenance.USER_CONFIRMED, mixed.atmosProvenance)
    }

    @Test
    fun partialDeepAssessmentWithNotTestedClipIsRejectedByIsCompleteFor() {
        val partial = SavedFormatCheck(
            atMs = 1_700_000_000_003L,
            withTvAnswers = true,
            audioRouteKey = "type:hdmi",
            results = listOf(
                ClipResult("fc22", FormatVerdict.CONFIRMED),
                ClipResult("fc23", FormatVerdict.NOT_TESTED)
            ),
            assessmentFingerprint = "fp-01"
        )
        assertFalse(FormatCheckSession.isCompleteFor(partial, "fp-01", "type:hdmi", setOf("fc22", "fc23")))
        assertFalse(FormatCheckSession.isCompleteFor(partial.copy(withTvAnswers = false), "fp-01", "type:hdmi", setOf("fc22")))
    }
}
