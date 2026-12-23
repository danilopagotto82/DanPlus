package com.nuvio.tv.core.ordemcerta

import com.nuvio.tv.domain.model.WatchedItem

internal sealed interface OcPage {
    data object Menu : OcPage
    data class Universe(val id: String) : OcPage
    data class Journey(val universeId: String, val variantId: String) : OcPage
}
internal data class OcProfileHistory(val profileId: String, val watched: List<WatchedItem>)
internal data class OcProgress(val completed: Int, val trackable: Int, val total: Int, val next: OcCardModel?,
    val watchedEntries: Set<String> = emptySet())
internal fun ocJourneyProgress(profileId: String, history: OcProfileHistory?, cards: List<OcCardModel>): OcProgress? {
    if (profileId.isBlank() || history?.profileId != profileId) return null
    fun trackable(c: OcCardModel): Boolean = c.navigation?.let {
        it.type == "movie" || it.type == "series" && it.season != null && it.episode != null
    } == true
    fun watched(c: OcCardModel): Boolean {
        val n = c.navigation ?: return false
        return trackable(c) && history.watched.any {
            (it.contentId == n.imdbId || it.contentId in c.watchIdentities) && when (n.type) {
                "movie" -> it.contentType == "movie" && it.season == null && it.episode == null
                "series" -> it.contentType in listOf("series","tv","episode") &&
                    it.season == n.season && it.episode == n.episode
                else -> false
            }
        }
    }
    val progressByContent = mutableMapOf<String, Boolean>()
    val completed = cards.filter { card ->
        if (!trackable(card)) false else card.contentId?.let { progressByContent.getOrPut(it) { watched(card) } } ?: watched(card)
    }.mapTo(hashSetOf()) { it.id }
    return OcProgress(completed.size,cards.count(::trackable),cards.size,
        cards.firstOrNull { it.id !in completed }?.takeIf(::trackable), completed)
}
internal data class OcRouteState(
    val profileId: String,
    val page: OcPage = OcPage.Menu,
    val focusByPage: Map<OcPage,String> = emptyMap(),
    val stack: List<OcPage> = emptyList()
) {
    fun changeProfile(id: String) = if (id == profileId) this else OcRouteState(id)
    fun rememberFocus(id: String) = copy(focusByPage = focusByPage + (page to id))
    fun push(destination: OcPage) = copy(page = destination, stack = stack + page)
    fun back(): OcRouteState = copy(page = stack.lastOrNull() ?: OcPage.Menu, stack = stack.dropLast(1))
}
internal data class OcShelf(val id: String, val title: String, val cards: List<OcCardModel>,
        val sectionTitle: String? = null, val subtitle: String? = null,
        val sectionSubtitle: String? = null, val categoryKey: String? = null)

    /** Themes reflect explicit wording in the supplied editorial context, not inferred franchise titles. */
    internal fun ocEditorialTheme(card: OcCardModel): String {
        val text = java.text.Normalizer.normalize(card.reason.orEmpty(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").lowercase(java.util.Locale.ROOT)
        val themes = listOf(
            "Super-heróis" to """\b(super[- ]?herois?|super[- ]?heroina?s?)\b""",
            "Espionagem" to """\b(espionagem|espiao|agentes secretos?)\b""",
            "Terror" to """\b(terror|horror|sobrenatural)\b""",
            "Ficção científica" to """\b(ficcao cientifica|sci-fi)\b""",
            "Fantasia" to """\b(fantasia|fantastico)\b""",
            "Animação e família" to """\b(animacao|animado|infantil)\b""",
            "Crime e suspense" to """\b(crime|policial|suspense|thriller)\b""",
            "Comédia" to """\b(comedia)\b""",
            "Ação" to """\b(acao)\b""",
            "Aventura" to """\b(aventura)\b"""
        )
        return themes.firstOrNull { (_, pattern) -> Regex(pattern).containsMatchIn(text) }?.first ?: "Outros universos"
    }

    /** No estimate is called a total: unknown positions make the corresponding duration unavailable. */
    internal fun ocRuntimeTotal(cards: List<OcCardModel>, known: Map<String, Int>, watched: Set<String> = emptySet()): Long? {
        if (cards.isEmpty()) return null
        val remaining = cards.filterNot { it.id in watched }
        if (remaining.any { (known[it.id] ?: 0) <= 0 }) return null
        return remaining.sumOf { known.getValue(it.id).toLong() }
    }
    

private fun ocCategory(card: OcCardModel): OcEditorialCategory =
    OcEditorialCategory.forId(card.id) ?: when (ocEditorialTheme(card)) {
        "Super-heróis" -> OcEditorialCategory.HEROES
        "Espionagem" -> OcEditorialCategory.SPY
        "Terror" -> OcEditorialCategory.HORROR
        "Ficção científica" -> OcEditorialCategory.SPACE
        "Fantasia" -> OcEditorialCategory.FANTASY
        "Animação e família" -> OcEditorialCategory.FAMILY
        "Crime e suspense" -> OcEditorialCategory.CRIME
        "Comédia" -> OcEditorialCategory.COMEDY
        "Ação" -> OcEditorialCategory.ACTION
        "Aventura" -> OcEditorialCategory.ADVENTURE
        else -> OcEditorialCategory.OTHER
    }

internal fun ocUniverseShelves(plans: List<OcUniversePlan>, recommended: Map<String, String>): List<OcShelf> {
    // Preserve profile filter meanings. Editorial display grouping is separate.
    fun hasRecommended(plan: OcUniversePlan) =
        recommended[plan.universe.id]?.let { id -> plan.journeys.any { it.id == id } } == true
    val grouped = plans.distinctBy { it.universe.id }.groupBy { plan ->
        when {
            hasRecommended(plan) -> "recommended"
            plan.journeys.size == 1 -> "single"
            else -> "multiple"
        }
    }
    return listOf("recommended", "single", "multiple").flatMap { id ->
        grouped[id].orEmpty().groupBy { plan ->
            val partition = ocMenuPresentationPartition(plan.universe.id, hasRecommended(plan), plan.journeys.size)
            (partition == "multiple") to ocCategory(plan.universe)
        }.entries.sortedWith(compareBy({ it.key.first }, { it.key.second.ordinal }))
            .mapIndexed { index, (key, part) ->
                val (isUniverse, category) = key
                OcShelf("$id:$index", category.label,
                    part.map { it.universe }.sortedBy { it.title.lowercase(java.util.Locale.ROOT) },
                    if (isUniverse) "Universos e continuidades" else "Cronologias",
                    category.subtitle,
                    if (isUniverse) "Diferentes caminhos, continuidades e realidades." else "Histórias conectadas para acompanhar na ordem ideal.",
                    category.name)
            }
    }
}

/** Merge only after profile filters: each card exactly once, stable genre keys. */
internal fun ocMergeMenuShelves(shelves: List<OcShelf>): List<OcShelf> =
    shelves.groupBy { it.sectionTitle to (it.categoryKey ?: it.title) }.entries
        .sortedWith(compareBy({ it.key.first == "Universos e continuidades" },
            { entry -> OcEditorialCategory.entries.firstOrNull { it.name == entry.key.second }?.ordinal ?: Int.MAX_VALUE }))
        .map { (key, parts) ->
            val id = if (key.first == "Universos e continuidades") "universes" else "chronologies"
            parts.first().copy(id = id + ":" + key.second,
                cards = parts.flatMap { it.cards }.distinctBy { it.id }.sortedBy { it.title.lowercase(java.util.Locale.ROOT) })
        }

internal fun ocFilterMenuShelves(shelves: List<OcShelf>, query: String,
    visibleJourneyNames: Map<String, List<String>>): List<OcShelf> {
    fun normalize(value: String) = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(java.util.Locale.ROOT).trim()
    val words = normalize(query).split(Regex("\\s+")).filter { it.isNotBlank() }
    if (words.isEmpty()) return shelves
    return shelves.mapNotNull { shelf ->
        val matches = shelf.cards.filter { card ->
            val names = normalize((listOf(card.title) + visibleJourneyNames[card.id].orEmpty()).joinToString(" "))
            words.all { names.contains(it) }
        }
        shelf.copy(cards = matches).takeIf { matches.isNotEmpty() }
    }
}

internal fun ocJourneyShelves(plan: OcUniversePlan, recommendedId: String?): List<OcShelf> {
    val mainIds = listOfNotNull(recommendedId, plan.primaryJourneyId, plan.defaultJourneyId).toSet()
    val main = plan.journeys.filter { it.id in mainIds }
    val release = plan.journeys.filter { it.id !in mainIds && it.orderKind == "release" }
    val others = plan.journeys.filter { it.id !in mainIds && it.orderKind != "release" }
    return listOf(
        OcShelf("main", "Por onde começar", main, subtitle = "Jornadas principais e recomendações editoriais."),
        OcShelf("alternatives", "Continuidades e jornadas alternativas", others, subtitle = "Escolha o caminho que deseja acompanhar."),
        OcShelf("release", "Ordem de lançamento", release, subtitle = "Acompanhe as obras na sequência de estreia.")
    ).filter { it.cards.isNotEmpty() }
}

/* Presentation only: keep each journey exactly once, and retain editorial identities. */
internal fun ocPersonalJourneyShelves(shelves: List<OcShelf>, selectedId: String?): List<OcShelf> {
    val selected = shelves.flatMap { it.cards }.firstOrNull { it.id == selectedId } ?: return shelves
    val remaining = shelves.map { it.copy(cards = it.cards.filterNot { card -> card.id == selected.id }) }
    val main = remaining.firstOrNull { it.id == "main" }
    return listOf(OcShelf("main", main?.title ?: "Jornada principal", listOf(selected) + main?.cards.orEmpty(),
        subtitle = main?.subtitle ?: "Sua jornada escolhida.")) +
        remaining.filter { it.id != "main" && it.cards.isNotEmpty() }
}

internal class OcIsolatedCatalog(
    val profileId: String, private val groups: OcSnapshot, private val journeys: OcSnapshot,
    details: Map<String,OcSnapshot>,
    private val completeChronologies: Map<String, String> = emptyMap(),
    private val compactNavigation: Map<String, OcNavigation> = emptyMap(),
    private val compactWatchIdentities: Map<String, Set<String>> = emptyMap(),
    private val alwaysOverview: Boolean = false,
    private val allowLookupWithoutJourney: Boolean = false,
    validatedPlans: Map<String, OcUniversePlan>? = null
) {
    private val details = java.util.concurrent.ConcurrentHashMap(details)
    // Derived models are scoped to this catalog instance and disappear with its session.
    private val plans by lazy { validatedPlans ?: ocUniversePlans(groups, journeys) }
    private val universeCards by lazy { groups.items.mapNotNull { ocCard(it, OcKind.GROUPS) } }
    private val menuShelves by lazy { ocUniverseShelves(universeCards.mapNotNull { plans[it.id] }, completeChronologies) }
    init { require(profileId.isNotBlank()) }
    internal fun hasJourney(id: String): Boolean = details.containsKey(id)
    internal fun acceptJourney(parent: String, id: String, snapshot: OcSnapshot): Boolean {
        if (!compatible(snapshot) || snapshot.attribution != groups.attribution ||
            alternatives(parent).none { it.id == id } ||
            snapshot.chronology?.get("parentUniverseId")?.asString != parent ||
            snapshot.chronology?.get("variantId")?.asString != id) return false
        details.putIfAbsent(id, snapshot.detached())
        return true
    }
    private fun compatible(s: OcSnapshot) = s.version == groups.version && s.sourceVersion == groups.sourceVersion
    fun universes(): List<OcCardModel> = universeCards
    fun universePlan(id: String): OcUniversePlan? = plans[id]
    fun alternatives(id: String): List<OcCardModel> = universePlan(id)?.journeys.orEmpty()
    fun entries(page: OcPage.Journey): List<OcCardModel> {
        if (alternatives(page.universeId).none { it.id == page.variantId }) return emptyList()
        val s = details[page.variantId] ?: return emptyList()
        val variant = s.chronology?.get("variantId")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        if (!compatible(s) || variant?.asString != page.variantId) return emptyList()
        return s.items.mapNotNull { row ->
            val card = ocCard(row, OcKind.DETAIL) ?: return@mapNotNull null
            val navigation = compactNavigation[card.id] ?: return@mapNotNull card
            card.copy(navigation = navigation, watchIdentities = compactWatchIdentities[card.id].orEmpty())
        }
    }
    fun signatureShelves(): List<OcShelf> = menuShelves

    fun signatureJourneyShelves(id: String): List<OcShelf> =
        universePlan(id)?.let { ocJourneyShelves(it, completeChronologies[id]) }.orEmpty()

    fun signatureRecommendedId(id: String): String? =
        completeChronologies[id]?.takeIf { key -> alternatives(id).any { it.id == key } }

    fun openUniverseOverview(state: OcRouteState, id: String): OcRouteState {
        if (state.profileId != profileId || state.page != OcPage.Menu) return state
        val plan = universePlan(id) ?: return state
        return if (alwaysOverview || plan.journeys.size > 1) state.rememberFocus(id).push(OcPage.Universe(id))
        else openUniverse(state, id)
    }

    fun openUniverse(state: OcRouteState, id: String): OcRouteState {
        if (state.profileId != profileId || universes().none { it.id == id }) return state
        val options = alternatives(id)
        if (options.isEmpty()) return state
        val recommended = completeChronologies[id]?.takeIf { key -> options.any { it.id == key } }
        if (recommended != null) return state.rememberFocus(id).push(OcPage.Journey(id, recommended))
        return state.rememberFocus(id).push(if (options.size == 1)
            OcPage.Journey(id,options.single().id) else OcPage.Universe(id))
    }
    fun openJourney(state: OcRouteState, variantId: String): OcRouteState {
        val p = state.page as? OcPage.Universe ?: return state
        if (state.profileId != profileId || alternatives(p.id).none { it.id == variantId }) return state
        return state.rememberFocus(variantId).push(OcPage.Journey(p.id,variantId))
    }
    fun detailNeighbors(lookup: OcSnapshot): List<OcCardModel> {
        val route = openLookup(OcRouteState(profileId), lookup)
        val page = route.page as? OcPage.Journey ?: return emptyList()
        if (allowLookupWithoutJourney && !hasJourney(page.variantId)) {
            val hit = ocDefaultForDetails(lookup.items) ?: return emptyList()
            val current = hit.getAsJsonObject("current") ?: return emptyList()
            return listOfNotNull(current.get("previous")?.takeIf { it.isJsonObject }?.asJsonObject,
                current, current.get("next")?.takeIf { it.isJsonObject }?.asJsonObject)
                .mapNotNull(::ocLookupNeighborCard)
        }
        return ocNeighbors(entries(page), route.focusByPage[page] ?: return emptyList())
    }

    fun openLookup(state: OcRouteState, lookup: OcSnapshot): OcRouteState {
        if (state.profileId != profileId || !compatible(lookup)) return state
        val hit = ocDefaultForDetails(lookup.items) ?: return state
        val universe = hit.get("parentUniverseId")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return state
        val variant = hit.get("variantId")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return state
        val page = OcPage.Journey(universe,variant)
        val occurrence = hit.get("current")?.takeIf { it.isJsonObject }?.asJsonObject?.get("entryId")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return state
        if (allowLookupWithoutJourney && !hasJourney(variant)) {
            val current = hit.getAsJsonObject("current") ?: return state
            val position = current.get("position")?.asInt ?: return state
            val total = hit.get("total")?.asInt ?: return state
            if (position !in 1..total || alternatives(universe).none { it.id == variant }) return state
            return state.push(page).rememberFocus(occurrence)
        }
        val target = details[variant]?.items?.singleOrNull {
            it.get("entryId")?.takeIf { v -> v.isJsonPrimitive && v.asJsonPrimitive.isString }?.asString == occurrence
        } ?: return state
        val current = hit.getAsJsonObject("current")
        // Validated feeds carry these fields on both projections. Never join conflicting occurrences.
        if (target.has("contentId") || current.has("contentId")) {
            for (field in listOf("contentId", "position", "type", "precision", "season", "episode", "navigation", "ids")) {
                if (target.get(field)?.takeUnless { it.isJsonNull } != current.get(field)?.takeUnless { it.isJsonNull }) return state
            }
        }
        if (entries(page).none { it.id == occurrence }) return state
        return state.push(page).rememberFocus(occurrence)
    }
}
internal fun ocDetailIntent(card: OcCardModel): OcNavigation? = card.navigation

/** An injected, profile-scoped session. No transport or authentication is created here. */
internal data class OcProtectedSession(
    val profileId: String,
    val profileRevision: Long,
    val historyGeneration: Long,
    val catalog: OcIsolatedCatalog,
    val history: OcProfileHistory?,
    val lookup: OcSnapshot? = null,
    val featuredUniverseId: String? = null,
    // Only a session that explicitly grants a searchable subset may surface it.
    val searchableUniverseIds: Set<String> = emptySet(),
    val attributionNotice: String? = null,
    val loadJourney: (suspend (OcPage.Journey) -> Boolean)? = null,
    val lookupChoices: List<com.google.gson.JsonObject> = emptyList(),
    val lookupAll: OcSnapshot? = null,
    val resolveArtworkRepresentative: (suspend (String) -> OcCardModel?)? = null,
    val authorizedNow: () -> Boolean = { true }
)

/** Details-only preference. Never label release order as narrative. */
internal fun ocNarrativeDetailChoice(catalog: OcIsolatedCatalog, choices: List<com.google.gson.JsonObject>): com.google.gson.JsonObject? {
    fun text(row: com.google.gson.JsonObject, key: String) = row.get(key)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isString
    }?.asString
    val parent = choices.mapNotNull { text(it, "parentUniverseId") }.distinct().singleOrNull() ?: return null
    val plan = catalog.universePlan(parent) ?: return null
    val candidates = choices.mapNotNull { hit ->
        val variant = text(hit, "variantId") ?: return@mapNotNull null
        if (plan.journeys.singleOrNull { it.id == variant }?.orderKind != "editorial") return@mapNotNull null
        val total = hit.get("total")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asInt?.takeIf { it > 0 } ?: return@mapNotNull null
        val current = hit.get("current")?.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
        val position = current.get("position")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asInt ?: return@mapNotNull null
        if (position !in 1..total || text(current, "entryId").isNullOrBlank()) return@mapNotNull null
        hit to total
    }
    val max = candidates.maxOfOrNull { it.second } ?: return null
    val longest = candidates.filter { it.second == max }.map { it.first }
    return longest.singleOrNull() ?: listOfNotNull(
        plan.defaultJourneyId.takeIf { plan.defaultOrderKind == "editorial" }, plan.primaryJourneyId
    ).firstNotNullOfOrNull { preferred -> longest.singleOrNull { text(it, "variantId") == preferred } }
}

internal fun ocSelectLookupOccurrence(session: OcProtectedSession, variant: String, occurrence: String): OcProtectedSession? {
    if (!session.authorizedNow()) return null
    val all = session.lookupAll ?: return null
    val hit = session.lookupChoices.singleOrNull {
        it.get("variantId")?.asString == variant && it.getAsJsonObject("current")?.get("entryId")?.asString == occurrence
    } ?: return null
    val parent = hit.get("parentUniverseId")?.asString ?: return null
    val selected = all.copy(items = listOf(hit.deepCopy().apply { addProperty("defaultForDetails", true) }))
    val route = session.catalog.openLookup(OcRouteState(session.profileId), selected)
    return session.copy(lookup = selected).takeIf { route.page == OcPage.Journey(parent,variant) && it.authorizedNow() }
}

internal fun ocProtectedRouteState(
    enabled: Boolean, activeProfileId: String, activeRevision: Long,
    activeHistoryGeneration: Long, session: OcProtectedSession?
): OcRouteState? {
    if (!enabled || activeProfileId.isBlank() || session == null ||
        session.profileId != activeProfileId || session.catalog.profileId != activeProfileId ||
        !session.authorizedNow() || session.profileRevision != activeRevision || session.historyGeneration != activeHistoryGeneration ||
        (session.history != null && session.history.profileId != activeProfileId)) return null
    val initial = OcRouteState(activeProfileId)
    return session.lookup?.let { session.catalog.openLookup(initial, it) } ?: initial
}

// Entry provenance prevents accidental reuse of another title's lookup.
internal fun ocEntryState(
    enabled: Boolean, profileId: String, revision: Long, generation: Long,
    session: OcProtectedSession?, origin: String, id: String = "", type: String = ""
): OcRouteState? {
    val s = session ?: return null
    if (ocProtectedRouteState(enabled,profileId,revision,generation,s) == null) return null
    val initial = OcRouteState(profileId)
    return when(origin) {
        "menu" -> initial
        "search" -> if (id.isNotBlank() && id in s.searchableUniverseIds)
            s.catalog.openUniverse(initial, id).takeUnless { it.page == OcPage.Menu } else null
        "home" -> if (id.isNotBlank() && id == s.featuredUniverseId)
            s.catalog.openUniverse(initial,id).takeUnless { it.page == OcPage.Menu } else null
        "detail" -> {
            val lookup = s.lookup ?: return null
            val hit = ocDefaultForDetails(lookup.items) ?: return null
            val current = hit.get("current")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            val ids = current.get("ids")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            val sameId = if (id.startsWith("tt")) ids.get("imdb")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString == id
                else if (id.startsWith("tmdb:")) ids.get("tmdb")?.takeIf { it.isJsonPrimitive &&
                    (it.asJsonPrimitive.isString || it.asJsonPrimitive.isNumber) }?.asString == id.removePrefix("tmdb:") else false
            val kind = current.get("type")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            val coordinate = type.substringBefore('|').split(':')
            val baseType = coordinate.first()
            val exactEpisode = baseType != "episode" || coordinate.size == 3 &&
                current.get("season")?.takeUnless { it.isJsonNull }?.asInt == coordinate[1].toIntOrNull() &&
                current.get("episode")?.takeUnless { it.isJsonNull }?.asInt == coordinate[2].toIntOrNull()
            if (!sameId || !exactEpisode || !(baseType == "movie" && kind == "movie" ||
                baseType in listOf("series","tv","episode") && kind in listOf("series","episode"))) return null
            s.catalog.openLookup(initial,lookup).takeUnless { it.page == OcPage.Menu }
        }
        else -> null
    }
}
internal fun ocFeaturedCard(session: OcProtectedSession): OcCardModel? =
    session.catalog.universes().takeIf { session.authorizedNow() }?.singleOrNull { it.id == session.featuredUniverseId }

internal fun OcProtectedSession.searchUniverses(query: String): List<OcCardModel> {
    val term = query.trim()
    if (!authorizedNow() || term.isEmpty() || searchableUniverseIds.isEmpty() || catalog.profileId != profileId) return emptyList()
    return catalog.universes().asSequence()
        .filter { it.id in searchableUniverseIds && it.title.contains(term, ignoreCase = true) }
        .filter { catalog.universePlan(it.id) != null }
        .distinctBy { it.id }.take(12).toList()
}
