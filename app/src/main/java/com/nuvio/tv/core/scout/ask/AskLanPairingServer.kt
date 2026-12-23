package com.nuvio.tv.core.scout.ask

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.Inet4Address
import java.security.MessageDigest
import java.security.SecureRandom

/** Arc-style temporary LAN transport, adapted for DanPlus; no external relay or account bearer.
 * Reference: ysosrs123/NuvioTV-Fork @ 0a1a5770, GPL-3.0. DanPlus adaptations 2026-12-20.
 * The local HTTP document is not TLS-authenticated; use only on a trusted home LAN.
 * The request carries AES-GCM ciphertext, never a raw provider key.
 */
internal object AskLanAddress {
    private fun parse(value: String): Long? {
        val parts = value.split('.')
        if (parts.size != 4) return null
        var result = 0L
        for (part in parts) {
            val number = part.toIntOrNull() ?: return null
            if (number !in 0..255 || number.toString() != part) return null
            result = (result shl 8) or number.toLong()
        }
        return result
    }
    fun privateIpv4(value: String): Boolean {
        val n = parse(value) ?: return false
        return (n ushr 24) == 10L || (n ushr 20) == 0xAC1L || (n ushr 16) == 0xC0A8L
    }
    fun sameSubnet(ip: String, peer: String, prefix: Int): Boolean {
        if (prefix !in 1..32 || !privateIpv4(ip) || !privateIpv4(peer)) return false
        val a = parse(ip) ?: return false
        val b = parse(peer) ?: return false
        return (a ushr (32-prefix)) == (b ushr (32-prefix))
    }
}

internal class AskLanPairingServer private constructor(
    private val address: String,
    private val prefix: Int,
    private val sessionId: String,
    private val target: CredentialPairingTarget,
    private val deadlineMs: Long,
    private val pages: Map<String, Pair<String,String>>,
    private val write: ByteArray
) : NanoHTTPD(address, 0) {
    private var accepted = false
    private var closed = false
    private var pending: String? = null
    private var pendingPrompt: String? = null
    private val json = Json { ignoreUnknownKeys = false }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private fun active() = !closed && SystemClock.elapsedRealtime() < deadlineMs

    fun qr(offer: AskPhonePairingOffer): String? = offer.asCredentialOffer()?.let { qr(it) }

    @Synchronized fun promptQr(offer: AskPhonePairingOffer): String? {
        if (!active() || offer.sessionId != sessionId || listeningPort <= 0) return null
        return "http://$address:$listeningPort/#dp2prompt.$sessionId.${write.hex()}"
    }

    @Synchronized fun qr(offer: CredentialPairingOffer): String? {
        if (!active() || offer.sessionId != sessionId || offer.target != target || offer.keyMaterial.size != 32 || listeningPort <= 0) return null
        return "http://$address:$listeningPort/#dp2.$sessionId.${offer.target.id}.${offer.keyMaterial.hex()}.${write.hex()}"
    }
    @Synchronized fun take(): String? {
        if (!active()) return null
        return pending.also { pending = null }
    }
    @Synchronized fun takePrompt(): String? {
        if (!active()) return null
        return pendingPrompt.also { pendingPrompt = null }
    }
    fun closeLocal() {
        synchronized(this) { closed = true; pending = null; pendingPrompt = null; write.fill(0) }
        runCatching { stop() }
    }
    @Synchronized private fun submitPrompt(id: String, capability: String, prompt: String): Boolean {
        if (!active() || id != sessionId || capability.length != 64) return false
        val expectedCap = write.hex()
        if (expectedCap.any { it != '0' } &&
            !MessageDigest.isEqual(expectedCap.toByteArray(Charsets.US_ASCII), capability.toByteArray(Charsets.US_ASCII))) return false
        val cleaned = prompt.trim().take(ASK_MAX_QUESTION)
        if (cleaned.isEmpty()) return false
        pendingPrompt = cleaned
        return true
    }
    @Synchronized private fun submit(id: String, capability: String, reply: String): Boolean {
        if (!active() || accepted || id != sessionId || capability.length != 64) return false
        if (!MessageDigest.isEqual(write.hex().toByteArray(Charsets.US_ASCII), capability.toByteArray(Charsets.US_ASCII))) return false
        val parts = reply.split('.')
        if (reply.length > ASK_PAIRING_MAX_REPLY || parts.size != 4 || parts[0] != "dp1" || parts[1] != sessionId ||
            !parts[2].matches(Regex("[0-9a-f]{24}")) || !parts[3].matches(Regex("(?:[0-9a-f]{2}){17,}"))) return false
        accepted = true
        write.fill(0)
        pending = reply
        return true
    }

    override fun serve(session: IHTTPSession): Response {
        val host = "$address:$listeningPort"
        if (!synchronized(this) { active() } || session.headers["host"] != host ||
            !AskLanAddress.sameSubnet(address, session.remoteIpAddress, prefix) ||
            !session.queryParameterString.isNullOrEmpty()) return deny()
        if (session.method == Method.GET) {
            val asset = pages[session.uri] ?: return deny()
            return secured(Response.Status.OK, asset.first, asset.second)
        }
        if (session.method == Method.POST && session.uri == "/api/prompt") {
            if (session.headers["origin"] != "http://$host" ||
                session.headers["content-type"] != "application/json" ||
                session.headers.containsKey("transfer-encoding")) return deny()
            val length = session.headers["content-length"]?.toIntOrNull() ?: return deny()
            if (length !in 1..8192) return deny()
            val bytes = ByteArray(length)
            return try {
                var offset = 0
                while (offset < length) {
                    val n = session.inputStream.read(bytes, offset, length - offset)
                    if (n <= 0) return deny()
                    offset += n
                }
                val body = json.parseToJsonElement(String(bytes, Charsets.UTF_8)) as? JsonObject ?: return deny()
                if (body.keys != setOf("id", "write", "prompt") || body.values.any { it !is JsonPrimitive || !it.isString }) return deny()
                val id = (body["id"] as JsonPrimitive).contentOrNull ?: return deny()
                val cap = (body["write"] as JsonPrimitive).contentOrNull ?: return deny()
                val prompt = (body["prompt"] as JsonPrimitive).contentOrNull ?: return deny()
                if (submitPrompt(id, cap, prompt)) secured(Response.Status.OK, "application/json", "{}") else deny()
            } catch (_: Exception) { deny() } finally { bytes.fill(0) }
        }
        if (session.method != Method.POST || session.uri != "/api/submit" ||
            session.headers["origin"] != "http://$host" ||
            session.headers["content-type"] != "application/json" ||
            session.headers.containsKey("transfer-encoding")) return deny()
        val length = session.headers["content-length"]?.toIntOrNull() ?: return deny()
        if (length !in 1..8192) return deny()
        val bytes = ByteArray(length)
        return try {
            var offset = 0
            while (offset < length) {
                val n = session.inputStream.read(bytes,offset,length-offset)
                if (n <= 0) return deny()
                offset += n
            }
            val body = json.parseToJsonElement(String(bytes, Charsets.UTF_8)) as? JsonObject ?: return deny()
            if (body.keys != setOf("id","write","reply") || body.values.any { it !is JsonPrimitive || !it.isString }) return deny()
            val id = (body["id"] as JsonPrimitive).contentOrNull ?: return deny()
            val cap = (body["write"] as JsonPrimitive).contentOrNull ?: return deny()
            val reply = (body["reply"] as JsonPrimitive).contentOrNull ?: return deny()
            if (submit(id,cap,reply)) secured(Response.Status.OK,"application/json","{}") else deny()
        } catch (_: Exception) { deny() } finally { bytes.fill(0) }
    }
    private fun deny() = secured(Response.Status.FORBIDDEN,"text/plain","Unavailable")
    private fun secured(status: Response.Status, mime: String, body: String): Response =
        newFixedLengthResponse(status,mime,body).apply {
            addHeader("Connection","close")
            addHeader("Cache-Control","no-store")
            addHeader("Referrer-Policy","no-referrer")
            addHeader("X-Content-Type-Options","nosniff")
            addHeader("X-Frame-Options","DENY")
            addHeader("Content-Security-Policy","default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'")
        }
    companion object {
        fun startLocal(context: Context, offer: AskPhonePairingOffer, deadlineMs: Long): AskLanPairingServer? =
            offer.asCredentialOffer()?.let { startLocal(context,it,deadlineMs) }

        fun startLocal(context: Context, offer: CredentialPairingOffer, deadlineMs: Long): AskLanPairingServer? {
            if (SystemClock.elapsedRealtime() >= deadlineMs || offer.keyMaterial.size != 32) return null
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            val net = cm.activeNetwork ?: return null
            val caps = cm.getNetworkCapabilities(net) ?: return null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) return null
            val address = cm.getLinkProperties(net)?.linkAddresses?.firstOrNull {
                it.address is Inet4Address && AskLanAddress.privateIpv4(it.address.hostAddress.orEmpty()) && it.prefixLength in 1..32
            } ?: return null
            val ip = address.address.hostAddress ?: return null
            val files = mapOf("/" to ("index.html" to "text/html; charset=utf-8"),
                "/lan.js" to ("lan.js" to "text/javascript; charset=utf-8"),
                "/sjcl.js" to ("sjcl.js" to "text/javascript; charset=utf-8"),
                "/style.css" to ("style.css" to "text/css; charset=utf-8"))
            val pages = try { files.mapValues { (_, f) ->
                f.second to context.assets.open("ask_lan/"+f.first).bufferedReader(Charsets.UTF_8).use { it.readText() }
            } } catch (_: Exception) { return null }
            val server = AskLanPairingServer(ip,address.prefixLength,offer.sessionId,offer.target,deadlineMs,pages,
                ByteArray(32).also(SecureRandom()::nextBytes))
            return try { server.start(3000,false); server } catch (_: Exception) { server.closeLocal(); null }
        }
    }
}
