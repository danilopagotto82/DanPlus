package com.nuvio.tv.core.scout.ask

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Explicit integrations only: adding a new target requires its own validation and vault adapter. */
internal enum class CredentialPairingTarget(val id: String) {
    GEMINI("gemini"), GROQ("groq"), CHATGPT("chatgpt"), CLAUDE("claude"), SEEKR("seekr");
    companion object {
        fun forAsk(provider: AskProvider): CredentialPairingTarget? =
            entries.firstOrNull { it != SEEKR && provider != AskProvider.OTHER && it.id == provider.id }
    }
}

internal class CredentialPairingOffer(
    val sessionId: String, val target: CredentialPairingTarget, val keyMaterial: ByteArray
) {
    override fun toString() = "CredentialPairingOffer(redacted)"
}
internal fun AskPhonePairingOffer.asCredentialOffer(): CredentialPairingOffer? =
    CredentialPairingTarget.forAsk(provider)?.let { CredentialPairingOffer(sessionId,it,keyMaterial) }

internal fun credentialPairingAad(sessionId: String, targetId: String): ByteArray =
    "danplus.ask.pairing.v1|$sessionId|$targetId".toByteArray(StandardCharsets.UTF_8)

private fun String.pairingBytes(): ByteArray? {
    if (length % 2 != 0 || !all { it in '0'..'9' || it in 'a'..'f' }) return null
    return ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** One shared, ephemeral, owner-bound AES-GCM session. No network, provider call or vault write. */
internal class CredentialPairingSession private constructor(
    private val owner: AskKeyOwner,
    private val target: CredentialPairingTarget,
    private val issuedAtMs: Long,
    private val sessionId: String,
    private val secret: ByteArray
) {
    private var closed = false
    private val json = Json { ignoreUnknownKeys = false }

    private fun active(currentOwner: AskKeyOwner?, nowMs: Long): Boolean {
        if (closed) return false
        if (currentOwner != owner || nowMs < issuedAtMs || nowMs - issuedAtMs >= TTL_MS) {
            revoke()
            return false
        }
        return true
    }
    @Synchronized fun offer(currentOwner: AskKeyOwner?, nowMs: Long): CredentialPairingOffer? =
        if (active(currentOwner,nowMs)) CredentialPairingOffer(sessionId,target,secret.copyOf()) else null

    @Synchronized fun accept(currentOwner: AskKeyOwner?, nowMs: Long, approvedOnTv: Boolean,
        offeredSessionId: String, nonce: ByteArray, ciphertext: ByteArray): String? {
        if (!active(currentOwner,nowMs) || !approvedOnTv || offeredSessionId != sessionId) return null
        if (nonce.size != 12 || ciphertext.size !in 17..(16*1024+16)) { revoke(); return null }
        var plaintext: ByteArray? = null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(secret,"AES"),GCMParameterSpec(128,nonce))
            cipher.updateAAD(credentialPairingAad(sessionId,target.id))
            val decoded = cipher.doFinal(ciphertext)
            plaintext = decoded
            val body = json.parseToJsonElement(String(decoded,StandardCharsets.UTF_8)) as? JsonObject ?: return null
            if (body.keys != setOf("provider","key") || body.values.any { it !is JsonPrimitive || !it.isString }) return null
            if ((body["provider"] as? JsonPrimitive)?.contentOrNull != target.id) return null
            val value = (body["key"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
            value.takeIf { it.isNotEmpty() && it.length <= 1024 && it.all { c -> c.code in 33..126 } }
        } catch (_: Exception) { null } finally { plaintext?.fill(0); revoke() }
    }
    @Synchronized fun acceptReply(currentOwner: AskKeyOwner?, nowMs: Long, approvedOnTv: Boolean, reply: String): String? {
        if (!active(currentOwner,nowMs) || !approvedOnTv) return null
        val parts = reply.takeIf { it.length <= ASK_PAIRING_MAX_REPLY }?.split('.')
        if (parts == null || parts.size != 4 || parts[0] != "dp1" || parts[1] != sessionId ||
            parts[2].length != 24 || parts[3].length !in 34..(ASK_PAIRING_MAX_REPLY-64)) { revoke(); return null }
        val nonce = parts[2].pairingBytes()
        val sealed = parts[3].pairingBytes()
        if (nonce == null || sealed == null) { nonce?.fill(0); sealed?.fill(0); revoke(); return null }
        return try { accept(currentOwner,nowMs,true,sessionId,nonce,sealed) }
        finally { nonce.fill(0); sealed.fill(0); revoke() }
    }
    @Synchronized fun revoke() { closed = true; secret.fill(0) }
    companion object {
        internal const val TTL_MS = 120_000L
        fun issue(owner: AskKeyOwner, target: CredentialPairingTarget, nowMs: Long): CredentialPairingSession? {
            if (owner.profileId <= 0 || nowMs < 0L) return null
            return CredentialPairingSession(owner,target,nowMs,newAskPhoneToken(),ByteArray(32).also(SecureRandom()::nextBytes))
        }
    }
}
