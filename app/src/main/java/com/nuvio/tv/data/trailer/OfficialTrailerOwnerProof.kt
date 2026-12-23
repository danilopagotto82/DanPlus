package com.nuvio.tv.data.trailer

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal enum class TrailerDeviceLock { UNAVAILABLE, REQUIRED }

internal const val TRAILER_OWNER_SETUP_MAX_LENGTH = 1419

internal fun officialTrailerChannels(raw: String): Set<String>? {
    if (raw.length > 1250) return null
    if (raw.isBlank()) return emptySet()
    val ids = raw.split(',').map(String::trim)
    if (ids.size !in 1..50 || ids.distinct().size != ids.size ||
        ids.any { !officialTrailerChannel.matches(it) }) return null
    return ids.toSet()
}

/** In-memory input only. The signed approval is still verified by the existing owner gate.
 * Proof-only replies retain the existing edit/remove workflow. Never log the setup fields. */
internal class TrailerOwnerSetup private constructor(
    val proof: String, val key: String?, val channels: String
) {
    companion object {
        fun parse(value: String): TrailerOwnerSetup? {
            if (value.length !in 1..TRAILER_OWNER_SETUP_MAX_LENGTH) return null
            val parts = value.split('|')
            val approval = parts.first()
            if (!approval.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return null
            if (parts.size == 1) return TrailerOwnerSetup(approval, null, "")
            if (parts.size != 3 || !officialTrailerKey.matches(parts[1]) ||
                officialTrailerChannels(parts[2]) == null) return null
            return TrailerOwnerSetup(approval, parts[1], parts[2])
        }
    }
}

/** Persisted only inside the authenticated, installation-scoped encrypted credential record. */
internal data class TrailerLocalGrant(val ownerFingerprint: String, val deviceLock: TrailerDeviceLock) {
    fun matches(currentFingerprint: String?, currentLock: TrailerDeviceLock): Boolean =
        currentFingerprint != null && ownerFingerprint.matches(Regex("[0-9a-f]{64}")) &&
            ownerFingerprint == currentFingerprint && deviceLock == currentLock
}

internal class TrailerOwnerChallenge(
    installation: String,
    profile: Int,
    revision: Long,
    generation: Long,
    nonce: String,
    val deadline: Long,
    val lock: TrailerDeviceLock
) {
    val request = listOf("danplus/trailer-owner/1", installation, profile, revision, generation, nonce,
        lock.name).joinToString(":")
    private val consumed = AtomicBoolean()

    fun accept(now: Long, scopeCurrent: Boolean, deviceConfirmed: Boolean, signatureValid: Boolean): Boolean =
        now < deadline && scopeCurrent && signatureValid &&
            (lock != TrailerDeviceLock.REQUIRED || deviceConfirmed) && consumed.compareAndSet(false, true)
}

/** Only an independently approved, public verification key belongs in the release binding. */
@OptIn(ExperimentalEncodingApi::class)
internal object OfficialTrailerOwnerProof {
    private val approvedPublicKeySpki: String? = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEofHghs7qUFKpqaS8bvGlO0a/LxEuE22Cm1iCiFp0b3+mcepLtTK0TzoHu/ROMTgXKdDR2AV6HZ1s8EM3TxmcFA=="

    val key: PublicKey? by lazy {
        approvedPublicKeySpki?.let {
            runCatching {
                KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.Default.decode(it)))
            }.getOrNull()
        }
    }

    val fingerprint: String? by lazy {
        key?.encoded?.let { bytes ->
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }

    fun verify(key: PublicKey, request: String, proof: String): Boolean {
        if (!proof.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return false
        val padded = proof.padEnd((proof.length + 3) / 4 * 4, '=')
        return runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(request.toByteArray(Charsets.US_ASCII))
                verify(Base64.UrlSafe.decode(padded))
            }
        }.getOrDefault(false)
    }
}
