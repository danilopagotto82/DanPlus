package com.nuvio.tv.core.ordemcerta

import android.content.Context
import android.content.RestrictionsManager
import android.os.SystemClock
import android.util.Base64
import com.nuvio.tv.core.network.PrivateAdapterHttp
import java.security.KeyFactory
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Mac
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.nuvio.tv.core.ordemcerta.OcVersionedEditionPolicy as P

/** Only the managed application configuration supplies the installation and pin.
 * No URL, identity, grant or trust key is accepted from an edition response. */
internal data class OcEditionEnrollment(val installation: String, val channel: String, val spki: String) {
    companion object {
        fun configured(context: Context): OcEditionEnrollment? {
            val service = context.getSystemService(Context.RESTRICTIONS_SERVICE) as? RestrictionsManager
                ?: return null
            val values = service.applicationRestrictions ?: return null
            if (listOf("oc_installation","oc_edition_channel","oc_edition_public_spki").none(values::containsKey))
                return null
            return OcEditionEnrollment(requireNotNull(values.getString("oc_installation")),
                requireNotNull(values.getString("oc_edition_channel")),
                requireNotNull(values.getString("oc_edition_public_spki")))
        }
    }

    suspend fun bind(context: Context, grant: OcCompactOAuthGrant, profile: String,
        explicit: Boolean): OcEditionBridgeFactory.Bound {
        require(OcCompactRemoteBinding.homologated && ocCompactDigestPattern.matches(installation))
        require(channel.matches(Regex("[a-z0-9-]{1,40}")) && spki.length in 1..256)
        val der = Base64.decode(spki, Base64.NO_WRAP)
        require(Base64.encodeToString(der, Base64.NO_WRAP) == spki)
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der)) as ECPublicKey
        require(key.encoded.contentEquals(der) && key.params.curve.field.fieldSize == 256 &&
            key.params.order.toString(16) == "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551")
        val id = P.digest("OC-EDITION-V1\n$channel\noc-install-v1|$installation|$profile".encodeToByteArray())
        val job = currentCoroutineContext()
        fun live(): Boolean {
            job.ensureActive()
            return grant.current() && SystemClock.elapsedRealtime() < grant.expiresAt() && configured(context) == this
        }
        suspend fun exchange(commitment: String? = null): String? {
            check(live())
            val endpoint = requireNotNull(OcCompactRemoteBinding.origin.resolve("$OC_COMPACT_FAMILY_PATH/enrollment"))
            val builder = Request.Builder().url(endpoint).header("Accept","application/json")
                .header("X-OC-Installation",installation).header("X-OC-Scope",id)
            if (commitment != null) builder.post(commitment.toRequestBody("text/plain; charset=utf-8".toMediaType()))
            val request = requireNotNull(grant.authorizeEditionAnchor(builder.build()))
            val response = PrivateAdapterHttp.exchangeBytes(PrivateAdapterHttp.call(request), 128)
            check(live())
            if (response == null || response.code >= 500 || response.code == 429 ||
                (commitment != null && response.code == 409)) return null
            check(response.code == 200)
            val raw = response.body?.toString(Charsets.US_ASCII) ?: return null
            return requireNotNull(Regex("""\{"registration":"(fresh|[a-f0-9]{64})"\}""").matchEntire(raw)).groupValues[1]
        }
        suspend fun readRegistration(): String {
            var backoff = 5_000L
            while (true) {
                check(grant.ensureFresh() && live())
                exchange()?.let { return it }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(120_000L)
            }
        }
        val registration = readRegistration()
        val macKey = if (registration == "fresh") {
            check(explicit && live())
            OcEditionMacKeys.forEnrollment(id, ::live)
        } else OcEditionMacKeys.existing(id)
        // Only a domain-separated commitment leaves AndroidKeyStore. A changed
        // pin, replaced key or restored installation cannot reopen the record.
        val commitment = P.digest(Mac.getInstance("HmacSHA256").run {
            init(macKey)
            doFinal("OC-ENROLL-V1\n$id\n$spki".encodeToByteArray())
        })
        // Never repeat a POST after a timeout. Resolve its outcome by GET.
        val confirmed = if (registration == "fresh") exchange(commitment) ?: readRegistration() else registration
        check(confirmed == commitment && live())
        return OcEditionBridgeFactory.create(context,grant,profile,installation,channel,key)
    }
}
