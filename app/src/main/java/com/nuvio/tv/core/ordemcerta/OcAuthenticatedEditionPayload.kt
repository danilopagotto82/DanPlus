package com.nuvio.tv.core.ordemcerta

import java.security.PublicKey

/**
 * Stages the actual compact editorial bytes against an authenticated version head.
 * No network, persistence, signing key, grant acquisition or display authorization.
 * A caller must still persist the authenticated floor and commit atomically under
 * the same live grant. A failed payload must not erase the higher seen floor.
 */
internal object OcAuthenticatedEditionPayload {
    data class Staged(val floor: OcVersionedEditionPolicy.Floor,
        val editorial: OcCompactEditorial, val expiresAt: Long, val manifestDigest: String)

    fun stage(gate: Boolean, ownerCurrent: Boolean, pinned: PublicKey?,
        canonical: ByteArray, signature: ByteArray, channel: String, now: Long,
        seen: OcVersionedEditionPolicy.Floor?, installed: OcVersionedEditionPolicy.Floor?,
        manifest: ByteArray, snapshot: ByteArray): Staged? {
        val head = OcVersionedEditionPolicy.parseCanonical(canonical) ?: return null
        val decision = OcVersionedEditionPolicy.evaluate(gate, ownerCurrent, pinned, head,
            signature, channel, now, OC_COMPACT_MANIFEST_LIMIT,
            OC_COMPACT_PRIVATE_SNAPSHOT_LIMIT, seen, installed)
        if (decision != OcVersionedEditionPolicy.Decision.STAGE &&
            decision != OcVersionedEditionPolicy.Decision.RENEW) return null
        if (!OcVersionedEditionPolicy.payloadMatches(head, manifest, snapshot)) return null
        return try {
            val header = OcCompactManifest.read(manifest, setOf(head.manifest), privateLocal = true)
            if (header.source != head.source || header.version != head.snapshot ||
                header.byteLength != head.snapshotBytes || header.snapshotFile != "SNAPSHOT.json") return null
            Staged(OcVersionedEditionPolicy.floor(head),
                OcCompactEditorial.read(header, snapshot), head.expires, head.manifest)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}
