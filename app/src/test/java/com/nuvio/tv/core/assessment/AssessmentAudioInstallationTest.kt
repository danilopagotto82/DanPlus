package com.nuvio.tv.core.assessment

import com.nuvio.tv.ui.screens.player.AudioCapabilityReport.DirectSupport
import org.junit.Assert.*
import org.junit.Test

class AssessmentAudioInstallationTest {
    private val all = DirectSupport(true, true, true, true, true)
    private val external = AssessmentAudioInstallation("route-a", AssessmentAudioTopology.RECEIVER,
        AssessmentAudioConnection.EARC, AssessmentSupportAnswer.YES, AssessmentSupportAnswer.YES,
        AssessmentSupportAnswer.YES, AssessmentSupportAnswer.YES)
    @Test fun routeChangeRequiresNewConfirmation() {
        assertEquals(external, external.forRoute("route-a"))
        assertEquals(AssessmentAudioTopology.UNKNOWN, external.forRoute("route-b").topology)
        assertEquals(AssessmentAudioTopology.UNKNOWN, external.forRoute(null).topology)
    }
    @Test fun opticalAndArcDoNotPromoteLosslessFormats() {
        val optical = external.copy(connection = AssessmentAudioConnection.OPTICAL).restrictDirectSupport(all)!!
        assertTrue(optical.ac3)
        assertFalse(optical.eac3)
        assertFalse(optical.trueHd)
        assertFalse(optical.dtsHd)
        val arc = external.copy(connection = AssessmentAudioConnection.ARC).restrictDirectSupport(all)!!
        assertTrue(arc.eac3)
        assertFalse(arc.trueHd)
        assertFalse(arc.dtsHd)
    }
    @Test fun userAnswersCannotPromoteAbsentEvidence() {
        val none = DirectSupport(false, false, false, false, false)
        assertEquals(none, external.restrictDirectSupport(none))
        assertFalse(external.mayPromoteGenericAtmos(none))
        assertNull(external.restrictDirectSupport(null))
        assertFalse(external.copy(dts = AssessmentSupportAnswer.NO).restrictDirectSupport(all)!!.dts)
        assertTrue(external.mayPromoteGenericAtmos(all))
        assertFalse(external.copy(atmosTrueHd = AssessmentSupportAnswer.UNKNOWN).mayPromoteGenericAtmos(all))
        assertFalse(external.copy(connection = AssessmentAudioConnection.ARC).mayPromoteGenericAtmos(all))
    }
    @Test fun unknownChainCannotPromoteLosslessAndTvCannotPromoteDtsHd() {
        assertNull(AssessmentAudioInstallation().restrictDirectSupport(all))
        val tv = AssessmentAudioInstallation("route-a", AssessmentAudioTopology.TV).restrictDirectSupport(all)!!
        assertFalse(tv.trueHd)
        assertFalse(tv.dtsHd)
        val unknownConnection = external.copy(connection = AssessmentAudioConnection.UNKNOWN).restrictDirectSupport(all)!!
        assertFalse(unknownConnection.trueHd)
        assertFalse(unknownConnection.dtsHd)
    }
    @Test fun serializedInstallationRoundTrip() {
        val named = external.copy(model = "Example receiver")
        assertEquals(named, AssessmentAudioInstallation.decode(named.encode()))
    }
}
