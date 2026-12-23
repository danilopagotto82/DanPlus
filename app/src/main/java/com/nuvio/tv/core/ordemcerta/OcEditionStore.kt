package com.nuvio.tv.core.ordemcerta

import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.SecretKey
import com.nuvio.tv.core.ordemcerta.OcVersionedEditionPolicy as P

/**
 * Trusted, durable, rollback-resistant storage, independent of the two replaceable files.
 * null means positively established first use ONLY. Missing/invalid protection, restore
 * ambiguity and I/O errors must throw. CAS authenticates the scope and the whole pointer.
 * No unprotected preferences or default implementation. No grant material is stored.
 */
internal interface OcEditionAnchor {
    data class Pointer(val slot: Int, val digest: String)
    suspend fun read(scopeId: String): Pointer?
    fun verifyFloor(floor: P.Floor?) {}
    suspend fun commit(scopeId: String, expected: Pointer?, next: Pointer, floor: P.Floor): Boolean
}

internal class OcAnchorConflict : Exception()

internal interface OcEditionSlots {
    fun read(id: String, slot: Int): ByteArray
    fun write(id: String, slot: Int, bytes: ByteArray)
    fun discard(id: String, slot: Int)
    fun read(id: String, ref: OcEditionAnchor.Pointer) = read(id, ref.slot)
    fun write(id: String, ref: OcEditionAnchor.Pointer, bytes: ByteArray) = write(id, ref.slot, bytes)
    fun discard(id: String, ref: OcEditionAnchor.Pointer) = discard(id, ref.slot)
}

internal class OcAndroidEditionSlots(private val noBackupDir: File) : OcEditionSlots {
    private fun file(id: String, slot: Int): AtomicFile {
        require(ocCompactDigestPattern.matches(id) && slot in 0..1)
        return AtomicFile(File(noBackupDir, "oc-edition-v1-$id-$slot"))
    }

    // A delayed commit may win after its response was lost. Never overwrite
    // those bytes when a later writer stages a different digest in that slot.
    private fun version(id: String, ref: OcEditionAnchor.Pointer): AtomicFile {
        require(ocCompactDigestPattern.matches(id) && ref.slot in 0..1 && ocCompactDigestPattern.matches(ref.digest))
        return AtomicFile(File(noBackupDir, "oc-edition-v1-$id-${ref.slot}-${ref.digest}"))
    }
    override fun read(id: String, ref: OcEditionAnchor.Pointer): ByteArray =
        try { readFile(version(id, ref)) }
        catch (_: java.io.FileNotFoundException) { read(id, ref.slot) }
    override fun write(id: String, ref: OcEditionAnchor.Pointer, bytes: ByteArray) = writeFile(version(id, ref), bytes)
    override fun discard(id: String, ref: OcEditionAnchor.Pointer) {
        version(id, ref).delete()
        discard(id, ref.slot)
    }
    override fun read(id: String, slot: Int) = readFile(file(id, slot))
    private fun readFile(target: AtomicFile) = target.openRead().use { stream ->
        val size = stream.channel.size()
        require(size in 1L..(OC_COMPACT_PRIVATE_SNAPSHOT_LIMIT + OC_COMPACT_MANIFEST_LIMIT + 2048L))
        ByteArray(size.toInt()).also {
            DataInputStream(stream).readFully(it)
            require(stream.read() == -1)
        }
    }

    override fun write(id: String, slot: Int, bytes: ByteArray) = writeFile(file(id, slot), bytes)
    private fun writeFile(target: AtomicFile, bytes: ByteArray) {
        val stream = target.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            target.finishWrite(stream)
        } catch (failure: Exception) {
            target.failWrite(stream)
            throw failure
        }
    }

    override fun discard(id: String, slot: Int) = file(id, slot).delete()
}

// All operations serialized by the transport. The protected digest authenticates
// the exact record including scope, both floors and installed bytes before decoding.
internal class OcEditionStore(
    private val anchor: OcEditionAnchor,
    private val slots: OcEditionSlots,
    // Supply an existing non-exportable MAC key. Failure/loss must never regenerate it on read.
    private val keyForScope: (String) -> SecretKey
) {
    class Payload(val head: P.Head, val manifest: ByteArray, val snapshot: ByteArray)
    class State(val seen: P.Head, val installed: Payload?) {
        init {
            installed?.let {
                require(seen.status == P.Status.RELEASE && it.head.channel == seen.channel)
                require(it.head.seq < seen.seq || P.floor(it.head) == P.floor(seen))
                require(P.payloadMatches(it.head, it.manifest, it.snapshot))
            }
        }
    }

    suspend fun openSession(scope: String, channel: String): Session {
        require(scope.isNotBlank() && channel.matches(Regex("[a-z0-9-]{1,40}")))
        val id = P.digest(("OC-EDITION-V1\n" + channel + "\n" + scope).encodeToByteArray())
        return Session(scope, channel, anchor.read(id)).also { anchor.verifyFloor(it.state?.seen?.let(P::floor)) }
    }

    inner class Session internal constructor(scope: String, private val channel: String,
        initialPointer: OcEditionAnchor.Pointer?) {
        init {
            require(scope.isNotBlank() && scope.encodeToByteArray().decodeToString() == scope)
            require(channel.matches(Regex("[a-z0-9-]{1,40}")))
        }
        private val id = P.digest("OC-EDITION-V1\n$channel\n$scope".encodeToByteArray())
        private var pointer = initialPointer
        private fun tag(record: ByteArray, size: Int): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(keyForScope(id))
                update(id.encodeToByteArray())
                update(record, 0, size)
                doFinal()
            }

        var state = pointer?.let { ref ->
            require(ref.slot in 0..1)
            val bytes = slots.read(id, ref)
            require(P.digest(bytes) == ref.digest)
            val size = bytes.size - 32
            require(size > 0 && MessageDigest.isEqual(tag(bytes, size), bytes.copyOfRange(size, bytes.size)))
            DataInputStream(bytes.inputStream(0, size)).use { input ->
                val version = input.readInt()
                require(version in 1..2 && input.readUTF() == id)
                if (version == 2) input.readFully(ByteArray(16))
                fun blob(limit: Int): ByteArray {
                    val n = input.readInt()
                    require(n in 1..limit)
                    return ByteArray(n).also(input::readFully)
                }
                fun head() = requireNotNull(P.parseCanonical(blob(512))).also {
                    require(it.channel == channel)
                }
                val seen = head()
                val payload = when (input.read()) {
                    0 -> null
                    1 -> Payload(head(), blob(OC_COMPACT_MANIFEST_LIMIT), blob(OC_COMPACT_PRIVATE_SNAPSHOT_LIMIT))
                    else -> error("Invalid edition record")
                }
                require(input.read() == -1)
                State(seen, payload)
            }
        }
            private set

        suspend fun save(next: State, beforeCommit: () -> Unit) {
            require(next.seen.channel == channel)
            beforeCommit()
            if (state?.seen == next.seen && state?.installed?.head == next.installed?.head) return
            state?.seen?.let { old ->
                require(next.seen.seq > old.seq || (P.floor(next.seen) == P.floor(old) &&
                    next.seen.issued >= old.issued && next.seen.expires >= old.expires))
            }
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).use { out ->
                fun blob(bytes: ByteArray) {
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
                out.writeInt(2)
                out.writeUTF(id)
                out.write(ByteArray(16).also { java.security.SecureRandom().nextBytes(it) })
                blob(next.seen.canonical())
                out.writeBoolean(next.installed != null)
                next.installed?.let {
                    blob(it.head.canonical())
                    blob(it.manifest)
                    blob(it.snapshot)
                }
            }
            val record = buffer.toByteArray()
            val bytes = record + tag(record, record.size)
            val slot = 1 - (pointer?.slot ?: 1)
            val ref = OcEditionAnchor.Pointer(slot, P.digest(bytes))
            beforeCommit()
            slots.write(id, ref, bytes)
            check(slots.read(id, ref).contentEquals(bytes))
            beforeCommit()
            check(anchor.commit(id, pointer, ref, P.floor(next.seen)))
            beforeCommit()
            val prior = pointer
            pointer = ref
            state = next
            // Only the new slot is reachable, even after a crash during cleanup.
            prior?.let { slots.discard(id, it) }
        }
    }
}
