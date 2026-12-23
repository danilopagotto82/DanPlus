package com.nuvio.tv.core.ordemcerta

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Non-exportable keys, distinct per installation/edition scope.
 * This does NOT claim hardware rollback resistance. The independent remote
 * anchor remains authoritative. Key loss must never be treated as first use. */
internal object OcEditionMacKeys {
    private fun alias(scopeId: String): String {
        require(ocCompactDigestPattern.matches(scopeId))
        return "com.danplus.oc.edition.mac.v1." + scopeId
    }
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    @Synchronized fun existing(scopeId: String): SecretKey =
        requireNotNull(store().getKey(alias(scopeId), null) as? SecretKey)
    // An interrupted explicit enrollment may already have created the key.
    // Never replace it, including when the existing alias is unusable.
    @Synchronized fun forEnrollment(scopeId: String, authorizedFresh: () -> Boolean): SecretKey {
        require(authorizedFresh())
        return if (store().containsAlias(alias(scopeId))) existing(scopeId)
        else provisionFresh(scopeId, authorizedFresh)
    }
    @Synchronized fun provisionFresh(scopeId: String, authorizedFresh: () -> Boolean): SecretKey {
        require(authorizedFresh())
        val name = alias(scopeId)
        require(!store().containsAlias(name))
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setKeySize(256).setDigests(KeyProperties.DIGEST_SHA256).build())
            generateKey()
        }
        require(authorizedFresh() && key.encoded == null)
        return key
    }
}
