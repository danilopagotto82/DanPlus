package com.nuvio.tv.core.ordemcerta

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import com.nuvio.tv.core.ordemcerta.OcVersionedEditionPolicy as P

class OcVersionedEditionPolicyTest {
    private val now = 1800000000000L
    private val key = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private val m = "synthetic manifest".toByteArray()
    private val s = "synthetic snapshot".toByteArray()
    private val h = P.Head("oc-family-lab-test", 1L, P.Status.RELEASE,
        P.digest(m), P.digest(s), "a".repeat(64), "b".repeat(64),
        m.size, s.size, now-1000, now+60000)
    private fun signed(head: P.Head) = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private); update(head.canonical()); sign()
    }
    private fun eval(head: P.Head, seen: P.Floor? = null, installed: P.Floor? = null,
        gate: Boolean = true, owner: Boolean = true, signature: ByteArray = signed(head)) =
        P.evaluate(gate, owner, key.public, head, signature, h.channel, now, 4096, 100000, seen, installed)

    @Test fun canonicalMatchesContractAndHexIsPortable() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", P.digest("abc".toByteArray()))
        val expected = listOf("OC-EDITION-V1", h.channel, "1", "RELEASE", h.manifest, h.snapshot,
            h.source, h.approval, m.size.toString(), s.size.toString(),
            h.issued.toString(), h.expires.toString(), "").joinToString("\n").toByteArray(Charsets.US_ASCII)
        assertArrayEquals(expected, h.canonical())
        assertEquals(P.Decision.STAGE, eval(h))
        assertTrue(P.payloadMatches(h, m, s))
    }

    @Test fun gateOwnerAndSignatureAreIndependent() {
        assertEquals(P.Decision.BLOCKED, eval(h, gate = false))
        assertEquals(P.Decision.NO_AUTH, eval(h, owner = false))
        assertEquals(P.Decision.REJECT, eval(h.copy(seq = 2), signature = signed(h)))
        assertEquals(P.Decision.REJECT, eval(h.copy(expires = now)))
        assertFalse(P.payloadMatches(h, m, s.clone().also { it[0] = 0 }))
    }

    @Test fun stagedHeadCannotRollbackOrReviveWithdrawal() {
        val two = h.copy(seq = 2)
        val withdrawn = h.copy(seq = 3, status = P.Status.WITHDRAW)
        assertEquals(P.Decision.STAGE, eval(two, P.floor(two), P.floor(h)))
        assertEquals(P.Decision.REJECT, eval(h, P.floor(two), P.floor(h)))
        assertEquals(P.Decision.WITHDRAW, eval(withdrawn, P.floor(two), P.floor(h)))
        assertEquals(P.Decision.REJECT, eval(two, P.floor(withdrawn)))
        assertEquals(P.Decision.RENEW, eval(h.copy(expires = now+70000), P.floor(h), P.floor(h)))
        assertEquals(P.Decision.REJECT, eval(h.copy(approval = "c".repeat(64)), P.floor(h), P.floor(h)))
    }

    @Test fun canonicalDecoderRoundTripsBothStatusesWithoutAuthorizing() {
        for (head in listOf(h, h.copy(seq = 2, status = P.Status.WITHDRAW))) {
            val parsed = P.parseCanonical(head.canonical())
            assertEquals(head, parsed)
            assertEquals(P.Decision.BLOCKED, eval(requireNotNull(parsed), gate = false))
            assertEquals(P.Decision.REJECT, eval(parsed, signature = ByteArray(64)))
        }
    }

    @Test fun canonicalDecoderRejectsAmbiguousAndExtraFields() {
        val good = h.canonical().toString(Charsets.US_ASCII)
        val invalid = listOf(
            good.dropLast(1), good + "\n", good.replace("\n", "\r\n"),
            good.replace("OC-EDITION-V1", "OC-EDITION-V2"),
            good.replace("\n1\n", "\n01\n"), good.replace("\n1\n", "\n+1\n"),
            good.replace("\n1\n", "\n9223372036854775808\n"),
            good.replace("\nRELEASE\n", "\nrelease\n"),
            good.replace(h.manifest, h.manifest.uppercase()),
            good.replace(h.channel, "bad channel"), good.replace(h.channel, "bad\u0000channel"),
            good.replace(h.channel, "canal\u00e9"), good + "x".repeat(512)
        )
        for (value in invalid) assertNull(P.parseCanonical(value.toByteArray(Charsets.UTF_8)))
    }

    @Test fun canonicalDecoderRejectsInvalidByteSizesAndNonAscii() {
        val good = h.canonical().toString(Charsets.US_ASCII).split('\n').toMutableList()
        for (bad in listOf("0", "-1", "001", "2147483648")) {
            val fields = good.toMutableList().apply { this[8] = bad }
            assertNull(P.parseCanonical(fields.joinToString("\n").toByteArray()))
        }
        val bytes = h.canonical().clone().also { it[0] = 0xff.toByte() }
        assertNull(P.parseCanonical(bytes))
    }

    @Test fun malformedAndInconsistentFloorsFailClosed() {
        val corrupt = P.Floor(0, "bad", P.Status.RELEASE)
        assertEquals(P.Decision.REJECT, eval(h, corrupt))
        assertEquals(P.Decision.REJECT, eval(h.copy(seq = 3), P.floor(h), P.floor(h.copy(seq = 2))))
        assertEquals(P.Decision.REJECT, eval(h.copy(seq = 3), P.floor(h), P.floor(h.copy(approval = "c".repeat(64)))))
    }
}
