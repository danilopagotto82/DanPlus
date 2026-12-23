package com.nuvio.tv.core.ordemcerta

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

// Private LAB contract only. No real transport, credentials, or bundled catalog.
internal const val ORDEM_CERTA_NATIVE_HOMOLOGATED = true
internal const val OC_BASE = "/admin/api/r27-native"

internal enum class OcKind { GROUPS, JOURNEYS, DETAIL, LOOKUP }
internal data class OcQuery(
    val kind: OcKind, val variantId: String? = null,
    val provider: String? = null, val type: String? = null, val id: String? = null,
    val season: Int? = null, val episode: Int? = null
) {
    init {
        when (kind) {
            OcKind.DETAIL -> {
                require(variantId?.matches(Regex("r[0-9]+:[a-z0-9_:-]{1,200}")) == true)
                require(provider == null && type == null && id == null && season == null && episode == null)
            }
            OcKind.LOOKUP -> {
                require(variantId == null)
                require(provider == "imdb" && id?.matches(Regex("tt[0-9]+")) == true ||
                    provider == "tmdb" && id?.toIntOrNull()?.let { it > 0 } == true)
                require(type in listOf("movie", "series", "episode"))
                require(season == null || season > 0)
                require(episode == null || episode > 0)
                require(when (type) {
                    "movie" -> season == null && episode == null
                    "series" -> episode == null
                    else -> season != null && episode != null
                })
            }
            else -> require(variantId == null && provider == null && type == null && id == null && season == null && episode == null)
        }
    }
    val path: String get() = when (kind) {
        OcKind.GROUPS -> OC_BASE
        OcKind.JOURNEYS -> "$OC_BASE/journeys"
        OcKind.DETAIL -> "$OC_BASE/journeys/$variantId"
        OcKind.LOOKUP -> "$OC_BASE/lookup"
    }
    fun parameters(offset: Int, limit: Int, version: String?): Map<String, String> = buildMap {
        require(offset >= 0 && limit in 1..20)
        put("offset", offset.toString()); put("limit", limit.toString())
        version?.let { put("version", it) }
        provider?.let { put("provider", it) }; type?.let { put("type", it) }
        id?.let { put("id", it) }; season?.let { put("season", it.toString()) }
        episode?.let { put("episode", it.toString()) }
    }
}

internal data class OcSession(val profileId: String, val authorized: Boolean)
internal data class OcResponse(val status: Int, val contentType: String, val body: String)
internal fun interface OcMockTransport {
    fun get(session: OcSession, query: OcQuery, offset: Int, limit: Int, version: String?): OcResponse
}
internal data class OcSnapshot(
    val version: String, val sourceVersion: String, val attribution: JsonObject,
    val items: List<JsonObject>, val chronology: JsonObject?
) {
    fun detached() = copy(attribution = attribution.deepCopy(), items = items.map { it.deepCopy() },
        chronology = chronology?.deepCopy())
}
internal sealed interface OcResult {
    data class Ready(val snapshot: OcSnapshot, val stale: Boolean = false) : OcResult
    data object AuthRequired : OcResult
    data object Unavailable : OcResult
}
private fun JsonObject.string(k: String): String = get(k).let {
    require(it != null && it.isJsonPrimitive && it.asJsonPrimitive.isString)
    it.asString.also { s -> require(s.isNotBlank()) }
}
private fun JsonObject.integer(k: String): Int = get(k).let {
    require(it != null && it.isJsonPrimitive && it.asJsonPrimitive.isNumber)
    it.asString.toInt()
}
private fun JsonObject.obj(k: String): JsonObject = getAsJsonObject(k) ?: error("Missing object")
private fun JsonObject.optionalInt(k: String): Int? =
    if (get(k) == null || get(k).isJsonNull) null else integer(k)
private fun JsonObject.optionalObject(k: String): JsonObject? =
    if (get(k) == null || get(k).isJsonNull) null else obj(k)
private fun validHash(s: String) = s.matches(Regex("[a-fA-F0-9]{64}"))

internal data class OcNavigation(val type: String, val imdbId: String, val season: Int?, val episode: Int?)
internal fun ocNavigation(entry: JsonObject): OcNavigation? = runCatching {
    val nav = entry.optionalObject("navigation") ?: return null
    val type = nav.string("type")
    val id = nav.string("id")
    require(id.matches(Regex("tt[0-9]+")) && id == entry.obj("ids").string("imdb"))
    val s = nav.optionalInt("season"); val ep = nav.optionalInt("episode")
    require(s == entry.optionalInt("season") && ep == entry.optionalInt("episode"))
    require(s == null || s > 0); require(ep == null || ep > 0)
    val precision = entry.string("precision")
    require(when (entry.string("type")) {
        "movie" -> type == "movie" && precision == "title" && s == null && ep == null
        "episode" -> type == "series" && precision == "episode" && s != null && ep != null
        "series" -> type == "series" && ep == null &&
            (precision == "series" && s == null || precision == "season" && s != null)
        else -> false
    })
    OcNavigation(type, id, s, ep)
}.getOrNull()

internal fun ocNextOccurrence(snapshot: OcSnapshot, entryId: String): JsonObject? {
    val i = snapshot.items.indexOfFirst { it.string("entryId") == entryId }
    if (i < 0) return null
    return snapshot.items.getOrNull(i + 1)?.deepCopy()
}

// Explicit server default only; ambiguity never guessed.
internal fun ocDefaultForDetails(hits: List<JsonObject>): JsonObject? {
    val defaults = hits.filter { it.get("defaultForDetails")?.let { v ->
        v.isJsonPrimitive && v.asJsonPrimitive.isBoolean && v.asBoolean
    } == true }
    return defaults.singleOrNull()?.deepCopy()
}

internal class OcContractConsumer(
    private val transport: OcMockTransport,
    private val cache: OcCache,
    private val validateScope: (OcQuery, OcSnapshot) -> Unit = { _, _ -> }
) {
    constructor(transport: OcMockTransport) : this(transport, OcMemoryCache())
    @Synchronized fun clearProfile(profileId: String) {
        cache.clearProfile(profileId)
    }
    @Synchronized fun load(session: OcSession, query: OcQuery,
        authorizedNow: (String?) -> Boolean = { session.authorized }): OcResult {
        // The provider can withdraw the profile grant or a particular edition mid-read.
        fun admitted(version: String?) = session.authorized && session.profileId.isNotBlank() && try {
            authorizedNow(version)
        } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        var limit = 20
        var restart = 0
        while (true) {
            var offset = 0
            var version: String? = null
            var source: String? = null
            var total: Int? = null
            var attribution: JsonObject? = null
            var chronology: JsonObject? = null
            val items = mutableListOf<JsonObject>()
            var retry = false
            while (true) {
                if (!admitted(version)) return OcResult.AuthRequired
                val response = try { transport.get(session, query, offset, limit, version) }
                    catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
                    catch (_: Exception) { return OcResult.Unavailable }
                if (!admitted(version)) return OcResult.AuthRequired
                when (response.status) {
                    302, 401, 403 -> return OcResult.AuthRequired
                    503 -> {
                        val cached = try {
                            cache.read(session.profileId,query)?.detached()?.also { validateSnapshot(query,it) }
                        } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
                        catch (_: Exception) { null } ?: return OcResult.Unavailable
                        if (!admitted(cached.version)) return OcResult.AuthRequired
                        return OcResult.Ready(cached, true)
                    }
                    409 -> {
                        if (restart++ >= 1) return OcResult.Unavailable
                        retry = true; break
                    }
                    413 -> {
                        if (limit == 1) return OcResult.Unavailable
                        limit = (limit / 2).coerceAtLeast(1)
                        retry = true; break
                    }
                    200 -> Unit
                    else -> return OcResult.Unavailable
                }
                try {
                    require(response.contentType.substringBefore(';').trim().equals("application/json", true))
                    require(response.body.length <= 512000)
                    val page = JsonParser.parseString(response.body).asJsonObject
                    require(page.integer("schemaVersion") == 2)
                    val approval = page.get("distributionApproved")
                    require(approval.isJsonPrimitive && approval.asJsonPrimitive.isBoolean && !approval.asBoolean)
                    val v = page.string("version"); val sv = page.string("sourceVersion")
                    require(validHash(v) && validHash(sv))
                    if (!admitted(v)) return OcResult.AuthRequired
                    val n = page.integer("total")
                    require(n in 0..100000 && page.integer("offset") == offset && page.integer("limit") == limit)
                    val credit = page.obj("attribution")
                    require(credit.string("name") == "TMDB" && credit.string("notice").isNotBlank())
                    val ch = page.optionalObject("chronology")
                    if (query.kind == OcKind.DETAIL) {
                        require(ch != null && ch.string("variantId") == query.variantId && ch.integer("total") == n)
                    }
                    if (version == null) {
                        version = v; source = sv; total = n; attribution = credit; chronology = ch
                    } else require(version == v && source == sv && total == n && attribution == credit && chronology == ch)
                    val batch = page.getAsJsonArray("items")
                    require(batch.size() == minOf(limit, n - offset) && offset <= n)
                    for (element in batch) {
                        val item = element.asJsonObject
                        validateItem(query, item, items.size + 1)
                        items.add(item)
                    }
                    require(page.has("nextOffset"))
                    val next = page.optionalInt("nextOffset")
                    require(next == if (offset + limit < n) offset + limit else null)
                    if (next == null) {
                        val snap = OcSnapshot(v, sv, credit.deepCopy(), items.map { it.deepCopy() }, ch?.deepCopy())
                        validateSnapshot(query,snap)
                        if (!admitted(v)) return OcResult.AuthRequired
                        cache.write(session.profileId, query, snap)
                        if (!admitted(v)) return OcResult.AuthRequired
                        return OcResult.Ready(snap.detached())
                    }
                    offset = next
                } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
                catch (_: Exception) { return OcResult.Unavailable }
            }
            if (!retry) return OcResult.Unavailable
        }
    }

    // A decrypted record is not automatically a valid contract. Recheck both
    // fresh and fallback snapshots at the same boundary, before presentation.
    internal fun validateSnapshot(query: OcQuery, snapshot: OcSnapshot) {
        require(validHash(snapshot.version) && validHash(snapshot.sourceVersion))
        require(snapshot.attribution.string("name") == "TMDB" &&
            snapshot.attribution.string("notice").isNotBlank())
        require(snapshot.items.size <= 100000)
        if (query.kind == OcKind.DETAIL) {
            val ch = requireNotNull(snapshot.chronology)
            require(ch.string("variantId") == query.variantId &&
                ch.integer("total") == snapshot.items.size)
        }
        snapshot.items.forEachIndexed { index, item -> validateItem(query,item,index + 1) }
        validateScope(query, snapshot)
        val identityField = when (query.kind) {
            OcKind.GROUPS -> "id"
            OcKind.JOURNEYS -> "variantId"
            OcKind.DETAIL -> "entryId"
            OcKind.LOOKUP -> null
        }
        if (identityField != null)
            require(snapshot.items.map { it.string(identityField) }.toSet().size == snapshot.items.size)
    }

    private fun validateItem(query: OcQuery, item: JsonObject, position: Int) {
        item.string("title")
        when (query.kind) {
            OcKind.GROUPS -> item.string("id")
            OcKind.JOURNEYS -> item.string("variantId")
            OcKind.DETAIL -> {
                validateEntry(item)
                require(item.integer("position") == position)
            }
            OcKind.LOOKUP -> {
                item.string("variantId")
                val current = item.obj("current")
                validateEntry(current)
                val match = current.obj("ids").get(query.provider!!)
                require(match != null && match.isJsonPrimitive &&
                    (match.asJsonPrimitive.isString || query.provider == "tmdb" && match.asJsonPrimitive.isNumber) &&
                    match.asString == query.id)
                if (query.type == "movie") require(current.string("type") == "movie")
                else require(current.string("type") in listOf("series", "episode"))
                if (query.season != null) require(current.optionalInt("season") == query.season)
                if (query.type == "episode") require(current.string("precision") == "episode" &&
                    current.optionalInt("episode") == query.episode)
            }
        }
    }
    private fun validateEntry(item: JsonObject) {
        item.string("entryId"); item.string("contentId"); item.string("title")
        item.string("reason"); item.string("type"); item.string("precision")
        require(item.integer("position") > 0)
        item.obj("ids")
        require(item.has("navigation"))
        if (!item.get("navigation").isJsonNull) require(ocNavigation(item) != null)
    }
}
