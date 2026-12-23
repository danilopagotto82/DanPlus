package com.nuvio.tv.core.player

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class CinemaNexusV2Test {
    private val scope = NexusCinemaScope(
        4, 12, NexusCinemaProfile.REMUX,
        NexusG2Identity("authority", "realm", "shield", "instance", "a".repeat(64), 1),
        "tt123:2:3", NexusCinemaMedia.Series(2, 3), NexusCinemaLanguage.SUBTITLED
    )
    private val reference = "cinema-v2:" + "b".repeat(64)
    private val signer = NexusG2Signer { _, _ -> ByteArray(64) }

    @Test fun exactCompactBytesAndProofVector() {
        val request = NexusCinemaWire.request(scope, NexusCinemaOperation.QUEUE, null, 1000, "A".repeat(43), "A".repeat(22))
        assertEquals("""["smart-source-g2/request/1","authority","realm","shield","instance","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",1,"POST","/g2/cinema/v2/queue","25de96dd70e279b4ee71256e27c10918f760f487d1f19f72ff5c17b519ce87f1","remux","cinema-v2",1000,"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","AAAAAAAAAAAAAAAAAAAAAA"]""", request.canonicalRequest.decodeToString())
        val envelope = json(request.envelope(ByteArray(64)))
        assertEquals(setOf("body", "proof", "signature"), envelope.keys)
        assertEquals("eyJzY2hlbWFWZXJzaW9uIjoyLCJwcm9maWxlSWQiOiJyZW11eCIsImNvbnRlbnRLZXkiOiJ0dDEyMzoyOjMiLCJtZWRpYVR5cGUiOiJzZXJpZXMiLCJsYW5ndWFnZSI6InN1YnRpdGxlZCIsInJlcXVlc3RJZCI6IkFBQUFBQUFBQUFBQUFBQUFBQUFBQUEiLCJzZWFzb24iOjIsImVwaXNvZGUiOjN9", envelope.text("body"))
        val proof = envelope["proof"] as JsonObject
        assertEquals("A".repeat(22), proof.text("requestId"))
        assertEquals("A".repeat(86), envelope.text("signature"))
    }

    @Test fun productionOffAndAskNeverCallTransportOrSigner() = runTest {
        var current = scope
        val forbiddenSigner = NexusG2Signer { _, _ -> throw AssertionError("signer called") }
        val forbiddenTransport = NexusCinemaV2Transport { _, _ -> throw AssertionError("transport called") }
        val off = CinemaNexusV2({ current }, { _, _ -> true }, forbiddenSigner, forbiddenTransport)
        assertEquals(NexusCinemaStop.OFF, stop(off.queue(current)))
        current = scope.copy(language = NexusCinemaLanguage.ASK)
        val lab = CinemaNexusV2({ current }, { _, _ -> true }, forbiddenSigner, forbiddenTransport, enabled = true)
        assertEquals(NexusCinemaStop.LANGUAGE_CHOICE, stop(lab.queue(current)))
    }

    @Test fun scopeAndSeparateGrantsAreRequiredBeforeRevalidation() = runTest {
        var current = scope
        var resolveGranted = false
        var calls = 0
        val lab = CinemaNexusV2({ current }, { _, operation ->
            operation == NexusCinemaOperation.QUEUE || resolveGranted
        }, signer, NexusCinemaV2Transport { operation, _ ->
            calls++
            assertEquals(NexusCinemaOperation.QUEUE, operation)
            planResponse()
        }, now = { 1000 }, enabled = true)
        val ref = accepted(lab.queue(scope)).fallbackOrder.single()
        assertEquals(NexusCinemaStop.ACTION_NOT_GRANTED, stop(lab.revalidate(scope, ref)))
        resolveGranted = true
        for (changed in listOf(
            scope.copy(familyProfileId = 9),
            scope.copy(profileSelectionRevision = 13),
            scope.copy(sourceProfile = NexusCinemaProfile.KIDS),
            scope.copy(identity = scope.identity.copy(authorityId = "other")),
            scope.copy(identity = scope.identity.copy(realm = "other")),
            scope.copy(identity = scope.identity.copy(fingerprint = "c".repeat(64))),
            scope.copy(identity = scope.identity.copy(deviceId = "fire")),
            scope.copy(identity = scope.identity.copy(instance = "new_instance")),
            scope.copy(identity = scope.identity.copy(keyVersion = 2)),
            scope.copy(media = NexusCinemaMedia.Series(2, 4)),
            scope.copy(language = NexusCinemaLanguage.DUBBED)
        )) {
            current = changed
            assertEquals(NexusCinemaStop.SCOPE_CHANGED, stop(lab.revalidate(changed, ref)))
        }
        current = scope
        val restarted = CinemaNexusV2({ current }, { _, _ -> true }, signer, null, now = { 1000 }, enabled = true)
        assertEquals(NexusCinemaStop.SCOPE_CHANGED, stop(restarted.revalidate(scope, ref)))
        assertEquals(1, calls)
    }

    @Test fun expiresThenRefreshesOnceAndNeverRefreshesA403() = runTest {
        var time = 1000L
        var denied = false
        val proofs = mutableListOf<JsonObject>()
        val client = CinemaNexusV2({ scope }, { _, _ -> true }, signer, NexusCinemaV2Transport { operation, envelope ->
            proofs += json(envelope)["proof"] as JsonObject
            when (operation) {
                NexusCinemaOperation.QUEUE -> planResponse(time + 50)
                NexusCinemaOperation.RESOLVE -> if (denied) {
                    NexusCinemaHttpResponse(403, """{"status":"hold","reason":"selection_hold"}""")
                } else {
                    NexusCinemaHttpResponse(
                        200, """{"schemaVersion":2,"status":"reference_revalidated","sourceOpaqueId":"$reference",
                            "expiresAt":${time + 20},"metadataOnly":true,"labOnly":true,"releaseEligible":false}"""
                    )
                }
            }
        }, now = { time }, enabled = true)
        val ref = accepted(client.queue(scope)).fallbackOrder.single()
        time += 51
        assertEquals(NexusCinemaStop.EXPIRED, stop(client.revalidate(scope, ref)))
        val validated = accepted(client.revalidateOrRefreshOnce(scope, ref, allowFreshQueue = true))
        assertEquals(reference, validated.reference.opaqueId)
        assertEquals(time + 20, validated.expiresAt)
        assertEquals(NexusCinemaStop.EXPIRED, stop(client.revalidateOrRefreshOnce(scope, ref, allowFreshQueue = true)))
        denied = true
        assertEquals(NexusCinemaStop.REFERENCE_HOLD, stop(client.revalidateOrRefreshOnce(scope, validated.reference, true)))
        assertEquals(listOf("cinema-v2", "cinema-v2", "cinema-v2-resolve", "cinema-v2-resolve"), proofs.map { it.text("action") })
        for (field in listOf("nonce", "requestId")) {
            assertEquals(proofs.size, proofs.map { it.text(field) }.toSet().size)
        }
    }

    @Test fun orderedMappingUsesOnlyCurrentLocalCandidatesAndStopsOnDenial() = runTest {
        val second = "cinema-v2:" + "c".repeat(64)
        val (profile, media) = NexusCinemaWire.scopes(scope)
        val variant = """{"sourceOpaqueId":"$second","profileScope":"$profile","mediaScope":"$media","expiresAt":1050,"evidenceStatus":"lab_verified_metadata"}"""
        val plan = planResponse().json.replace(""""fallbackVariants":[]""", """"fallbackVariants":[$variant]""")
            .replace("""["$reference"]""", """["$reference","$second"]""")
        var calls = 0
        var denied = false
        var active = scope
        var echoed = media
        val client = CinemaNexusV2({ active }, { _,_ -> true }, signer, NexusCinemaV2Transport { op, _ ->
            if (op == NexusCinemaOperation.QUEUE) {
                calls = 0
                NexusCinemaHttpResponse(200, plan)
            } else {
                val id = if (++calls == 1) reference else second
                if (denied) NexusCinemaHttpResponse(403, "{}")
                else NexusCinemaHttpResponse(200, """{"schemaVersion":2,"labOnly":true,"releaseEligible":false,
                    "metadataOnly":true,"sourceOpaqueId":"$id","status":"reference_revalidated",
                    "mediaScope":"$echoed","expiresAt":1040}""")
            }
        }, now = { 1000L }, enabled = true)
        val mapping = NexusCinemaSourceMapping<String> { it.reference.opaqueId }
        assertEquals(second, accepted(client.selectMapped(scope, mapping) { listOf(second) }))
        assertEquals(2, calls)
        assertEquals(NexusCinemaStop.MANUAL_REQUIRED, stop(client.selectMapped(scope, mapping) { emptyList() }))
        denied = true
        assertEquals(NexusCinemaStop.AUTHORIZATION_HOLD, stop(client.selectMapped(scope, mapping) { listOf(second) }))
        assertEquals(1, calls)
        denied = false
        echoed = "other"
        assertEquals(NexusCinemaStop.INVALID_RESPONSE, stop(client.selectMapped(scope, mapping) { listOf(second) }))
        echoed = media
        assertEquals(NexusCinemaStop.SCOPE_CHANGED, stop(client.selectMapped(scope, mapping) {
            active = scope.copy(profileSelectionRevision = 99)
            listOf(reference)
        }))
    }

    @Test fun resolveRevokedAfterResponseStopsBeforeCallingMapper() = runTest {
        var resolved = false
        var resolveGranted = true
        var mapped = false
        val client = CinemaNexusV2({ scope }, { _, op ->
            if (resolved && op == NexusCinemaOperation.QUEUE) resolveGranted = false
            op == NexusCinemaOperation.QUEUE || resolveGranted
        }, signer, NexusCinemaV2Transport { op, _ ->
            if (op == NexusCinemaOperation.QUEUE) planResponse()
            else {
                resolved = true
                NexusCinemaHttpResponse(200, """{"schemaVersion":2,"labOnly":true,"releaseEligible":false,
                    "metadataOnly":true,"sourceOpaqueId":"$reference","status":"reference_revalidated","expiresAt":1040}""")
            }
        }, now = { 1000L }, enabled = true)
        val mapping = NexusCinemaSourceMapping<String> { mapped = true; reference }
        assertEquals(NexusCinemaStop.ACTION_NOT_GRANTED, stop(client.selectMapped(scope, mapping) { listOf(reference) }))
        assertFalse(mapped)
    }

    @Test fun authorityFailureAndCancellationNeverAuthorizeTransport() = runTest {
        val blocked = NexusCinemaV2Transport { _,_ -> throw AssertionError("unexpected transport") }
        val denied = CinemaNexusV2({ scope }, { _,_ -> error("not available") }, signer, blocked, enabled = true)
        assertEquals(NexusCinemaStop.ACTION_NOT_GRANTED, stop(denied.queue(scope)))
        val cancelled = CinemaNexusV2({ scope }, { _,_ -> true }, NexusG2Signer { _,_ ->
            throw kotlinx.coroutines.CancellationException()
        }, blocked, enabled = true)
        assertTrue(runCatching { cancelled.queue(scope) }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
    }

    @Test fun provisionAndResponseFailuresAreTypedAndFailClosed() = runTest {
        val noSigner = CinemaNexusV2({ scope }, { _, _ -> true }, null, null, enabled = true)
        assertEquals(NexusCinemaStop.SIGNER_UNAVAILABLE, stop(noSigner.queue(scope)))
        fun client(response: NexusCinemaHttpResponse) = CinemaNexusV2(
            { scope }, { _, _ -> true }, signer, NexusCinemaV2Transport { _, _ -> response },
            now = { 1000 }, enabled = true
        )
        assertEquals(NexusCinemaStop.TRANSPORT_UNAVAILABLE, stop(client(NexusCinemaHttpResponse(503, "{}")).queue(scope)))
        assertEquals(NexusCinemaStop.AUTHORIZATION_HOLD, stop(client(NexusCinemaHttpResponse(403, "{}")).queue(scope)))
        assertEquals(NexusCinemaStop.INVALID_RESPONSE, stop(client(planResponse(id = "https://invalid.example")).queue(scope)))
        assertEquals(NexusCinemaStop.INVALID_RESPONSE, stop(client(planResponse(expiry = 999)).queue(scope)))
        assertEquals(NexusCinemaStop.MANUAL_REQUIRED, stop(client(NexusCinemaHttpResponse(
            200, """{"schemaVersion":2,"status":"manual_required","labOnly":true,"releaseEligible":false}"""
        )).queue(scope)))
    }

    private fun planResponse(expiry: Long = 1050, id: String = reference): NexusCinemaHttpResponse {
        val (profileScope, mediaScope) = NexusCinemaWire.scopes(scope)
        return NexusCinemaHttpResponse(200, """
            {"schemaVersion":2,"status":"candidate_plan","eligible":[{
                "sourceOpaqueId":"$id","profileScope":"$profileScope","mediaScope":"$mediaScope",
                "expiresAt":$expiry,"evidenceStatus":"lab_verified_metadata","fallbackVariants":[]
            }],"fallbackOrder":["$id"],"profileSwitchAllowed":false,"revalidationRequired":true,
            "metadataOnly":true,"labOnly":true,"releaseEligible":false}
        """.trimIndent())
    }

    private fun json(bytes: ByteArray) = Json.parseToJsonElement(bytes.decodeToString()) as JsonObject
    private fun JsonObject.text(field: String) = (getValue(field) as JsonPrimitive).content
    private fun stop(result: NexusCinemaResult<*>) = (result as NexusCinemaResult.Stopped).reason

    private fun <T> accepted(result: NexusCinemaResult<T>): T = when (result) {
        is NexusCinemaResult.Accepted -> result.value
        is NexusCinemaResult.Stopped -> error(result.reason.name)
    }
    @Test fun invalidLocalProfileScopeCannotBeConstructed() {
        assertTrue(runCatching { scope.copy(familyProfileId = 0) }.isFailure)
        assertTrue(runCatching { scope.copy(profileSelectionRevision = -1) }.isFailure)
    }
}
