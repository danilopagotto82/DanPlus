package com.nuvio.tv.core.backup

/** The transport must detect ambiguous heads and restrict every operation to the verified grant. */
internal interface DriveRecoveryReader {
    suspend fun head(consent: DriveRecoveryConsent): String?
    suspend fun read(consent: DriveRecoveryConsent, revision: String): String
}

internal interface DriveRecoveryWriter : DriveRecoveryReader {
    /** Creates an immutable candidate that discovery will ignore until it is confirmed. */
    suspend fun create(consent: DriveRecoveryConsent, expectedHead: String?, revision: String, envelope: String)

    /** Advances the discoverable head atomically only if the expected head still matches. */
    suspend fun confirm(consent: DriveRecoveryConsent, expectedHead: String?, revision: String)
}

internal class DriveRecoveryPublisher(
    private val access: DriveRecoveryAccess,
    private val transport: DriveRecoveryWriter,
    private val source: DriveRecoverySource,
    private val now: () -> Long
) {
    /** The caller supplies the observed head for initial, explicit or retried publication. */
    suspend fun publish(expectedHead: String?, pin: String): String {
        val consent = access.authorize(DriveRecoveryRole.PUBLISHER)
        check(transport.head(consent) == expectedHead)
        val image = DriveRecoverySnapshots.capture(source, consent)
        val previous = expectedHead?.let {
            DriveRecoverySnapshots.open(transport.read(consent, it), it, consent, pin)
        }
        check(access.authorize(DriveRecoveryRole.PUBLISHER) == consent)
        if (previous != null && previous.image == image) {
            check(transport.head(consent) == expectedHead)
            return checkNotNull(expectedHead)
        }
        val snapshot = DriveRecoverySnapshot(consent.namespace, consent.identity.device, expectedHead, now(), image)
        val envelope = DriveRecoverySnapshots.seal(snapshot, consent, pin)
        val id = recoveryDigest(envelope)
        check(access.authorize(DriveRecoveryRole.PUBLISHER) == consent)
        transport.create(consent, expectedHead, id, envelope)
        check(transport.read(consent, id) == envelope)
        check(access.authorize(DriveRecoveryRole.PUBLISHER) == consent)
        transport.confirm(consent, expectedHead, id)
        return id
    }
}
