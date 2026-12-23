package com.nuvio.tv.core.ordemcerta

import com.google.gson.JsonParser
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Test
import com.nuvio.tv.core.ordemcerta.OcVersionedEditionPolicy as P

class OcAuthenticatedEditionPayloadTest {
    private val now = 1800000000000L
    private val key = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private val source = "a".repeat(64)
    private fun fixture(name: String) = checkNotNull(javaClass.getResourceAsStream(
        "/oc401/FIXTURE_" + name + ".json")).use {
        JsonParser.parseString(it.readBytes().decodeToString()).asJsonObject
    }
    private fun pair(): Pair<ByteArray, ByteArray> {
        val body = fixture("SNAPSHOT").apply {
            addProperty("sourceVersion", source)
            addProperty("fixtureOnly", false)
            addProperty("distributionApproved", false)
            for (element in getAsJsonArray("universes")) {
                val universe = element.asJsonObject
                if (!universe["recommendationEvidence"].isJsonNull)
                    universe.addProperty("recommendationEvidence", "approved-editorial-reference")
                for (journey in universe.getAsJsonArray("journeys"))
                    for (row in journey.asJsonObject.getAsJsonArray("entries"))
                        row.asJsonObject.addProperty("releaseStatus", "released")
            }
            val rows = getAsJsonArray("universes")[0].asJsonObject
                .getAsJsonArray("journeys")[0].asJsonObject.getAsJsonArray("entries")
            rows[0].asJsonObject.addProperty("releaseStatus", "editorial-reference")
            rows[1].asJsonObject.addProperty("releaseStatus", "editorial-reference")
            rows[3].asJsonObject.addProperty("releaseStatus", "future")
        }.toString().encodeToByteArray()
        val manifest = fixture("MANIFESTO").apply {
            addProperty("sourceVersion", source)
            addProperty("fixtureOnly", false)
            addProperty("distributionApproved", false)
            addProperty("version", P.digest(body))
            addProperty("sha256", P.digest(body))
            addProperty("byteLength", body.size)
            addProperty("snapshotFile", "SNAPSHOT.json")
            addProperty("attribution", "Test attribution for reviewed bytes")
        }.toString().encodeToByteArray()
        return manifest to body
    }
    private fun head(m: ByteArray, s: ByteArray) = P.Head("oc-family-lab-test", 2,
        P.Status.RELEASE, P.digest(m), P.digest(s), source, "b".repeat(64),
        m.size, s.size, now-1000, now+60000)
    private fun sign(h: P.Head) = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private); update(h.canonical()); sign()
    }
    private fun stage(h: P.Head, m: ByteArray, s: ByteArray, gate: Boolean = true,
        owner: Boolean = true, seen: P.Floor? = null, signature: ByteArray = sign(h)) =
        OcAuthenticatedEditionPayload.stage(gate, owner, key.public, h.canonical(),
            signature, h.channel, now, seen, null, m, s)

    @Test fun signedPrivateEditionStagesActualEditorial() {
        val (m,s) = pair()
        val h = head(m,s)
        val result = requireNotNull(stage(h,m,s))
        assertEquals(P.floor(h), result.floor)
        assertEquals(h.expires, result.expiresAt)
    }
    @Test fun noStageWithoutAuthorizationOrExactSignature() {
        val (m,s) = pair()
        val h = head(m,s)
        assertNull(stage(h,m,s,gate=false))
        assertNull(stage(h,m,s,owner=false))
        assertNull(stage(h,m,s,signature=ByteArray(64)))
        assertNull(stage(h,m,s,seen=P.floor(h.copy(seq=3))))
    }
    @Test fun signedHeadDoesNotExcuseWrongSourceOrMalformedPayload() {
        val (m,s) = pair()
        val h = head(m,s)
        assertNull(stage(h.copy(source="c".repeat(64)),m,s))
        assertNull(stage(h,m,s+byteArrayOf(10)))
        val bad = "not a manifest".encodeToByteArray()
        assertNull(stage(head(bad,s),bad,s))
        assertNull(stage(h.copy(status=P.Status.WITHDRAW),m,s))
    }
}
