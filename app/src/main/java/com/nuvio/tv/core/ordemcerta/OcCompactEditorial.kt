package com.nuvio.tv.core.ordemcerta

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest

internal const val OC_COMPACT_MANIFEST_LIMIT = 16 * 1024
internal const val OC_COMPACT_SNAPSHOT_LIMIT = 4 * 1024 * 1024
internal const val OC_COMPACT_PRIVATE_SNAPSHOT_LIMIT = 8 * 1024 * 1024
internal val ocCompactDigestPattern = Regex("[a-f0-9]{64}")
private const val CONTRACT = "oc-editorial-compact"
private val imdbPattern = Regex("tt[0-9]{1,16}")
private val opaqueId = Regex("[A-Za-z0-9._:%~-]{1,512}")
private val fileName = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}\\.json")

internal fun ocCompactHash(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

internal class OcCompactManifest private constructor(
    val source: String,
    val version: String,
    val byteLength: Int,
    val universes: Int,
    val journeys: Int,
    val positions: Int,
    val snapshotFile: String,
    val attribution: String,
    val fixture: Boolean,
    val privateLocal: Boolean
) {
    companion object {
        fun read(bytes: ByteArray, approvedManifests: Set<String>, fixture: Boolean = false,
            privateLocal: Boolean = false): OcCompactManifest {
            require(!fixture || !privateLocal)
            require(bytes.size in 1..OC_COMPACT_MANIFEST_LIMIT && ocCompactHash(bytes) in approvedManifests)
            val doc = compactJson(bytes)
            doc.only("schemaVersion", "contract", "fixtureOnly", "distributionApproved", "sourceVersion",
                "version", "sha256", "byteLength", "counts", "snapshotFile", "attribution")
            val source = doc.text("sourceVersion", 128)
            require(compactEnvelope(doc, source, fixture, privateLocal))
            if (!fixture) require(source.matches(Regex("[A-Za-z0-9._:-]{1,128}")) &&
                !source.contains("fixture", ignoreCase = true) && !source.contains("synthetic", ignoreCase = true))
            val version = doc.text("version", 64)
            require(ocCompactDigestPattern.matches(version) && doc.text("sha256", 64) == version)
            val snapshot = doc.text("snapshotFile", 133)
            require(fileName.matches(snapshot) && (snapshot == "FIXTURE_SNAPSHOT.json") == fixture &&
                (fixture || !snapshot.contains("fixture", ignoreCase = true)))
            val counts = doc.getAsJsonObject("counts")
            counts.only("universes", "journeys", "positions")
            return OcCompactManifest(source, version, doc.int("byteLength", 1..(if (privateLocal) OC_COMPACT_PRIVATE_SNAPSHOT_LIMIT else OC_COMPACT_SNAPSHOT_LIMIT)),
                counts.int("universes", 1..256), counts.int("journeys", 1..1024),
                counts.int("positions", 1..12_000), snapshot, doc.text("attribution", 1024), fixture, privateLocal)
        }
    }
}

private fun compactJson(bytes: ByteArray): JsonObject =
    JsonParser.parseString(bytes.decodeToString(throwOnInvalidSequence = true)).asJsonObject

private fun compactEnvelope(doc: JsonObject, source: String, fixture: Boolean, privateLocal: Boolean): Boolean =
    doc.text("contract", 32) == CONTRACT && doc.int("schemaVersion", 1..1) == 1 &&
        doc.text("sourceVersion", 128) == source && doc.boolean("fixtureOnly") == fixture &&
        doc.boolean("distributionApproved") == (!fixture && !privateLocal)

private fun JsonObject.field(name: String): JsonElement =
    requireNotNull(get(name)) { "Missing compact field: $name" }

private fun JsonObject.only(vararg allowed: String) {
    require(keySet().all { it in allowed })
}

private fun JsonObject.text(name: String, limit: Int): String = requireNotNull(optionalText(name, limit))

private fun JsonObject.optionalText(name: String, limit: Int): String? {
    val node = get(name)?.takeUnless { it.isJsonNull } ?: return null
    require(node.isJsonPrimitive && node.asJsonPrimitive.isString)
    return node.asString.also { require(it.isNotBlank() && it.length <= limit && it.none(Char::isISOControl)) }
}

private fun JsonObject.int(name: String, range: IntRange): Int = requireNotNull(optionalInt(name, range))

private fun JsonObject.optionalInt(name: String, range: IntRange): Int? {
    val node = get(name)?.takeUnless { it.isJsonNull } ?: return null
    require(node.isJsonPrimitive && node.asJsonPrimitive.isNumber)
    return node.asString.toInt().also { require(it in range) }
}

private fun JsonObject.boolean(name: String): Boolean {
    val node = field(name)
    require(node.isJsonPrimitive && node.asJsonPrimitive.isBoolean)
    return node.asBoolean
}

private fun JsonObject.id(name: String): String = text(name, 512).also { require(opaqueId.matches(it)) }

internal class OcCompactEditorial private constructor(private val manifest: OcCompactManifest) {
    private class Occurrence(val universe: String, val variant: String, val rendered: JsonObject)
    private val groups = mutableListOf<JsonObject>()
    private val journeys = mutableListOf<JsonObject>()
    private val details = mutableMapOf<String, OcSnapshot>()
    private val recommendations = mutableMapOf<String, String>()
    private val rows = mutableMapOf<String, JsonObject>()
    private val navigation = mutableMapOf<String, OcNavigation>()
    private val identities = mutableMapOf<String, Set<String>>()
    private val lookup = mutableMapOf<Pair<String, String>, MutableList<Occurrence>>()
    private val index = mutableMapOf<OcNavigation, MutableList<String>>()
    val occurrences: Map<OcNavigation, List<String>> get() = index.mapValues { it.value.toList() }
    val attribution get() = manifest.attribution
    val ids: Set<String> get() = groups.mapTo(linkedSetOf()) { it["id"].asString }
    fun fixtureEntries() = rows.mapValues { it.value.deepCopy() }

    private val credit = JsonObject().apply { addProperty("notice", manifest.attribution) }
    fun catalog(profileId: String) = OcIsolatedCatalog(profileId, snapshot(groups), snapshot(journeys),
        details, recommendations, navigation, identities)

    /** Prefer exactly one occurrence in an explicit complete chronology, or a unique title occurrence. */
    fun lookup(id: String, type: String): OcSnapshot? {
        if (manifest.fixture) return null
        val kinds = when (type) {
            "movie" -> "movie"
            "series", "tv" -> "series"
            else -> return null
        }
        val candidates = lookup[kinds to id].orEmpty()
        val advised = candidates.filter { recommendations[it.universe] == it.variant }
        val current = (if (advised.isEmpty()) candidates else advised).singleOrNull() ?: return null
        return snapshot(listOf(JsonObject().apply {
            addProperty("variantId", current.variant)
            addProperty("parentUniverseId", current.universe)
            addProperty("defaultForDetails", true)
            add("current", current.rendered)
        }))
    }

    private fun snapshot(items: List<JsonObject>, journey: JsonObject? = null) =
        OcSnapshot(manifest.version, manifest.source, credit, items, journey)

    private fun readUniverse(universe: JsonObject) {
        val common = arrayOf("id", "title", "landscape", "recommendedCompleteChronologyId",
            "recommendedCompleteChronologyLabel", "recommendationEvidence", "journeys")
        val r28 = arrayOf("primaryVariantId", "defaultVariantId", "defaultLabel", "defaultOrderKind", "defaultPolicy")
        universe.only(*(if (manifest.privateLocal) common + r28 else common))
        val hasR28 = r28.any(universe::has)
        if (hasR28) require(manifest.privateLocal && r28.all(universe::has))
        val id = universe.id("id")
        require(groups.none { it["id"].asString == id })
        val variants = universe.getAsJsonArray("journeys").map { it.asJsonObject }
        require(variants.isNotEmpty() && journeys.size + variants.size <= manifest.journeys)
        if (hasR28) {
            val primary = universe.id("primaryVariantId")
            require(variants.any { it.id("variantId") == primary })
            val defaultId = universe.optionalText("defaultVariantId", 512)
            val defaultLabel = universe.optionalText("defaultLabel", 256)
            val defaultKind = universe.optionalText("defaultOrderKind", 32)
            when (universe.text("defaultPolicy", 32)) {
                "curated-bounded" -> {
                    require(defaultId != null && defaultLabel != null && defaultKind in setOf("editorial", "release"))
                    require(variants.single { it.id("variantId") == defaultId }.text("basis", 32) == defaultKind)
                }
                "choose-journey" -> require(defaultId == null && defaultLabel == null && defaultKind == null)
                else -> error("Unsupported editorial default policy")
            }
        }
        val landscape = universe.field("landscape")
        val artwork = when {
            landscape.isJsonNull -> null
            landscape.isJsonObject -> {
                val reference = landscape.asJsonObject
                reference.only("provider", "type", "id")
                require(reference.text("provider", 8) == "tmdb" &&
                    reference.text("type", 8) in setOf("movie", "series", "tv"))
                reference.int("id", 1..999_999_999)
                null
            }
            else -> {
                require(!manifest.fixture && !manifest.privateLocal && landscape.isJsonPrimitive && landscape.asJsonPrimitive.isString)
                requireNotNull(ocArt(landscape.asString))
            }
        }
        val recommended = universe.optionalText("recommendedCompleteChronologyId", 512)
        val label = universe.optionalText("recommendedCompleteChronologyLabel", 256)
        val evidence = universe.optionalText("recommendationEvidence", 256)
        if (recommended == null) require(label == null && evidence == null) else {
            require(label != null && evidence != null)
            require((evidence == "synthetic-only") == manifest.fixture)
            if (!manifest.fixture) require(!evidence.contains("fixture", true) && !evidence.contains("synthetic", true))
            val chosen = variants.single { it.id("variantId") == recommended }
            require(chosen.text("basis", 32) == "editorial" && chosen.text("scope", 32) == "complete")
            require(label == chosen.text("title", 256))
            recommendations[id] = recommended
        }
        val ids = JsonArray()
        for (variant in variants) {
            variant.only("variantId", "title", "basis", "scope", "entries")
            val key = variant.id("variantId")
            require(key !in details)
            ids.add(key)
            val basis = variant.text("basis", 32)
            require(basis.matches(Regex("[a-z][a-z0-9_-]*")))
            variant.optionalText("scope", 128)
            val journey = JsonObject().apply {
                addProperty("parentUniverseId", id)
                addProperty("variantId", key)
                addProperty("title", variant.text("title", 256))
                if (manifest.privateLocal) {
                    addProperty("basis", basis)
                    variant.get("scope")?.let { add("scope", it.deepCopy()) }
                }
            }
            val entries = variant.getAsJsonArray("entries").map { it.asJsonObject }
            require(entries.isNotEmpty() && rows.size + entries.size <= manifest.positions)
            val cards = entries.mapIndexed { position, row -> readEntry(id, key, entries, position, row) }
            journeys.add(journey)
            details[key] = snapshot(cards, journey)
        }
        groups.add(JsonObject().apply {
            addProperty("id", id)
            addProperty("title", universe.text("title", 256))
            add("journeyIds", ids)
            if (hasR28) for (field in r28) add(field, universe.field(field).deepCopy())
            if (artwork != null) add("art", JsonObject().apply { addProperty("backdrop", artwork) })
            if (manifest.privateLocal && landscape.isJsonObject) add("landscapeReference", landscape.deepCopy())
        })
    }

    private fun readEntry(universe: String, variant: String, entries: List<JsonObject>, index: Int, row: JsonObject): JsonObject {
        val common = arrayOf("entryId", "contentId", "position", "type", "ids", "season", "episode", "precision",
            "episodeStart", "episodeEnd", "navigation", "title", "year", "reason", "releaseStatus", "previous", "next")
        val r28 = arrayOf("segment", "absoluteLabel", "importance")
        row.only(*(if (manifest.privateLocal) common + r28 else common))
        val hasR28 = r28.any(row::has)
        if (hasR28) {
            require(manifest.privateLocal && r28.all(row::has))
            row.optionalText("segment", 256)
            row.optionalText("absoluteLabel", 128)
            require(row.optionalText("importance", 32) in setOf(null, "essential", "optional", "complementary"))
        }
        // Entry IDs stay opaque in memory: the approved R28 edition includes these punctuation characters.
        val id = if (hasR28) row.text("entryId", 512).also {
            require(it.matches(Regex("[A-Za-z0-9._:%~!()'-]{1,512}")))
        } else row.id("entryId")
        require(rows.put(id, row) == null && row.int("position", 1..manifest.positions) == index + 1)
        row.text("contentId", 1024)
        for ((field, offset) in listOf("previous" to -1, "next" to 1)) {
            require(row.field(field) == (entries.getOrNull(index + offset)?.field("entryId") ?: JsonNull.INSTANCE))
        }
        val ids = row.getAsJsonObject("ids")
        ids.only("imdb", "tmdb")
        val imdb = ids.optionalText("imdb", 18)?.also { require(imdbPattern.matches(it)) }
        val tmdb = ids.optionalInt("tmdb", 1..999_999_999)?.let { "tmdb:$it" }
        val season = row.optionalInt("season", 0..999)
        val episode = row.optionalInt("episode", 1..9999)
        val start = row.optionalInt("episodeStart", 1..9999)
        val end = row.optionalInt("episodeEnd", 1..9999)
        val type = row.text("type", 8)
        val precision = row.text("precision", 16)
        val navigable = row.boolean("navigation")
        val releaseStatus = row.optionalText("releaseStatus", 40)
        val released = releaseStatus == "released"
        if (hasR28) {
            require(releaseStatus in setOf("released", "editorial-reference", "upcoming"))
            if (releaseStatus == "upcoming") require(!navigable)
        }
        val title = row.optionalText("title", 256)
        val year = row.optionalInt("year", 1800..9999)
        row.optionalText("reason", 1024)
        require(when (precision) {
            "title" -> type == "movie" && season == null && episode == null && start == null && end == null
            "series" -> type == "series" && season == null && start == null && end == null &&
                (episode == null || hasR28 && !navigable)
            "season" -> type == "series" && season != null && episode == null && start == null && end == null
            "episode" -> type == "episode" && season != null && episode != null && start == null && end == null
            "range" -> type == "series" && (season != null || hasR28 && !navigable) && episode == null && start != null && end != null &&
                start <= end && !navigable
            else -> false
        })
        val rendered = JsonObject().apply {
            for (field in listOf("entryId", "position", "year", "reason", "contentId", "type", "precision",
                "season", "episode", "ids")) row.get(field)?.let { add(field, it) }
            addProperty("title", title ?: "#${index + 1}")
            if (hasR28) {
                for (field in r28 + arrayOf("episodeStart", "episodeEnd", "releaseStatus"))
                    row.get(field)?.let { add(field, it.deepCopy()) }
            }
            if (manifest.privateLocal && tmdb != null && (type == "movie" && navigable || hasR28)) {
                add("posterReference", JsonObject().apply {
                    addProperty("provider", "tmdb")
                    // Provider type is independent of editorial grouping for these verified extras.
                    val verifiedMovieExtra = hasR28 && !navigable && type == "series" &&
                        row.optionalText("importance", 32) == "optional" && releaseStatus == "editorial-reference" &&
                        ((imdb == "tt16026684" && tmdb == "tmdb:979163") ||
                         (imdb == "tt22872778" && tmdb == "tmdb:1036956") ||
                         (imdb == "tt9583666" && tmdb == "tmdb:151316"))
                    addProperty("type", if (type == "movie" || verifiedMovieExtra) "movie" else "series")
                    addProperty("id", tmdb.removePrefix("tmdb:").toInt())
                })
            }
        }
        if (navigable) {
            val canonical = requireNotNull(imdb ?: tmdb)
            val mediaType = if (type == "movie") "movie" else "series"
            val action = OcNavigation(mediaType, canonical, season, episode)
            this.index.getOrPut(action) { mutableListOf() }.add(id)
            // Private pilot references are explicitly navigable to title details only.
            // Do not relabel references as released, allow future/other reference kinds, or autoplay.
            val privatePilotDetail = manifest.privateLocal && !hasR28 && releaseStatus == "editorial-reference" &&
                type == "movie" && year != null && year <= 2024
            // R28 explicitly grants title/season/episode details, not playback or inferred precision.
            val privateR28Detail = hasR28 && releaseStatus == "editorial-reference" &&
                precision in setOf("title", "series", "season", "episode")
            if ((released || privatePilotDetail || privateR28Detail) && !manifest.fixture) {
                navigation[id] = action
                val aliases = listOfNotNull(imdb, tmdb).toSet()
                identities[id] = aliases
                // The title route supplies no episode coordinates, so never guess one.
                if (season == null && episode == null) for (alias in aliases) {
                    lookup.getOrPut(mediaType to alias) { mutableListOf() }.add(Occurrence(universe, variant, rendered))
                }
            }
        }
        return rendered
    }

    companion object {
        fun read(manifest: OcCompactManifest, bytes: ByteArray): OcCompactEditorial {
            require(bytes.size == manifest.byteLength && ocCompactHash(bytes) == manifest.version)
            val body = compactJson(bytes)
            body.only("schemaVersion", "contract", "fixtureOnly", "distributionApproved", "sourceVersion", "universes")
            require(compactEnvelope(body, manifest.source, manifest.fixture, manifest.privateLocal))
            val universes = body.getAsJsonArray("universes")
            require(universes.size() == manifest.universes)
            return OcCompactEditorial(manifest).apply {
                for (item in universes) readUniverse(item.asJsonObject)
                require(journeys.size == manifest.journeys && rows.size == manifest.positions)
            }
        }
    }
}
