package com.nuvio.tv.core.backup

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature

/** The backend must enroll the public key during the owner's authenticated pairing flow. */
internal class AndroidDriveRecoveryDeviceProof {
    fun publicKeyForEnrollment(): ByteArray = synchronized(lock) {
        val store = keyStore()
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                    .build())
            }.generateKeyPair()
        }
        checkNotNull(keyStore().getCertificate(ALIAS)).publicKey.encoded
    }

    fun sign(message: ByteArray): ByteArray {
        val key = checkNotNull(keyStore().getKey(ALIAS, null) as? PrivateKey)
        return Signature.getInstance("SHA256withRSA").run {
            initSign(key)
            update(message)
            sign()
        }
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private companion object {
        const val ALIAS = "danplus_drive_recovery_device_v1"
        val lock = Any()
    }
}
