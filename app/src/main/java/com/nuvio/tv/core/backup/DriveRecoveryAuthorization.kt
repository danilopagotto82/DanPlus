package com.nuvio.tv.core.backup

import java.security.MessageDigest

internal const val DRIVE_RECOVERY_PURPOSE = "danplus-owner-recovery-v1"
internal const val DRIVE_RECOVERY_OAUTH_SCOPE = "https://www.googleapis.com/auth/drive.file"

internal enum class DriveRecoveryRole { PUBLISHER, RECEIVER }

/** Verified by the identity, device and OAuth adapters, without consulting local profiles. */
internal data class DriveRecoveryIdentity(
    val actor: String,
    val owner: String,
    val googleAccount: String,
    val oauthClient: String,
    val oauthScope: String,
    val device: String
)

internal data class DriveRecoveryConsent(
    val purpose: String,
    val identity: DriveRecoveryIdentity,
    val profiles: Set<String>,
    val role: DriveRecoveryRole,
    val publisherDevice: String,
    val expiresAtMs: Long
) {
    // Both devices consent to the same complete scope. Device and role belong to the
    // authorization, while the namespace is shared by the authorized installations.
    val namespace: String get() = recoveryDigest(
        (listOf(DRIVE_RECOVERY_PURPOSE, identity.owner, identity.googleAccount, identity.oauthClient) + profiles.sorted())
            .joinToString("") { "${it.length}:$it" }
    )
}

internal class DriveRecoveryAccess(
    private val receipt: String,
    private val currentIdentity: suspend () -> DriveRecoveryIdentity?,
    private val verifyReceipt: suspend (String) -> DriveRecoveryConsent?,
    private val now: () -> Long
) {
    suspend fun authorize(role: DriveRecoveryRole): DriveRecoveryConsent {
        require(receipt.matches(Regex("[A-Za-z0-9_-]{43}")))
        val consent = requireNotNull(verifyReceipt(receipt))
        val identity = requireNotNull(currentIdentity())
        require(consent.purpose == DRIVE_RECOVERY_PURPOSE && consent.role == role && consent.expiresAtMs > now())
        require(identity == consent.identity && identity.actor == identity.owner && identity.oauthScope == DRIVE_RECOVERY_OAUTH_SCOPE)
        require(listOf(identity.owner, identity.googleAccount, identity.oauthClient, identity.device, consent.publisherDevice).all {
            it.isNotBlank() && it.length <= 1024
        })
        require((role == DriveRecoveryRole.PUBLISHER) == (identity.device == consent.publisherDevice))
        require(consent.profiles.size in 1..32 && consent.profiles.all { it.isNotBlank() && it.length <= 256 })
        return consent.copy(profiles = consent.profiles.toSet())
    }
}

internal val recoveryRevisionId = Regex("[0-9a-f]{64}")

internal fun recoveryDigest(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
