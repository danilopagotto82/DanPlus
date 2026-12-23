package com.nuvio.tv.core.ordemcerta

import android.os.SystemClock
import com.google.gson.JsonObject
import com.nuvio.tv.core.network.PrivateAdapterHttp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request

internal const val OC_FAMILY_PATH = "/family/api/r28-native"
private const val GRANT_HEADER = "x-oc-grant-revision"
private val editionHash = Regex("[a-f0-9]{64}")
private val variantPattern = Regex("r[0-9]+:[a-z0-9_:-]{1,200}")
private val universePattern = Regex("[a-z0-9][a-z0-9_-]{0,127}")

internal fun ocFamilyReadUrl(
    origin: HttpUrl, kind: OcKind, variant: String?, parameters: Map<String, String>, version: String
): HttpUrl? {
    if (!ocCleanHttps(origin) || origin.encodedPath != "/" || origin.port != 443 ||
        !editionHash.matches(version) || parameters["version"] != version) return null
    val offset = parameters["offset"]?.takeIf { it.matches(Regex("[0-9]{1,9}")) }?.toInt() ?: return null
    val limit = parameters["limit"]?.toIntOrNull()?.takeIf { it in 1..20 } ?: return null
    val season = parameters["season"]?.toIntOrNull()
    val episode = parameters["episode"]?.toIntOrNull()
    if (listOfNotNull(season, episode).any { it !in 1..999 }) return null
    val id = parameters["id"]
    if (id != null && (id.length > 30 || parameters["provider"] == "tmdb" && !id.matches(Regex("[1-9][0-9]{0,8}")))) return null
    val query = try { OcQuery(kind, variant, parameters["provider"], parameters["type"], id, season, episode) }
        catch (_: IllegalArgumentException) { return null }
    if (parameters != query.parameters(offset, limit, version)) return null
    val suffix = when (kind) {
        OcKind.GROUPS -> ""
        OcKind.JOURNEYS -> "/journeys"
        OcKind.DETAIL -> "/journeys/" + variant
        OcKind.LOOKUP -> "/lookup"
    }
    return origin.newBuilder().encodedPath(OC_FAMILY_PATH + suffix).apply {
        parameters.forEach { (name, value) -> addQueryParameter(name, value) }
    }.build()
}

/** An instance belongs to one OAuth session and one local selection. Tokens are memory-only. */
internal class OcFamilyHttpsProvider(
    private val origin: HttpUrl,
    private val profile: OcFamilyProfile,
    token: OcOpaqueSession,
    private val current: () -> Boolean,
    private val onConflict: () -> Unit
) : OcFamilyProvider {
    init { require(ocCleanHttps(origin) && origin.encodedPath == "/" && origin.port == 443) }

    private val lock = Any()
    private val calls = mutableSetOf<Call>()
    private var session: OcOpaqueSession? = token
    private class Permit(val grant: OcFamilyGrant, val revision: String, val parents: Map<String, String>)
    private var permit: Permit? = null
    private val active = MutableStateFlow<OcFamilyGrant?>(null)
    override val activeGrant = active.asStateFlow()

    fun revoke() = synchronized(lock) {
        session = null
        dropGrant()
    }

    private fun dropGrant() {
        permit = null
        active.value = null
        calls.forEach(Call::cancel)
        calls.clear()
    }

    private fun call(url: HttpUrl, revision: String?): Call? {
        val token = session?.takeIf { current() && SystemClock.elapsedRealtime() < it.expiresAt } ?: return null
        val request = token.authenticate(Request.Builder().url(url).get().header("Accept", "application/json"))
        revision?.let { request.header(GRANT_HEADER, it) }
        return PrivateAdapterHttp.call(request.build()).also { calls.add(it) }
    }

    suspend fun refreshGrant(): Boolean {
        val url = origin.newBuilder().encodedPath(OC_FAMILY_PATH + "/grant").build()
        val (token, request) = synchronized(lock) {
            val token = session ?: return false
            dropGrant()
            token to (call(url, null) ?: return false)
        }
        try {
            val response = PrivateAdapterHttp.exchange(request, 128 * 1024) ?: return false
            val accepted = parseGrant(response, token) ?: return false
            return synchronized(lock) {
                if (request !in calls || session !== token || !current() ||
                    !accepted.grant.admits(profile, SystemClock.elapsedRealtime())) return@synchronized false
                permit = accepted
                active.value = accepted.grant
                true
            }
        } finally {
            synchronized(lock) { calls.remove(request) }
        }
    }

    private fun parseGrant(response: PrivateAdapterHttp.Result, token: OcOpaqueSession): Permit? {
        val json = ocJson(response.body) ?: return null
        val version = json.ocText("version")?.takeIf(editionHash::matches) ?: return null
        val source = json.ocText("sourceVersion")?.takeIf(editionHash::matches) ?: return null
        val revision = json.ocText("grantRevision")?.takeIf(editionHash::matches) ?: return null
        val principal = json.ocText("principalId")?.takeIf {
            it.matches(Regex("[A-Za-z0-9._:-]{1,256}"))
        } ?: return null
        val expiry = json.ocLong("expiresAt") ?: return null
        val seconds = expiry - System.currentTimeMillis() / 1000
        if (json.ocLong("schemaVersion") != 2L || json.ocBoolean("distributionApproved") != false ||
            response.headers.values(GRANT_HEADER) != listOf(revision) ||
            response.headers.values("x-oc-snapshot") != listOf(version) || seconds !in 1..900) return null
        val raw = json.get("universes")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (raw.size() !in 1..116) return null
        val universes = mutableSetOf<String>()
        val searchable = mutableSetOf<String>()
        val parents = mutableMapOf<String, String>()
        for (entry in raw) {
            val group = entry.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            val id = group.ocText("id")?.takeIf(universePattern::matches) ?: return null
            val lookup = group.ocBoolean("lookup") ?: return null
            val journeys = group.ocIds("journeyIds") ?: return null
            if (!universes.add(id) || journeys.isEmpty()) return null
            if (lookup) searchable.add(id)
            for (journey in journeys) if (parents.put(journey, id) != null) return null
        }
        if (parents.size > 417) return null
        val expiresAt = minOf(token.expiresAt, SystemClock.elapsedRealtime() + seconds * 1000)
        return Permit(OcFamilyGrant(principal, profile.id, profile.revision, expiresAt,
            version, source, universes, searchable), revision, parents)
    }

    override fun get(grant: OcFamilyGrant, kind: OcKind, variantId: String?, parameters: Map<String, String>): OcResponse {
        val denied = OcResponse(403, "", "")
        if (!current() || !grant.admits(profile, SystemClock.elapsedRealtime())) return denied
        val url = ocFamilyReadUrl(origin, kind, variantId, parameters, grant.version) ?: return OcResponse(400, "", "")
        val issued = synchronized(lock) { permit?.takeIf { it.grant === grant } } ?: return denied
        if (variantId != null && variantId !in issued.parents) return OcResponse(404, "", "")
        val request = synchronized(lock) { if (permit === issued) call(url, issued.revision) else null } ?: return denied
        try {
            // The existing family consumer runs this on runInterruptible(Dispatchers.IO).
            val response = runBlocking { PrivateAdapterHttp.exchange(request, 512_000) }
                ?: return OcResponse(503, "", "")
            val status = response.code
            if (!current()) return denied
            synchronized(lock) {
                if (permit !== issued || request !in calls || !grant.admits(profile, SystemClock.elapsedRealtime())) return denied
                if (status in 300..399 || status == 401 || status == 403) {
                    revoke()
                    return OcResponse(if (status in 300..399) 302 else status, "", "")
                }
                if (status == 409) dropGrant()
            }
            if (status == 409) onConflict()
            if (status != 200) return OcResponse(status, "", "")
            val body = response.body ?: return OcResponse(502, "", "")
            if (response.headers.values(GRANT_HEADER) != listOf(issued.revision) ||
                response.headers.values("x-oc-snapshot") != listOf(grant.version) ||
                !scopedPage(body, kind, variantId, issued)) {
                synchronized(lock) { if (permit === issued) revoke() }
                return denied
            }
            return OcResponse(status, "application/json", body)
        } finally {
            synchronized(lock) { calls.remove(request) }
        }
    }

    private fun scopedPage(body: String, kind: OcKind, variant: String?, issued: Permit): Boolean {
        val json = ocJson(body) ?: return false
        val items = json.get("items")?.takeIf { it.isJsonArray }?.asJsonArray ?: return false
        if (items.size() > 20) return false
        if (kind == OcKind.DETAIL) {
            val summary = json.get("chronology")?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
            val parent = variant?.let(issued.parents::get) ?: return false
            return summary.ocText("variantId") == variant && summary.ocText("parentUniverseId") == parent
        }
        return items.all { element ->
            val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@all false
            if (kind == OcKind.GROUPS) {
                val id = item.ocText("id") ?: return@all false
                val journeys = item.ocIds("journeyIds") ?: return@all false
                return@all id in issued.grant.universes && journeys.isNotEmpty() &&
                    journeys.all { issued.parents[it] == id } &&
                    listOfNotNull(item.ocText("primaryVariantId"), item.ocText("defaultVariantId")).all { it in journeys }
            }
            val id = item.ocText("variantId") ?: return@all false
            val parent = item.ocText("parentUniverseId") ?: return@all false
            issued.parents[id] == parent && (kind != OcKind.LOOKUP || parent in issued.grant.searchable)
        }
    }
}

private fun JsonObject.ocBoolean(name: String): Boolean? = get(name)?.takeIf {
    it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
}?.asBoolean

private fun JsonObject.ocIds(name: String): List<String>? {
    val ids = get(name)?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
    if (ids.size() > 417) return null
    return ids.map { entry ->
        entry.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            ?.takeIf(variantPattern::matches) ?: return null
    }.takeIf { it.distinct().size == it.size }
}
