package com.nuvio.tv.core.ordemcerta

import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey

/**
 * Typed verifier for the versioned transport. No embedded key or publication authority.
 * STAGE is not an authorization to display. Persist authenticated floors and validate
 * the full payload, owner, current lease and parser before any eventual activation.
 */
internal object OcVersionedEditionPolicy {
    const val MAX_LEASE_MS = 300_000L
    private val hash = Regex("[a-f0-9]{64}")
    private val channel = Regex("[a-z0-9-]{1,40}")
    enum class Status { RELEASE, WITHDRAW }
    enum class Decision { BLOCKED, NO_AUTH, REJECT, STAGE, RENEW, WITHDRAW }

    data class Head(
        val channel: String, val seq: Long, val status: Status,
        val manifest: String, val snapshot: String, val source: String, val approval: String,
        val manifestBytes: Int, val snapshotBytes: Int, val issued: Long, val expires: Long
    ) {
        private fun identityFields(): List<String> = listOf(channel, seq.toString(), status.name,
            manifest, snapshot, source, approval, manifestBytes.toString(), snapshotBytes.toString())
        fun canonical(): ByteArray = (listOf("OC-EDITION-V1") + identityFields() +
            listOf(issued.toString(), expires.toString(), "")).joinToString("\n").toByteArray(Charsets.US_ASCII)
        fun identity(): String = digest(identityFields().joinToString("\n").toByteArray(Charsets.US_ASCII))
    }
    // Strict decoder of signed OC-EDITION-V1 bytes. Decoding never grants access:
    // callers must still use evaluate with the pinned key, owner, lease and floors.
    internal fun parseCanonical(bytes: ByteArray): Head? {
        if (bytes.size !in 1..512 || bytes.any {
                val n = it.toInt() and 255
                n != 10 && n !in 33..126
            }) return null
        val fields = bytes.toString(Charsets.US_ASCII).split('\n')
        if (fields.size != 13 || fields[0] != "OC-EDITION-V1" || fields[12].isNotEmpty()) return null
        if (!channel.matches(fields[1]) || !(4..7).all { hash.matches(fields[it]) }) return null
        fun positive(i: Int): Long? = fields[i].toLongOrNull()?.takeIf {
            it in 1L..9_007_199_254_740_991L && it.toString() == fields[i]
        }
        val seq = positive(2) ?: return null
        val status = Status.values().firstOrNull { it.name == fields[3] } ?: return null
        val manifestBytes = positive(8)?.takeIf { it <= Int.MAX_VALUE }?.toInt() ?: return null
        val snapshotBytes = positive(9)?.takeIf { it <= Int.MAX_VALUE }?.toInt() ?: return null
        val issued = positive(10) ?: return null
        val expires = positive(11) ?: return null
        val head = Head(fields[1], seq, status, fields[4], fields[5], fields[6], fields[7],
            manifestBytes, snapshotBytes, issued, expires)
        return head.takeIf { it.canonical().contentEquals(bytes) }
    }

    data class Floor(val seq: Long, val identity: String, val status: Status)
    fun floor(head: Head) = Floor(head.seq, head.identity(), head.status)

    fun evaluate(gate: Boolean, ownerCurrent: Boolean, pinned: PublicKey?, head: Head?,
        signature: ByteArray?, expectedChannel: String, now: Long, maxManifest: Int,
        maxSnapshot: Int, seen: Floor?, installed: Floor?): Decision {
        if (!gate) return Decision.BLOCKED
        if (!ownerCurrent) return Decision.NO_AUTH
        if (head == null || pinned !is ECPublicKey || pinned.params.curve.field.fieldSize != 256 ||
            pinned.params.order.toString(16) != "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551" ||
            signature == null || signature.size !in 8..80 ||
            !channel.matches(expectedChannel) || head.channel != expectedChannel || head.seq <= 0 ||
            !listOf(head.manifest, head.snapshot, head.source, head.approval).all(hash::matches) ||
            head.manifestBytes !in 1..maxManifest || head.snapshotBytes !in 1..maxSnapshot ||
            now <= 0 || head.issued <= 0 || head.issued > now || head.expires <= now ||
            head.expires - head.issued > MAX_LEASE_MS) return Decision.REJECT
        // Corrupt floor state is not interpreted as a fresh installation.
        if (listOfNotNull(seen, installed).any { it.seq <= 0 || !hash.matches(it.identity) } ||
            (seen != null && installed != null && (seen.seq < installed.seq ||
                (seen.seq == installed.seq && seen != installed)))) return Decision.REJECT
        val verified = runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(pinned); update(head.canonical()); verify(signature)
            }
        }.getOrDefault(false)
        if (!verified) return Decision.REJECT
        val current = floor(head)
        if (listOfNotNull(seen, installed).any { current.seq < it.seq ||
                (current.seq == it.seq && current != it) }) return Decision.REJECT
        if (head.status == Status.WITHDRAW) return Decision.WITHDRAW
        return if (current == installed) Decision.RENEW else Decision.STAGE
    }

    fun payloadMatches(head: Head, manifest: ByteArray, snapshot: ByteArray): Boolean =
        head.status == Status.RELEASE && manifest.size == head.manifestBytes &&
            snapshot.size == head.snapshotBytes && digest(manifest) == head.manifest &&
            digest(snapshot) == head.snapshot

    // No Java 17 records or HexFormat; compatible primitive APIs, Android build still pending.
    internal fun digest(bytes: ByteArray): String {
        val hex = "0123456789abcdef"
        val result = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(result.size * 2) {
            for (b in result) {
                val n = b.toInt() and 255
                append(hex[n ushr 4]); append(hex[n and 15])
            }
        }
    }
}
