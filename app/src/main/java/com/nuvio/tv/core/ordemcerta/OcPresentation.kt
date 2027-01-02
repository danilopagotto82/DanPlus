package com.nuvio.tv.core.ordemcerta

import com.google.gson.JsonObject

internal data class OcArtworkReference(val id: Int, val type: String)

internal data class OcCardModel(
    val id: String, val title: String, val position: Int? = null,
    val reason: String? = null, val poster: String? = null, val backdrop: String? = null,
    val logo: String? = null, val still: String? = null, val navigation: OcNavigation? = null,
    val year: String? = null, val watchIdentities: Set<String> = emptySet(),
    val artworkReference: OcArtworkReference? = null,
    val editorialSegment: String? = null, val absoluteLabel: String? = null,
    val editorialImportance: String? = null, val releaseStatus: String? = null,
    val orderKind: String? = null, val editorialCoordinates: String? = null,
    val contentId: String? = null, val entryCount: Int? = null, val inheritedArtwork: Boolean = false,
    val division: String? = null, val divisionOrder: Int? = null, val editorialDetail: String? = null
)
internal fun ocArtworkRepresentative(cards: Sequence<OcCardModel>): OcCardModel? {
    val candidates = cards.filter { it.navigation != null && it.releaseStatus != "upcoming" }.toList()
    return candidates.firstOrNull { ocArt(it.backdrop) != null && it.navigation?.type == "movie" }
        ?: candidates.firstOrNull { ocArt(it.backdrop) != null }
        ?: candidates.firstOrNull { it.navigation?.type == "movie" }
        ?: candidates.firstOrNull()
}

private fun JsonObject.txt(k: String) = get(k)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
private fun JsonObject.art() = get("art")?.takeIf { it.isJsonObject }?.asJsonObject
internal fun ocArt(url: String?) = url?.takeIf {
    it.matches(Regex("https://image\\.tmdb\\.org/t/p/(original|w[0-9]+)/[A-Za-z0-9_.-]+"))
}
private fun ocTypedArtwork(entry: JsonObject, field: String): OcArtworkReference? = runCatching {
    val ref = entry.getAsJsonObject(field) ?: return null
    require(ref.get("provider").asString == "tmdb")
    val type = ref.get("type").asString
    require(type in setOf("movie", "series", "tv"))
    val id = ref.get("id").asString.toInt()
    require(id in 1..999_999_999)
    OcArtworkReference(id, type)
}.getOrNull()

internal fun ocCard(item: JsonObject, kind: OcKind): OcCardModel? {
    val entry = if (kind == OcKind.LOOKUP) item.get("current")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null else item
    val id = when (kind) {
        OcKind.GROUPS -> entry.txt("id")
        OcKind.JOURNEYS -> entry.txt("variantId")
        OcKind.DETAIL -> entry.txt("entryId")
        OcKind.LOOKUP -> item.txt("variantId")
    } ?: return null
    val title = entry.txt("title") ?: return null
    val art = entry.art()
    val nav = if (kind == OcKind.DETAIL || kind == OcKind.LOOKUP) ocNavigation(entry) else null
    return OcCardModel(id, title, entry.txt("position")?.toIntOrNull(),
        if (kind == OcKind.GROUPS || kind == OcKind.JOURNEYS) entry.txt("context") else entry.txt("reason"),
        ocArt(art?.txt("poster")), ocArt(art?.txt("backdrop")),
        ocArt(art?.txt("logo"))?.takeIf { art?.txt("logoLocale")?.lowercase() in listOf("pt","pt-br") },
        ocArt(art?.txt("episodeStill"))?.takeIf { entry.txt("precision") == "episode" && nav?.episode != null },
        nav, entry.txt("year"), watchIdentities = entry.get("ids")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.txt("tmdb")?.removePrefix("tmdb:")?.takeIf { it.matches(Regex("[1-9][0-9]{0,8}")) }
            ?.let { setOf("tmdb:$it") }.orEmpty(), artworkReference = ocTypedArtwork(entry,
            if (kind == OcKind.GROUPS) "landscapeReference" else "posterReference")
            ?: if (kind == OcKind.DETAIL || kind == OcKind.LOOKUP) {
                entry.get("ids")?.takeIf { it.isJsonObject }?.asJsonObject?.txt("tmdb")
                    ?.removePrefix("tmdb:")?.toIntOrNull()?.takeIf { it in 1..999_999_999 }
                    ?.let { id -> nav?.let { OcArtworkReference(id, it.type) } }
            } else null,
        editorialSegment = entry.txt("segment"), absoluteLabel = entry.txt("absoluteLabel"),
        editorialImportance = entry.txt("importance"), releaseStatus = entry.txt("releaseStatus"),
        orderKind = entry.txt("basis"), editorialCoordinates = if (entry.has("releaseStatus")) {
            listOfNotNull(entry.txt("season")?.let { "T$it" }, entry.txt("episode")?.let { "E$it" },
                entry.txt("episodeStart")?.let { start -> entry.txt("episodeEnd")?.let { end -> "E$start-$end" } })
                .joinToString(" ").takeIf { it.isNotBlank() }
        } else null, contentId = entry.txt("contentId"),
        entryCount = if (kind == OcKind.JOURNEYS) entry.txt("total")?.toIntOrNull()?.takeIf { it > 0 } else null,
        division = entry.txt("division"),
        divisionOrder = entry.txt("divisionOrder")?.toIntOrNull(),
        editorialDetail = entry.txt("editorialDetail"))
}
/** Compact neighbors carry identity, position and explicit navigation, not editorial prose. */
internal fun ocLookupNeighborCard(entry: JsonObject): OcCardModel? = runCatching {
    val row = entry.deepCopy()
    require(row.has("navigation") && (row.get("navigation").isJsonNull || row.get("navigation").isJsonObject))
    require(row.txt("entryId") != null && row.txt("contentId") != null && (row.txt("position")?.toIntOrNull() ?: 0) > 0)
    if (!row.has("precision") && row.get("navigation")?.isJsonObject == true) {
        val type = row.txt("type")
        val season = row.txt("season")
        val episode = row.txt("episode")
        val precision = when {
            type == "movie" && season == null && episode == null -> "title"
            type == "episode" && season != null && episode != null -> "episode"
            type == "series" && episode == null -> if (season == null) "series" else "season"
            else -> error("invalid neighbor")
        }
        row.addProperty("precision", precision)
    }
    if (row.get("navigation")?.isJsonObject == true) require(ocNavigation(row) != null)
    ocCard(row, OcKind.DETAIL)
}.getOrNull()

internal fun ocAnonymousLookupHit(hit: JsonObject, expectedTotal: Int?): Boolean = runCatching {
    val total = requireNotNull(expectedTotal)
    require(hit.txt("total")?.toIntOrNull() == total)
    val current = hit.getAsJsonObject("current")
    val position = requireNotNull(current.txt("position")?.toIntOrNull())
    require(position in 1..total && ocLookupNeighborCard(current) != null)
    fun neighbor(key: String, expected: Int) {
        val element = requireNotNull(current.get(key))
        if (expected !in 1..total) require(element.isJsonNull)
        else {
            require(element.isJsonObject)
            val row = element.asJsonObject
            require(row.txt("position")?.toIntOrNull() == expected &&
                row.txt("entryId") != current.txt("entryId") && ocLookupNeighborCard(row) != null)
        }
    }
    neighbor("previous", position - 1); neighbor("next", position + 1)
    true
}.getOrDefault(false)

internal fun ocDetailRow(snapshot: OcSnapshot) = ocDefaultForDetails(snapshot.items)?.let { ocCard(it,OcKind.LOOKUP) }
internal fun ocFocusAfterUpdate(cards: List<OcCardModel>, previous: String?): String? =
    cards.firstOrNull { it.id == previous }?.id ?: cards.firstOrNull()?.id
// Explicit button requests must restore even when the last focused card is unchanged.
internal fun ocShouldRestoreFocus(target: String?, lastFocused: String?, request: Int, handled: Int): Boolean =
    target != null && (target != lastFocused || request != handled)

internal data class OcUniversePlan(
    val universe: OcCardModel,
    val journeys: List<OcCardModel>,
    val primaryJourneyId: String?,
    val defaultJourneyId: String?,
    val defaultLabel: String?,
    val defaultOrderKind: String?
)

private fun JsonObject.explicitText(key: String): String? = get(key)?.takeIf {
    it.isJsonPrimitive && it.asJsonPrimitive.isString
}?.asString?.takeIf { it.isNotBlank() }

/** Primary is a presentation role, not an inferred chronology/default.
 * Never make an incomplete or cross-version group look like a simple universe.
 */
internal fun ocUniversePlan(groups: OcSnapshot, journeys: OcSnapshot, universeId: String): OcUniversePlan? {
    if (groups.version != journeys.version || groups.sourceVersion != journeys.sourceVersion) return null
    val group = groups.items.singleOrNull { it.explicitText("id") == universeId } ?: return null
    return ocUniversePlanFromRows(group, universeId) { id ->
        journeys.items.singleOrNull { it.explicitText("variantId") == id }
    }
}

/** Index once per immutable, validated snapshot; duplicate IDs remain invalid. */
internal fun ocUniversePlans(groups: OcSnapshot, journeys: OcSnapshot): Map<String, OcUniversePlan> {
    if (groups.version != journeys.version || groups.sourceVersion != journeys.sourceVersion) return emptyMap()
    val byGroup = groups.items.groupBy { it.explicitText("id") }
    val byJourney = journeys.items.groupBy { it.explicitText("variantId") }
    return byGroup.mapNotNull { (id, rows) ->
        val group = rows.singleOrNull() ?: return@mapNotNull null
        if (id == null) return@mapNotNull null
        ocUniversePlanFromRows(group, id) { key -> byJourney[key]?.singleOrNull() }
            ?.let { id to it }
    }.toMap()
}

private fun ocUniversePlanFromRows(group: JsonObject, universeId: String,
    journeyById: (String) -> JsonObject?): OcUniversePlan? {
    val universe = ocCard(group, OcKind.GROUPS) ?: return null
    val raw = group.get("journeyIds")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
    val ids = raw.map {
        it.takeIf { v -> v.isJsonPrimitive && v.asJsonPrimitive.isString }?.asString
            ?.takeIf(String::isNotBlank) ?: return null
    }
    if (ids.isEmpty() || ids.distinct().size != ids.size) return null
    val cards = ids.map { id ->
        val item = journeyById(id) ?: return null
        if (item.explicitText("parentUniverseId") != universeId) return null
        val journey = ocCard(item, OcKind.JOURNEYS) ?: return null
        // Alternative orders belong to this verified universe. Reuse its landscape only
        // when the journey has no own landscape/reference; never change its identity.
        if (journey.backdrop == null && journey.artworkReference == null)
            journey.copy(backdrop = universe.backdrop, artworkReference = universe.artworkReference, inheritedArtwork = true)
        else journey
    }
    val primary = group.explicitText("primaryVariantId")?.takeIf { it in ids }
    val ordered = if (primary == null) cards else cards.sortedBy { it.id != primary }
    val defaultId = group.explicitText("defaultVariantId")?.takeIf { it in ids }
    val label = group.explicitText("defaultLabel")
    val basis = group.explicitText("defaultOrderKind")?.takeIf { it in setOf("editorial", "release") }
    val explicitDefault = group.explicitText("defaultPolicy") == "curated-bounded" &&
        defaultId != null && label != null && basis != null
    return OcUniversePlan(universe, ordered, primary,
        defaultId.takeIf { explicitDefault }, label.takeIf { explicitDefault }, basis.takeIf { explicitDefault })
}

internal fun ocUniverseJourneys(groups: OcSnapshot, journeys: OcSnapshot, universeId: String): List<OcCardModel> =
    ocUniversePlan(groups, journeys, universeId)?.journeys.orEmpty()

internal fun ocNeighbors(cards: List<OcCardModel>, entryId: String): List<OcCardModel> {
    val index = cards.indexOfFirst { it.id == entryId }
    if (index < 0) return emptyList()
    return cards.subList((index - 1).coerceAtLeast(0), (index + 2).coerceAtMost(cards.size))
}

/**
 * DP-EXP-04: Resolves the next navigable step in an Ordem Certa journey for PostPlay reuse,
 * preserving the editorial sequence without modifying the addon or creating a parallel engine.
 */
internal data class OcNextStepSuggestion(
    val entryId: String,
    val title: String,
    val position: Int?,
    val reason: String?,
    val navigation: OcNavigation,
    val poster: String? = null,
    val backdrop: String? = null
)

internal fun ocNextNavigableStep(cards: List<OcCardModel>, currentEntryId: String): OcNextStepSuggestion? {
    val index = cards.indexOfFirst { it.id == currentEntryId }
    if (index < 0) return null
    val next = cards.drop(index + 1).firstOrNull { it.navigation != null && it.releaseStatus != "upcoming" }
        ?: return null
    val nav = next.navigation ?: return null
    return OcNextStepSuggestion(
        entryId = next.id,
        title = next.title,
        position = next.position,
        reason = next.reason,
        navigation = nav,
        poster = next.poster,
        backdrop = next.backdrop
    )
}

internal object OcActiveJourneyBridge {
    @Volatile
    private var lastJourneyCards: List<OcCardModel> = emptyList()

    @Volatile
    private var lastOpenedEntryId: String? = null

    fun record(cards: List<OcCardModel>, currentEntryId: String) {
        lastJourneyCards = cards
        lastOpenedEntryId = currentEntryId
    }

    fun nextStepFor(contentId: String?): OcNextStepSuggestion? {
        val cards = lastJourneyCards
        if (cards.isEmpty()) return null
        val matchedEntryId = contentId?.takeIf { it.isNotBlank() }?.let { cid ->
            cards.firstOrNull { card ->
                card.navigation?.imdbId.equals(cid, ignoreCase = true) ||
                    card.id.equals(cid, ignoreCase = true)
            }?.id
        } ?: lastOpenedEntryId ?: return null
        return ocNextNavigableStep(cards, matchedEntryId)
    }
}
