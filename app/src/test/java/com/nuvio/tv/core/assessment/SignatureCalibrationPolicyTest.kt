package com.nuvio.tv.core.assessment

import org.junit.Assert.assertEquals
import org.junit.Test

class SignatureCalibrationPolicyTest {
    private val shield = SignatureCapabilities(true, true, true, 3221225472L, true, 600, true)
    @Test fun shieldWithHeadroom() = assertEquals(SignatureQuality.ULTRA, signatureQuality(shield))
    @Test fun unknownBandwidth() = assertEquals(SignatureQuality.ESSENTIAL, signatureQuality(shield.copy(estimatedMbps = null)))
    @Test fun generic4k() = assertEquals(SignatureQuality.CINEMA, signatureQuality(shield.copy(knownShield = false)))
    @Test fun weakNetwork() = assertEquals(SignatureQuality.ESSENTIAL, signatureQuality(shield.copy(estimatedMbps = 25)))
    @Test fun verySlowNetwork() = assertEquals(SignatureQuality.BASIC, signatureQuality(shield.copy(estimatedMbps = 8)))
    @Test fun hdOnly() = assertEquals(SignatureQuality.ESSENTIAL, signatureQuality(shield.copy(ultraHd = false)))
    @Test fun lowEnd() = assertEquals(SignatureQuality.BASIC, signatureQuality(shield.copy(fullHd = false, ultraHd = false)))
    @Test fun noHevcRemux() = assertEquals(SignatureQuality.CINEMA, signatureQuality(shield.copy(hevc4k = false)))
}
