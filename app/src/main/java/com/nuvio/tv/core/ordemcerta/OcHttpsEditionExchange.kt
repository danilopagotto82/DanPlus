package com.nuvio.tv.core.ordemcerta

import android.util.Base64
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.nuvio.tv.core.network.PrivateAdapterHttp
import java.io.IOException
import java.io.StringReader
import okhttp3.Request

internal class OcHttpsEditionExchangeFactory(
    private val installation: String, private val scopeId: String
) : OcEditionExchangeFactory {
    override fun bind(grant: OcCompactOAuthGrant, scope: String, channel: String): OcEditionExchange {
        require(scope.isNotBlank() && channel.matches(Regex("[a-z0-9-]{1,40}")))
        require(OcVersionedEditionPolicy.digest("OC-EDITION-V1\n$channel\n$scope".encodeToByteArray()) == scopeId)
        return object : OcEditionExchange {
            private suspend fun request(path: String, limit: Int, edition: OcVersionedEditionPolicy.Head? = null,
                conditional: String? = null): PrivateAdapterHttp.Bytes {
                if (!grant.current()) return PrivateAdapterHttp.Bytes(403, okhttp3.Headers.Builder().build(), null)
                val url = requireNotNull(OcCompactRemoteBinding.origin.resolve(OC_COMPACT_FAMILY_PATH + "/" + path))
                    .newBuilder().apply { if (edition != null) addQueryParameter("edition", edition.manifest) }.build()
                val b = Request.Builder().url(url).header("Accept", "application/json")
                    .header("X-OC-Installation", installation).header("X-OC-Scope", scopeId)
                if (edition != null) b.header("X-OC-Floor", edition.identity())
                conditional?.let {
                    require(it.matches(Regex("[a-f0-9]{64}")))
                    b.header("If-None-Match", "\"" + it + "\"")
                }
                val authorized = grant.authorizeVersionedRead(b.build())
                    ?: return PrivateAdapterHttp.Bytes(403, okhttp3.Headers.Builder().build(), null)
                return PrivateAdapterHttp.exchangeBytes(PrivateAdapterHttp.call(authorized), limit)
                    ?: throw IOException("Edition exchange unavailable")
            }
            override suspend fun head(): OcEditionExchange.Reply<OcEditionExchange.Envelope> {
                val r = request("head", 2048)
                if (r.code != 200) return OcEditionExchange.Reply(r.code)
                val envelope = parseHeadEnvelope(r.body ?: return OcEditionExchange.Reply(503))
                    ?: return OcEditionExchange.Reply(503)
                return OcEditionExchange.Reply(200, envelope)
            }
            private fun part(r: PrivateAdapterHttp.Bytes): OcEditionExchange.Reply<OcEditionExchange.Part> {
                if (r.code !in setOf(200,304)) return OcEditionExchange.Reply(r.code)
                fun one(name: String) = r.headers.values(name).singleOrNull()
                val manifest = one("x-oc-manifest-sha256") ?: return OcEditionExchange.Reply(503)
                val snapshot = one("x-oc-snapshot") ?: return OcEditionExchange.Reply(503)
                val etag = one("etag") ?: return OcEditionExchange.Reply(503)
                val until = one("x-oc-authorization-expires-ms")?.let(::positive)
                    ?: return OcEditionExchange.Reply(503)
                if (r.code == 200 && r.body == null || r.code == 304 && r.body != null)
                    return OcEditionExchange.Reply(503)
                return OcEditionExchange.Reply(r.code, OcEditionExchange.Part(r.body, manifest, snapshot, etag, until))
            }
            override suspend fun manifest(head: OcVersionedEditionPolicy.Head,
                conditionalDigest: String?): OcEditionExchange.Reply<OcEditionExchange.Part> =
                part(request("edition-manifest", OC_COMPACT_MANIFEST_LIMIT, head, conditionalDigest))
            override suspend fun snapshot(head: OcVersionedEditionPolicy.Head): OcEditionExchange.Reply<OcEditionExchange.Part> =
                part(request("edition-snapshot", OC_COMPACT_PRIVATE_SNAPSHOT_LIMIT, head))
        }
    }
    companion object {
        private fun positive(s: String): Long? = s.toLongOrNull()?.takeIf { it > 0 && it.toString() == s }
        private fun decode(s: String, max: Int): ByteArray {
            require(s.length in 1..(max * 2) && s.matches(Regex("[A-Za-z0-9_-]+")))
            val flags = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
            val result = Base64.decode(s, flags)
            require(result.size in 1..max && Base64.encodeToString(result, flags) == s)
            return result
        }
        internal fun parseHeadEnvelope(raw: ByteArray): OcEditionExchange.Envelope? = try {
            require(raw.size in 1..2048 && raw.all { (it.toInt() and 255) in 32..126 })
            val values = mutableMapOf<String,String>()
            JsonReader(StringReader(raw.toString(Charsets.US_ASCII))).use { reader ->
                reader.isLenient = false
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(key in setOf("canonical","signature","serverNow","authorizedUntil") && key !in values)
                    require(reader.peek() == if (key == "canonical" || key == "signature") JsonToken.STRING else JsonToken.NUMBER)
                    values[key] = reader.nextString()
                }
                reader.endObject()
                require(reader.peek() == JsonToken.END_DOCUMENT && values.size == 4)
            }
            val canonical = decode(values.getValue("canonical"),512)
            val signature = decode(values.getValue("signature"),80)
            val now = requireNotNull(positive(values.getValue("serverNow")))
            val until = requireNotNull(positive(values.getValue("authorizedUntil")))
            require(until > now && until - now <= 300_000L)
            OcEditionExchange.Envelope(canonical, signature, now, until)
        } catch (_: Exception) { null }
    }
}
