package com.nuvio.tv.core.scout.ask

import org.junit.Assert.*
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class CredentialPairingSessionTest {
    private val owner = AskKeyOwner(1,1L,"fixture",1L)
    private val now=1_000L
    private val nonce=ByteArray(12) { it.toByte() }
    private fun sealed(offer: CredentialPairingOffer, target: String, aadTarget: String = offer.target.id): String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(offer.keyMaterial,"AES"),GCMParameterSpec(128,nonce))
        cipher.updateAAD(credentialPairingAad(offer.sessionId,aadTarget))
        fun hex(bytes:ByteArray)=bytes.joinToString("") { "%02x".format(it) }
        val body = """{"provider":"$target","key":"sk_live_${"a".repeat(64)}"}"""
        return "dp1.${offer.sessionId}.${hex(nonce)}.${hex(cipher.doFinal(body.toByteArray()))}"
    }
    @Test fun seekrAcceptsOnlyConfirmedAndOnce() {
        val s=requireNotNull(CredentialPairingSession.issue(owner,CredentialPairingTarget.SEEKR,now))
        val o=requireNotNull(s.offer(owner,now))
        val reply=sealed(o,"seekr");o.keyMaterial.fill(0)
        assertNull(s.acceptReply(owner,now,false,reply))
        assertEquals("sk_live_"+"a".repeat(64),s.acceptReply(owner,now,true,reply))
        assertNull(s.acceptReply(owner,now,true,reply))
    }
    @Test fun seekrRejectsWrongProviderAndAad() {
        for ((target,aad) in listOf("gemini" to "seekr","seekr" to "gemini")) {
            val s=requireNotNull(CredentialPairingSession.issue(owner,CredentialPairingTarget.SEEKR,now))
            val o=requireNotNull(s.offer(owner,now));val reply=sealed(o,target,aad);o.keyMaterial.fill(0)
            assertNull(s.acceptReply(owner,now,true,reply));assertNull(s.offer(owner,now))
        }
    }
    @Test fun expiredAndChangedOwnerAreRejected() {
        val s=requireNotNull(CredentialPairingSession.issue(owner,CredentialPairingTarget.SEEKR,now))
        assertNull(s.offer(owner,now+CredentialPairingSession.TTL_MS))
        val second=requireNotNull(CredentialPairingSession.issue(owner,CredentialPairingTarget.SEEKR,now))
        assertNull(second.offer(owner.copy(revision=2L),now))
        assertNull(CredentialPairingTarget.forAsk(AskProvider.OTHER))
        assertFalse(CredentialPairingTarget.forAsk(AskProvider.GROQ)==CredentialPairingTarget.SEEKR)
    }
}
