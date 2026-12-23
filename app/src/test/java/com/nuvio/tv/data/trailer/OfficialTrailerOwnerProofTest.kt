package com.nuvio.tv.data.trailer

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalEncodingApi::class)
class OfficialTrailerOwnerProofTest {
    private fun challenge(lock: TrailerDeviceLock, installation: String = "install-a", revision: Long = 20,
        generation: Long = 21) = TrailerOwnerChallenge(installation, 1, revision, generation, "nonce", 100, lock)

    @Test fun deviceResultCannotReplaceOwnerSignatureAndAnAttemptIsSingleUse() {
        val proof = challenge(TrailerDeviceLock.REQUIRED)
        assertFalse(proof.accept(50, true, true, false))
        assertFalse(proof.accept(50, true, false, true))
        assertFalse(proof.accept(50, false, true, true))
        assertFalse(proof.accept(100, true, true, true))
        assertTrue(proof.accept(99, true, true, true))
        assertFalse(proof.accept(99, true, true, true))
    }

    @Test fun signedReplyBindsInstallRevisionAndGenerationWithoutDeviceLock() {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val request = challenge(TrailerDeviceLock.UNAVAILABLE)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private)
            update(request.request.encodeToByteArray())
            Base64.UrlSafe.encode(sign()).trimEnd('=')
        }
        val valid = OfficialTrailerOwnerProof.verify(keys.public, request.request, signature)
        assertTrue(valid)
        assertTrue(request.accept(90, true, false, valid))
        for (other in listOf(challenge(TrailerDeviceLock.UNAVAILABLE, installation = "install-b"),
            challenge(TrailerDeviceLock.UNAVAILABLE, revision = 22), challenge(TrailerDeviceLock.UNAVAILABLE, generation = 22),
            challenge(TrailerDeviceLock.REQUIRED))) {
            assertFalse(OfficialTrailerOwnerProof.verify(keys.public, other.request, signature))
        }
    }
    @Test fun persistedUseRequiresSameApprovedOwnerAndLockMode() {
        val owner = "a".repeat(64)
        val grant = TrailerLocalGrant(owner, TrailerDeviceLock.REQUIRED)
        assertTrue(grant.matches(owner, TrailerDeviceLock.REQUIRED))
        assertFalse(grant.matches(null, TrailerDeviceLock.REQUIRED))
        assertFalse(grant.matches("b".repeat(64), TrailerDeviceLock.REQUIRED))
        assertFalse(grant.matches(owner, TrailerDeviceLock.UNAVAILABLE))
        assertFalse(TrailerLocalGrant("", TrailerDeviceLock.UNAVAILABLE)
            .matches("", TrailerDeviceLock.UNAVAILABLE))
    }

    @Test fun quickSetupAcceptsOnlyTheExistingCredentialShape() {
        val key = "K".repeat(39)
        val channel = "UC" + "A".repeat(22)
        val other = "UC" + "B".repeat(22)
        val setup = checkNotNull(TrailerOwnerSetup.parse("proof_1|$key|$channel,$other"))
        assertEquals("proof_1", setup.proof)
        assertEquals(key, setup.key)
        assertEquals(setOf(channel, other), officialTrailerChannels(setup.channels))
        assertNull(checkNotNull(TrailerOwnerSetup.parse("proof_1")).key)
        for (invalid in listOf("", "bad proof", "proof|$key", "proof||$channel",
            "proof|$key|$channel,$channel", "proof|$key|$channel|extra",
            "proof|short|$channel", "proof|$key|invalid", "A".repeat(1420))) {
            assertNull(TrailerOwnerSetup.parse(invalid))
        }
        assertEquals(emptySet<String>(), officialTrailerChannels(""))
        assertNotNull(TrailerOwnerSetup.parse("proof|$key|"))
        val fifty = (1..50).joinToString(",") { "UC" + it.toString().padStart(22, '0') }
        assertNotNull(TrailerOwnerSetup.parse("proof|$key|$fifty"))
        assertNull(TrailerOwnerSetup.parse("proof|$key|$fifty,$channel"))
    }

}
