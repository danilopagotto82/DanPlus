package com.nuvio.tv.core.danexus

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.nuvio.tv.core.scout.ask.AskLanAddress
import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.Inet4Address

internal const val DANPLUS_REMOTE_PLAY_PORT = 8976

internal data class RemotePlayCommand(
    val mediaId: String,
    val mediaType: String,
    val title: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val autoPlay: Boolean = true
)

internal object RemotePlayPayloadParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val validId = Regex("^(?:tt[0-9]{5,12}|tmdb:[1-9][0-9]{0,8})$")

    fun parse(raw: String): RemotePlayCommand? {
        if (raw.length > 2048) return null
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val mediaId = (obj["mediaId"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val rawType = (obj["mediaType"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase().orEmpty()
        val mediaType = when (rawType) {
            "movie", "movies", "film" -> "movie"
            "series", "tv", "show" -> "series"
            else -> return null
        }
        if (!validId.matches(mediaId)) return null
        val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(160)?.takeIf { it.isNotEmpty() }
        val season = (obj["season"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..200 }
        val episode = (obj["episode"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..9999 }
        val autoPlay = (obj["autoPlay"] as? JsonPrimitive)?.booleanOrNull ?: true
        return RemotePlayCommand(
            mediaId = mediaId,
            mediaType = mediaType,
            title = title,
            season = if (mediaType == "series") season else null,
            episode = if (mediaType == "series") episode else null,
            autoPlay = autoPlay
        )
    }
}

/**
 * Fase 1 local LAN receiver for DanPlus Mobile -> DanPlus TV.
 * Active only while DanPlus TV is open; strictly restricted to the same private home subnet.
 */
internal class DanPlusRemotePlayServer private constructor(
    private val address: String,
    private val prefix: Int,
    private val onCommand: (RemotePlayCommand) -> Unit
) : NanoHTTPD(address, DANPLUS_REMOTE_PLAY_PORT) {

    @Volatile
    private var closed = false

    fun localAddress(): String = "http://$address:$listeningPort"

    fun closeLocal() {
        closed = true
        runCatching { stop() }
    }

    override fun serve(session: IHTTPSession): Response {
        if (closed || !AskLanAddress.sameSubnet(address, session.remoteIpAddress, prefix)) {
            return response(Response.Status.FORBIDDEN, """{"ok":false,"error":"forbidden"}""")
        }
        if (session.method == Method.GET && session.uri == "/api/ping") {
            return response(Response.Status.OK, """{"ok":true,"app":"danplus-tv","ready":true}""")
        }
        if (session.method == Method.POST && session.uri == "/api/remote-play") {
            if (session.headers.containsKey("transfer-encoding")) {
                return response(Response.Status.BAD_REQUEST, """{"ok":false,"error":"invalid_transfer"}""")
            }
            val length = session.headers["content-length"]?.toIntOrNull()
                ?: return response(Response.Status.BAD_REQUEST, """{"ok":false,"error":"missing_length"}""")
            if (length !in 1..2048) {
                return response(Response.Status.BAD_REQUEST, """{"ok":false,"error":"invalid_length"}""")
            }
            val bytes = ByteArray(length)
            return try {
                var offset = 0
                while (offset < length) {
                    val n = session.inputStream.read(bytes, offset, length - offset)
                    if (n <= 0) return response(Response.Status.BAD_REQUEST, """{"ok":false,"error":"eof"}""")
                    offset += n
                }
                val command = RemotePlayPayloadParser.parse(String(bytes, Charsets.UTF_8))
                    ?: return response(Response.Status.BAD_REQUEST, """{"ok":false,"error":"invalid_payload"}""")
                onCommand(command)
                response(Response.Status.OK, """{"ok":true,"accepted":true}""")
            } catch (_: Exception) {
                response(Response.Status.BAD_REQUEST, """{"ok":false,"error":"parse_error"}""")
            }
        }
        return response(Response.Status.NOT_FOUND, """{"ok":false,"error":"not_found"}""")
    }

    private fun response(status: Response.Status, jsonBody: String): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", jsonBody).apply {
            addHeader("Connection", "close")
            addHeader("Cache-Control", "no-store")
            addHeader("X-Content-Type-Options", "nosniff")
        }

    companion object {
        fun startLocal(
            context: Context,
            onCommand: (RemotePlayCommand) -> Unit
        ): DanPlusRemotePlayServer? {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            val net = cm.activeNetwork ?: return null
            val caps = cm.getNetworkCapabilities(net) ?: return null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            ) return null
            val linkAddress = cm.getLinkProperties(net)?.linkAddresses?.firstOrNull {
                it.address is Inet4Address &&
                    AskLanAddress.privateIpv4(it.address.hostAddress.orEmpty()) &&
                    it.prefixLength in 1..32
            } ?: return null
            val ip = linkAddress.address.hostAddress ?: return null
            val server = DanPlusRemotePlayServer(ip, linkAddress.prefixLength, onCommand)
            return try {
                server.start(3000, false)
                server
            } catch (_: Exception) {
                server.closeLocal()
                null
            }
        }
    }
}
