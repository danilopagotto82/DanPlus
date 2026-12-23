package com.nuvio.tv.core.ordemcerta

import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import com.nuvio.tv.core.ordemcerta.OcVersionedEditionPolicy as P
import com.nuvio.tv.core.ordemcerta.OcEditionExchange as Wire
import com.nuvio.tv.core.ordemcerta.OcVersionedTransport.Result as Result
import com.nuvio.tv.core.ordemcerta.OcEditionAnchor.Pointer

class OcVersionedTransportTest {
    private class Disk : OcEditionAnchor, OcEditionSlots {
        val refs = mutableMapOf<String, Pointer>()
        val files = mutableMapOf<Pair<String, Int>, ByteArray>()
        var beforeSwitch: () -> Unit = {}
        var afterSwitch: () -> Unit = {}
        var afterWrite: () -> Unit = {}
        override suspend fun read(scopeId: String) = refs[scopeId]
        override suspend fun commit(scopeId: String, expected: Pointer?, next: Pointer, floor: P.Floor): Boolean {
            beforeSwitch()
            if (refs[scopeId] != expected) return false
            refs[scopeId] = next
            afterSwitch()
            return true
        }
        override fun read(id: String, slot: Int) = files.getValue(id to slot).copyOf()
        override fun write(id: String, slot: Int, bytes: ByteArray) {
            files[id to slot] = bytes.copyOf()
            afterWrite()
        }
        override fun discard(id: String, slot: Int) { files.remove(id to slot) }
    }

    private val disk = Disk()
    private val testMac = KeyGenerator.getInstance("HmacSHA256").generateKey()
    private fun store() = OcEditionStore(disk, disk) { testMac }
    private val epoch = 1800000000000L
    private var tick = 1000L
    private var server = epoch
    private var oauth = 100000L
    private var owner = true
    private var authorized = epoch + 50000
    private val key = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private val channel = "oc-family-lab-test"
    private var manifest = byteArrayOf(1)
    private var snapshot = byteArrayOf(2)
    private fun release(seq: Long) = P.Head(channel, seq, P.Status.RELEASE,
        P.digest(manifest), P.digest(snapshot), "a".repeat(64), "b".repeat(64),
        manifest.size, snapshot.size, epoch - 100, epoch + 60000)
    private var next = release(1)
    private var onManifest: () -> Unit = {}
    private var onSnapshot: () -> Unit = {}
    private var code = 200
    private var heads = 0
    private var downloads = 0
    private var wrongTag = false
    private val grant = object : OcEditionGrant {
        override fun current() = owner
        override fun expiresAt() = oauth
        override suspend fun ensureFresh() = owner
    }
    private val wire = object : Wire {
        override suspend fun head(): Wire.Reply<Wire.Envelope> {
            heads++
            val bytes = next.canonical()
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(key.private)
                update(bytes)
                sign()
            }
            return Wire.Reply(200, Wire.Envelope(bytes, signature, server, authorized))
        }
        private fun part(h: P.Head, bytes: ByteArray?, hash: String) = Wire.Part(
            bytes, h.manifest, h.snapshot, if (wrongTag) "invalid" else "\"$hash\"", authorized)
        override suspend fun manifest(head: P.Head, conditionalDigest: String?): Wire.Reply<Wire.Part> {
            onManifest()
            if (code == 304) assertEquals(head.manifest, conditionalDigest)
            return Wire.Reply(code, part(head, if (code == 304) null else manifest, head.manifest))
        }
        override suspend fun snapshot(head: P.Head): Wire.Reply<Wire.Part> {
            downloads++
            onSnapshot()
            return Wire.Reply(200, part(head, snapshot, head.snapshot))
        }
    }
    private fun restart() = OcVersionedTransport(store(), channel, key.public,
        object : OcEditionExchangeFactory {
            override fun bind(grant: OcCompactOAuthGrant, scope: String, channel: String): Wire =
                error("No Android grant in this test")
        }) { tick }
    private var transport = restart()
    private suspend fun fetch(scope: String = "profile-a") = transport.refresh(grant, scope, wire)
    private suspend fun state() = store().openSession("profile-a", channel).state
    private fun realParserInput() {
        val common = """
            "schemaVersion":1,"contract":"oc-editorial-compact","fixtureOnly":false,
            "distributionApproved":false,"sourceVersion":"${"a".repeat(64)}"
        """.trimIndent()
        snapshot = """{$common,"universes":[
            {"id":"u1","title":"Universe","landscape":null,"journeys":[
                {"variantId":"j1","title":"Journey","basis":"release","entries":[
                    {"entryId":"e1","contentId":"c1","position":1,"type":"movie",
                     "ids":{},"precision":"title","navigation":false,"title":"Entry",
                     "releaseStatus":"editorial-reference","previous":null,"next":null}
                ]}
            ]}
        ]}""".encodeToByteArray()
        val hash = P.digest(snapshot)
        manifest = """{$common,"version":"$hash","sha256":"$hash","byteLength":${snapshot.size},
            "counts":{"universes":1,"journeys":1,"positions":1},
            "snapshotFile":"SNAPSHOT.json","attribution":"Test credits"}""".encodeToByteArray()
        next = release(1)
    }

    @Test fun crashBeforeAndAfterPointerSwitch() = runBlocking {
        // An ambiguous I/O result is not a signed withdrawal. Read the anchor
        // again on restart, never promote a staged slot on a failed response.
        disk.beforeSwitch = { throw IOException() }
        assertSame(Result.Unavailable, fetch())
        assertNull(state())
        assertTrue(disk.refs.isEmpty())
        disk.beforeSwitch = {}
        disk.afterSwitch = { throw IOException() }
        assertSame(Result.Unavailable, fetch())
        assertEquals(1, disk.refs.size)
        disk.afterSwitch = {}
        transport = restart()
        assertEquals(next, state()?.seen)
        assertNull(state()?.installed)
        next = next.copy(approval = "c".repeat(64))
        assertSame(Result.Unavailable, fetch())
        assertEquals(0, downloads)
    }

    @Test fun withdrawalSurvivesRestartAndBlocksEarlierOrConflictingRelease() = runBlocking {
        next = release(3).copy(status = P.Status.WITHDRAW)
        var hidden = false
        disk.beforeSwitch = { assertTrue(hidden) }
        assertSame(Result.Removed, transport.refresh(grant, "profile-a", wire) { hidden = true })
        assertTrue(hidden)
        disk.beforeSwitch = {}
        transport = restart()
        for (seq in 2L..3L) {
            next = release(seq)
            assertSame(Result.Unavailable, fetch())
        }
        assertEquals(P.Status.WITHDRAW, state()?.seen?.status)
        assertNull(state()?.installed)
        assertSame(Result.Unavailable, fetch("profile-b"))
        assertEquals(1, downloads)
    }

    @Test fun damagedMissingOrTransplantedRecordNeverBootstraps() = runBlocking {
        next = release(2).copy(status = P.Status.WITHDRAW)
        fetch()
        val location = disk.files.keys.single()
        val original = disk.files.getValue(location).copyOf()
        disk.files.getValue(location)[0] = 42
        assertSame(Result.Withdrawn, fetch())
        disk.files.clear()
        assertSame(Result.Withdrawn, fetch())
        next = release(3).copy(status = P.Status.WITHDRAW)
        fetch("profile-b")
        disk.files[location] = disk.files.values.single()
        assertSame(Result.Withdrawn, fetch())
        assertEquals(2, heads)
        disk.files[location] = original
        assertEquals(2L, state()?.seen?.seq)
    }

    @Test fun validDigestCannotSubstituteForMac() = runBlocking {
        next = release(1).copy(status = P.Status.WITHDRAW)
        fetch()
        val location = disk.files.keys.single()
        val bytes = disk.files.getValue(location)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        disk.refs[location.first] = Pointer(location.second, P.digest(bytes))
        assertSame(Result.Withdrawn, fetch())
        assertEquals(1, heads)
    }

    @Test fun cancelledDownloadKeepsSeenAndPropagates() = runBlocking {
        onSnapshot = { throw CancellationException() }
        try {
            fetch()
            fail("Cancellation swallowed")
        } catch (_: CancellationException) {
            assertEquals(next, state()?.seen)
            assertNull(state()?.installed)
        }
    }

    @Test fun metadataOwnerAndOAuthCheckedBeforePromotion() = runBlocking {
        wrongTag = true
        assertSame(Result.Unavailable, fetch())
        assertEquals(0, downloads)
        wrongTag = false
        onManifest = { owner = false }
        assertSame(Result.Withdrawn, fetch())
        assertEquals(0, downloads)
        owner = true
        onManifest = {}
        onSnapshot = { tick = oauth }
        assertSame(Result.Withdrawn, fetch())
        assertNull(state()?.installed)
    }

    @Test fun oneConflictRetryAndHttpWithdrawal() = runBlocking {
        code = 409
        assertSame(Result.Unavailable, fetch())
        assertEquals(2, heads)
        for (status in listOf(401, 403, 404, 410)) {
            code = status
            var hidden = false
            val result = transport.refresh(grant, "profile-a", wire) { hidden = true }
            assertTrue(hidden)
            assertSame(if (status == 410) Result.Removed else Result.Withdrawn, result)
            assertEquals(P.Status.RELEASE, state()?.seen?.status)
        }
        assertEquals(0, downloads)
    }

    @Test fun installedBytesSurviveFailedUpgradeButCannotRenewByReplay() = runBlocking {
        realParserInput()
        assertTrue(fetch() is Result.Ready)
        val first = next
        next = release(2)
        snapshot = snapshot.copyOf().also { it[0] = 0 }
        assertSame(Result.Unavailable, fetch())
        transport = restart()
        assertEquals(next, state()?.seen)
        assertEquals(first, state()?.installed?.head)
        next = first
        assertSame(Result.Unavailable, fetch())
        next = release(3).copy(status = P.Status.WITHDRAW)
        assertSame(Result.Removed, fetch())
        assertEquals(next, state()?.seen)
        assertNull(state()?.installed)
        assertEquals(1, disk.files.size)
    }

    @Test fun sameHeadCannotExtendLeaseByClockRollbackOr304() = runBlocking {
        realParserInput()
        val initial = fetch() as Result.Ready
        assertEquals(51000L, initial.until)
        tick += 2000
        server -= 50
        code = 304
        assertEquals(initial.until, (fetch() as Result.Ready).until)
        assertEquals(1, downloads)
        oauth = tick + 500
        assertEquals(oauth, (fetch() as Result.Ready).until)
        tick = oauth
        assertSame(Result.Withdrawn, fetch())
    }

    @Test fun httpDenialHidesAndRevokesWithoutWritingAnUnauthorizedCommit() = runBlocking {
        realParserInput()
        assertTrue(fetch() is Result.Ready)
        val committed = disk.refs.toMap()
        val original = disk.files.mapValues { P.digest(it.value) }
        var hidden = false
        code = 403
        disk.beforeSwitch = { fail("Denied client attempted an anchor commit") }
        disk.afterWrite = { fail("Denied client wrote to cache") }
        assertSame(Result.Withdrawn, transport.refresh(grant, "profile-a", wire) { hidden = true })
        assertTrue(hidden)
        assertEquals(committed, disk.refs)
        assertEquals(original, disk.files.mapValues { P.digest(it.value) })
        assertEquals(next, state()?.seen)
        transport = restart()
        assertSame(Result.Withdrawn, fetch())
        assertEquals(1, downloads)
        // Only an authenticated signed WITHDRAW can commit a persistent removal.
        disk.afterWrite = {}
        hidden = false
        disk.beforeSwitch = { assertTrue(hidden) }
        next = release(2).copy(status = P.Status.WITHDRAW)
        assertSame(Result.Removed, transport.refresh(grant, "profile-a", wire) { hidden = true })
        assertTrue(hidden)
        assertNull(state()?.installed)
        assertEquals(next, state()?.seen)
    }

    @Test fun transientFailureDoesNotRenewOrClearInstalledRecord() = runBlocking {
        realParserInput()
        assertTrue(fetch() is Result.Ready)
        val first = next
        next = release(2)
        onSnapshot = { throw IOException() }
        assertSame(Result.Unavailable, fetch())
        assertEquals(first, state()?.installed?.head)
        assertEquals(next, state()?.seen)
    }

    @Test fun changedOwnerBetweenWriteAndSwitchCannotInstall() = runBlocking {
        realParserInput()
        onSnapshot = { disk.afterWrite = { owner = false } }
        assertSame(Result.Withdrawn, fetch())
        assertNull(state()?.installed)
        assertEquals(next, state()?.seen)
    }

    @Test fun expiryDuringDownloadLeavesOnlySeenOnDisk() = runBlocking {
        realParserInput()
        onSnapshot = { tick += 50000 }
        assertSame(Result.Unavailable, fetch())
        assertEquals(next, state()?.seen)
        assertNull(state()?.installed)
    }
}
