package com.nuvio.tv.core.assessment

import org.junit.Assert.assertEquals
import org.junit.Test

class SignatureCalibrationPolicyTest {
    private val shield = SignatureCapabilities(true, true, true, 3221225472L, true, 600, true)
    @Test fun shieldWithHeadroom() = assertEquals(SignatureQuality.ULTRA, signatureQuality(shield))
    @Test fun shieldAt104MbpsGetsUltra() = assertEquals(SignatureQuality.ULTRA, signatureQuality(shield.copy(estimatedMbps = 104)))
    @Test fun unknownBandwidthOnShieldGetsUltra() = assertEquals(SignatureQuality.ULTRA, signatureQuality(shield.copy(estimatedMbps = null)))
    @Test fun unknownBandwidthOnGeneric4kGetsCinema() = assertEquals(SignatureQuality.CINEMA, signatureQuality(shield.copy(knownShield = false, estimatedMbps = null)))
    @Test fun generic4kWithHighBandwidthGetsUltra() = assertEquals(SignatureQuality.ULTRA, signatureQuality(shield.copy(knownShield = false, estimatedMbps = 200)))
    @Test fun generic4kWithModerateBandwidthGetsCinema() = assertEquals(SignatureQuality.CINEMA, signatureQuality(shield.copy(knownShield = false, estimatedMbps = 100)))
    @Test fun weakNetwork() = assertEquals(SignatureQuality.ESSENTIAL, signatureQuality(shield.copy(estimatedMbps = 25)))
    @Test fun verySlowNetwork() = assertEquals(SignatureQuality.BASIC, signatureQuality(shield.copy(estimatedMbps = 8)))
    @Test fun hdOnly() = assertEquals(SignatureQuality.ESSENTIAL, signatureQuality(shield.copy(ultraHd = false)))
    @Test fun lowEnd() = assertEquals(SignatureQuality.BASIC, signatureQuality(shield.copy(fullHd = false, ultraHd = false)))
    @Test fun noHevcRemux() = assertEquals(SignatureQuality.CINEMA, signatureQuality(shield.copy(hevc4k = false)))
}
