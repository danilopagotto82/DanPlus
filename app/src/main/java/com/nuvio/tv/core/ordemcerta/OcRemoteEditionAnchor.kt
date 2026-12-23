package com.nuvio.tv.core.ordemcerta

import android.content.Context
import com.nuvio.tv.core.network.PrivateAdapterHttp
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.security.PublicKey
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.nuvio.tv.core.ordemcerta.OcVersionedEditionPolicy as P

/** Bound to an enrolled installation, current grant and one scope. Never provision on read. */
internal class OcRemoteEditionAnchor(
    private val grant: OcCompactOAuthGrant,
    private val installation: String,
    private val expectedScope: String
) : OcEditionAnchor {
    init { require(ocCompactDigestPattern.matches(installation) && ocCompactDigestPattern.matches(expectedScope)) }
    private data class State(val revision: Long, val pointer: OcEditionAnchor.Pointer?, val floor: P.Floor?)
    private var last: State? = null

    private suspend fun exchange(request: Request): ByteArray {
        currentCoroutineContext().ensureActive()
        check(grant.current())
        val authorized = requireNotNull(grant.authorizeEditionAnchor(request))
        val response = PrivateAdapterHttp.exchangeBytes(PrivateAdapterHttp.call(authorized), 2048)
            ?: throw java.io.IOException("Anchor unavailable")
        currentCoroutineContext().ensureActive()
        check(grant.current() && android.os.SystemClock.elapsedRealtime() < grant.expiresAt())
        if (response.code == 409) throw OcAnchorConflict()
        if (response.code >= 500 || response.code == 429) throw java.io.IOException("Anchor unavailable")
        check(response.code == 200)
        return requireNotNull(response.body)
    }

    private fun url(path: String) =
        requireNotNull(OcCompactRemoteBinding.origin.resolve(OC_COMPACT_FAMILY_PATH + "/" + path))

    override suspend fun read(scopeId: String): OcEditionAnchor.Pointer? {
        require(scopeId == expectedScope)
        last = null
        val u = url("anchor").newBuilder().addQueryParameter("scope", scopeId)
            .addQueryParameter("installation", installation).build()
        val state = parseState(exchange(Request.Builder().url(u).get().header("Accept","application/json").build()))
        last = state
        return state.pointer
    }

    override fun verifyFloor(floor: P.Floor?) {
        require(checkNotNull(last).floor == floor)
    }

    override suspend fun commit(scopeId: String, expected: OcEditionAnchor.Pointer?,
        next: OcEditionAnchor.Pointer, floor: P.Floor): Boolean {
        require(scopeId == expectedScope)
        val previous = checkNotNull(last)
        require(previous.pointer == expected && next.slot in 0..1 && expected?.slot != next.slot &&
            previous.revision < 9_007_199_254_740_991L && ocCompactDigestPattern.matches(next.digest))
        require(floor.seq > 0 && ocCompactDigestPattern.matches(floor.identity))
        previous.floor?.let { require(floor.seq > it.seq || floor == it) }
        val body = listOf("OC-ANCHOR-COMMIT-V1",scopeId,installation,previous.revision.toString(),
            expected?.slot?.toString() ?: "-",expected?.digest ?: "-",next.slot.toString(),next.digest,
            floor.seq.toString(),floor.identity,floor.status.name,"").joinToString("\n")
        // Invalidate before sending: failure or uncertain response requires a fresh read.
        last = null
        val r = exchange(Request.Builder().url(url("anchor/commit")).header("Accept","application/json")
            .post(body.toRequestBody("text/plain; charset=utf-8".toMediaType())).build())
        require(r.toString(Charsets.US_ASCII) == """{"committed":true}""")
        last = State(previous.revision + 1, next, floor)
        return true
    }

    private fun parseState(raw: ByteArray): State {
        require(raw.size in 1..2048 && raw.all { (it.toInt() and 255) in 32..126 })
        fun integer(reader: JsonReader): Long {
            require(reader.peek() == JsonToken.NUMBER)
            val s = reader.nextString()
            return requireNotNull(s.toLongOrNull()).also { require(it in 0..9_007_199_254_740_991L && it.toString() == s) }
        }
        fun str(reader: JsonReader): String {
            require(reader.peek() == JsonToken.STRING)
            return reader.nextString()
        }
        fun fields(reader: JsonReader, expected: Set<String>, handle: (String) -> Unit) {
            val seen = mutableSetOf<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                require(name in expected && seen.add(name))
                handle(name)
            }
            reader.endObject()
            require(seen == expected)
        }
        JsonReader(StringReader(raw.toString(Charsets.US_ASCII))).use { reader ->
            reader.isLenient = false
            var rev = -1L
            var p: OcEditionAnchor.Pointer? = null
            var f: P.Floor? = null
            fields(reader,setOf("schema","revision","pointer","floor")) { name ->
                when(name) {
                    "schema" -> require(integer(reader) == 1L)
                    "revision" -> rev = integer(reader)
                    "pointer" -> if (reader.peek() == JsonToken.NULL) reader.nextNull() else {
                        var slot = -1L; var digest = ""
                        fields(reader,setOf("slot","digest")) { k ->
                            if (k == "slot") slot = integer(reader) else digest = str(reader)
                        }
                        require(slot in 0L..1L && ocCompactDigestPattern.matches(digest))
                        p = OcEditionAnchor.Pointer(slot.toInt(),digest)
                    }
                    "floor" -> if (reader.peek() == JsonToken.NULL) reader.nextNull() else {
                        var seq = -1L; var identity = ""; var status = ""
                        fields(reader,setOf("seq","identity","status")) { k ->
                            when(k) { "seq" -> seq = integer(reader); "identity" -> identity = str(reader); else -> status = str(reader) }
                        }
                        require(seq > 0 && ocCompactDigestPattern.matches(identity))
                        f = P.Floor(seq, identity, P.Status.valueOf(status))
                    }
                }
            }
            require(reader.peek() == JsonToken.END_DOCUMENT)
            require((rev == 0L && p == null && f == null) || (rev > 0 && p != null && f != null))
            return State(rev,p,f)
        }
    }
}

/** Creates a grant/installation-bound transport. The enrollment supplies a stable,
 * server-registered installation ID and approved issuer key. Never invent these. */
internal object OcEditionBridgeFactory {
    class Bound(val transport: OcVersionedTransport, val scope: String)
    fun create(context: Context, grant: OcCompactOAuthGrant, profileScope: String,
        installation: String, channel: String, pinned: PublicKey): Bound {
        require(OcCompactRemoteBinding.homologated)
        require(ocCompactDigestPattern.matches(installation) && profileScope.isNotBlank())
        val scoped = "oc-install-v1|" + installation + "|" + profileScope
        val id = P.digest(("OC-EDITION-V1\n" + channel + "\n" + scoped).encodeToByteArray())
        // Keys have already been provisioned after explicit server enrollment.
        OcEditionMacKeys.existing(id)
        val anchor = OcRemoteEditionAnchor(grant,installation,id)
        val store = OcEditionStore(anchor,OcAndroidEditionSlots(context.noBackupFilesDir),OcEditionMacKeys::existing)
        return Bound(OcVersionedTransport(store,channel,pinned,OcHttpsEditionExchangeFactory(installation,id)),scoped)
    }
}
