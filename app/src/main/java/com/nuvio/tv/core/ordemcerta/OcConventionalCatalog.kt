package com.nuvio.tv.core.ordemcerta

import android.os.SystemClock
import com.google.gson.JsonObject
import com.nuvio.tv.core.network.PrivateAdapterHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.Request

private val familyVersion = Regex("[a-f0-9]{64}")
private val familyVariant = Regex("r[0-9]+:[a-z0-9_:-]{1,200}")
private val familyCatalogPath = Regex("/family/api/oc-compact/v1/catalog/all/oc\\.family\\.[a-f0-9]{64}\\.r[0-9]+:[a-z0-9_:-]{1,200}(/skip=[0-9]{1,8})?\\.json")

internal fun ocFamilyCatalogUrl(url: HttpUrl, origin: HttpUrl): Boolean {
    if (!url.isHttps || url.host != origin.host || url.port != 443 ||
        url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return false
    if (url.encodedPath == OC_COMPACT_FAMILY_PATH + "/manifest.json" ||
        familyCatalogPath.matches(url.encodedPath)) return url.query == null
    if (url.encodedPath != OC_COMPACT_FAMILY_PATH + "/lookup") return false
    return runCatching {
        val p = url.queryParameterNames.associateWith { k -> url.queryParameterValues(k).single() ?: error("missing") }
        val q = OcQuery(OcKind.LOOKUP, provider = p["provider"], type = p["type"], id = p["id"],
            season = p["season"]?.toInt(), episode = p["episode"]?.toInt())
        val version = requireNotNull(p["version"])
        familyVersion.matches(version) && listOfNotNull(q.season, q.episode).all { it in 1..999 } &&
            (q.provider != "tmdb" || q.id?.matches(Regex("[1-9][0-9]{0,8}")) == true) &&
            p == q.parameters(p.getValue("offset").toInt(), p.getValue("limit").toInt(), version)
    }.getOrDefault(false)
}

private fun JsonObject.rows(k: String): List<JsonObject> = getAsJsonArray(k).map { it.asJsonObject }
private fun JsonObject.requiredText(k: String): String = requireNotNull(ocText(k)).also { require(it.isNotBlank()) }
private fun JsonObject.count(k: String): Int = requireNotNull(ocLong(k)).also { require(it in 0..100000) }.toInt()
private fun JsonObject.privateEditorial() {
    require(get("distributionApproved")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && !it.asBoolean } == true)
}
internal data class OcConventionalManifest(val groups: OcSnapshot, val journeys: OcSnapshot,
    val catalogIds: Map<String, String>, val totals: Map<String, Int>,
    val plans: Map<String, OcUniversePlan>)

internal fun ocReadConventionalManifest(raw: String, pinned: String, anonymous: Boolean = false): OcConventionalManifest {
    val m = requireNotNull(ocJson(raw))
    require(m.requiredText("id") == "br.danplus.ordemcerta.family" && m.requiredText("version").isNotBlank())
    require(m.getAsJsonArray("resources").map { it.asString } == listOf("catalog"))
    val oc = m.getAsJsonObject("oc")
    oc.privateEditorial()
    require(oc.requiredText("contract") == "oc-r28-family-addon-v1" && oc.count("schemaVersion") == 2)
    require(oc.requiredText("visibility") == (if (anonymous) "anonymous-read" else "private") && oc.requiredText("metadataPolicy") == "resolve-in-danplus")
    val version = oc.requiredText("version")
    val source = oc.requiredText("sourceVersion")
    require(familyVersion.matches(version) && version == pinned && familyVersion.matches(source) &&
        (anonymous || source == OcCompactRemoteBinding.sourceHash))
    val groups = oc.rows("universes")
    val journeys = oc.rows("journeys")
    val counts = oc.getAsJsonObject("counts")
    val credit = oc.getAsJsonObject("attribution")
    require(credit.requiredText("name") == "TMDB" && credit.requiredText("notice").isNotBlank())
    require(credit.rows("additional").any { it.requiredText("name") == "TVmaze" })
    require(groups.isNotEmpty() && groups.size == counts.count("universes") && journeys.size == counts.count("journeys"))
    require(groups.map { it.requiredText("id") }.toSet().size == groups.size)
    val byVariant = journeys.associateBy { it.requiredText("variantId") }
    require(byVariant.size == journeys.size && journeys.sumOf { it.count("total") } == counts.count("positions"))
    val gs = OcSnapshot(version, source, credit, groups, null)
    val js = OcSnapshot(version, source, credit, journeys, null)
    val plans = ocUniversePlans(gs, js)
    val members = groups.flatMap { g ->
        requireNotNull(plans[g.requiredText("id")]).journeys.map { it.id }
    }
    require(members.size == journeys.size && members.toSet() == byVariant.keys)
    val descriptors = m.rows("catalogs")
    require(descriptors.size == journeys.size)
    val ids = linkedMapOf<String, String>()
    for (c in descriptors) {
        val d = c.getAsJsonObject("oc")
        val v = d.requiredText("variantId")
        val j = requireNotNull(byVariant[v])
        require(familyVariant.matches(v) && c.requiredText("type") == "all" && c.count("pageSize") == 20)
        require(c.get("showInHome")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && !it.asBoolean } == true)
        require(d.requiredText("universeId") == j.requiredText("parentUniverseId") && d.count("total") == j.count("total"))
        val id = c.requiredText("id")
        require(id == "oc.family.$version.$v" && ids.put(v, id) == null)
    }
    return OcConventionalManifest(gs, js, ids, byVariant.mapValues { it.value.count("total") }, plans)
}

/** Reuse only a complete, already contract-checked first page from this exact manifest. */
internal fun ocCompleteArtworkPage(m: OcConventionalManifest, page: OcPage.Journey,
    oc: JsonObject, chronology: JsonObject, entries: List<JsonObject>, navigableCount: Int): OcSnapshot? =
    runCatching {
        val total = requireNotNull(m.totals[page.variantId])
        require(oc.count("skip") == 0 && oc.get("nextSkip")?.isJsonNull == true)
        require(oc.count("total") == total && entries.size == total && oc.count("navigableTotal") == navigableCount)
        require(chronology.requiredText("parentUniverseId") == page.universeId &&
            chronology.requiredText("variantId") == page.variantId)
        val snapshot = OcSnapshot(m.groups.version, m.groups.sourceVersion, m.groups.attribution, entries, chronology)
        OcContractConsumer({ _, _, _, _, _ -> OcResponse(403, "", "") }).validateSnapshot(
            OcQuery(OcKind.DETAIL, variantId = page.variantId), snapshot)
        snapshot
    }.getOrNull()

/** One owner-bound reader; normal metadata/navigation remain in the existing UI.
 * No persistent catalog copy, no new authentication, no admin, stream or meta route. */
internal class OcConventionalReader(private val grant: OcCompactOAuthGrant?,
    private val profile: OcFamilyProfile,
    private val anonymous: OcAnonymousRead? = null) {
    init { require((grant == null) == (anonymous != null)) }
    private val mutex = Mutex()
    private var cached: OcProtectedSession? = null
    @Volatile private var manifest: OcConventionalManifest? = null
    private val expiry = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val expiresAtElapsedMs = expiry.asStateFlow()
    @Volatile private var deadline = 0L
        set(value) { field = value; expiry.value = value }
    @Volatile private var invalid = false
    private val origin = anonymous?.manifest ?: OcCompactRemoteBinding.origin
    private val basePath = if (anonymous != null) origin.encodedPath.removeSuffix("/manifest.json") else OC_COMPACT_FAMILY_PATH
    private companion object {
        private val anonymousCooldown = java.util.concurrent.ConcurrentHashMap<String, Long>()
    }
    private val lookupCache = OcMemoryCache()
    private val artworkRepresentatives = mutableMapOf<String, OcCardModel?>()
    private fun alive() = !invalid && (anonymous?.current?.invoke() ?: (grant?.current() == true)) &&
        SystemClock.elapsedRealtime() < minOf(deadline, grant?.expiresAt() ?: Long.MAX_VALUE)
    private fun invalidate() {
        invalid = true; deadline = 0L; lookupCache.clearProfile(profile.id)
        anonymous?.onInvalidated?.invoke()
    }
    private suspend fun get(url: HttpUrl, version: String? = null, optionalArtwork: Boolean = false): PrivateAdapterHttp.Result? {
        val read = anonymous
        if (read != null) {
            if (invalid || !read.current() || !ocAnonymousReadUrl(url, read.manifest)) return null
            if (SystemClock.elapsedRealtime() < (anonymousCooldown[read.manifest.host] ?: 0L)) return null
            val response = read.repository.readEditorialDocument(url.toString()) ?: return null
            if (!read.current()) return null
            when (response.status) {
                409 -> { invalidate(); read.onSnapshotChanged(); return null }
                429 -> {
                    val seconds = response.headers["Retry-After"]?.toLongOrNull()?.coerceIn(1L, 86400L) ?: 60L
                    anonymousCooldown[read.manifest.host] = SystemClock.elapsedRealtime() + seconds * 1000L
                    return null
                }
                503 -> return null
                // A missing optional cover does not revoke an already validated catalogue.
                // Authorization and snapshot/version failures still invalidate normally.
                404 -> { if (!optionalArtwork) invalidate(); return null }
                200 -> Unit
                else -> { invalidate(); return null }
            }
            val pin = response.headers.values("x-oc-snapshot").singleOrNull()
            if (response.body == null || pin == null || !familyVersion.matches(pin) ||
                version != null && pin != version) { invalidate(); return null }
            deadline = Long.MAX_VALUE
            return PrivateAdapterHttp.Result(response.status, response.headers, response.body)
        }
        val grant = requireNotNull(grant)
        if (invalid || !grant.ensureFresh()) { invalidate(); return null }
        val request = grant.authorizeFamilyCatalog(Request.Builder().url(url).get()
            .header("Accept", "application/json").build()) ?: return null
        val response = PrivateAdapterHttp.exchange(PrivateAdapterHttp.call(request), 512000) ?: return null
        if (response.code == 409) { deadline = 0L; return null }
        if (response.code in 300..499 && response.code != 429) { invalidate(); return null }
        if (response.code != 200 || !grant.current()) return null
        if (response.headers["cache-control"]?.contains("no-store", ignoreCase = true) != true) {
            invalidate(); return null
        }
        val pin = response.headers.values("x-oc-snapshot").singleOrNull()
        val until = response.headers.values("x-oc-authorization-expires-ms").singleOrNull()?.toLongOrNull()
        if (pin == null || !familyVersion.matches(pin) || version != null && version != pin || until == null) {
            invalidate(); return null
        }
        val lease = OcRemoteCompactPolicy.deadline(until, System.currentTimeMillis(),
            SystemClock.elapsedRealtime(), grant.expiresAt())
        if (lease <= SystemClock.elapsedRealtime()) { invalidate(); return null }
        deadline = if (version == null) lease else minOf(deadline, lease)
        return response.takeIf { alive() }
    }
    // Manual retry in OcCompactSessionHost recreates this owner-bound reader.
    // Keep a single loading path and validate the manifest pin in get/read.
    suspend fun open(onProgress: (OcAddonLoadProgress) -> Unit = {}): OcProtectedSession? = mutex.withLock {
        cached?.takeIf { it.authorizedNow() }?.let { return@withLock it }
        if (invalid) return@withLock null
        cached = null
        manifest = null
        artworkRepresentatives.clear()
        lookupCache.clearProfile(profile.id)
        val response = get(checkNotNull(origin.resolve(basePath + "/manifest.json"))) ?: return@withLock null
        onProgress(OcAddonLoadProgress("Verificando manifesto..."))
        val snapshotPin = response.headers.values("x-oc-snapshot").singleOrNull() ?: run { invalidate(); return@withLock null }
        val m = runCatching { ocReadConventionalManifest(requireNotNull(response.body),
            snapshotPin, anonymous = anonymous != null) }.getOrElse { invalidate(); return@withLock null }
        val totalGroups = m.groups.items.size
        onProgress(OcAddonLoadProgress("Organizando universos e jornadas...", 0, totalGroups))
        val recommended = m.groups.items.mapIndexedNotNull { index, g ->
            val id = g.requiredText("id")
            val result = m.plans[id]?.defaultJourneyId?.let { id to it }
            onProgress(OcAddonLoadProgress("Organizando universos e jornadas...", index + 1,
                totalGroups, g.ocText("title")))
            result
        }.toMap()
        val catalog = OcIsolatedCatalog(profile.id, m.groups, m.journeys, emptyMap(), recommended,
            alwaysOverview = true, allowLookupWithoutJourney = anonymous != null, validatedPlans = m.plans)
        // Warm only the already validated presentation in memory; no extra HTTP or disk cache.
        catalog.signatureShelves()
        manifest = m
        val artworkResolver: (suspend (String) -> OcCardModel?)? = if (anonymous == null) null else { cardId ->
            withContext(Dispatchers.IO) { representative(catalog, cardId) }
        }
        val session = OcProtectedSession(profile.id, profile.revision, profile.historyGeneration,
            catalog, null, featuredUniverseId = null, searchableUniverseIds = emptySet(),
            attributionNotice = m.groups.attribution.requiredText("notice") + " | TVmaze",
            loadJourney = { page -> withContext(Dispatchers.IO) { detail(catalog, page) } },
            resolveArtworkRepresentative = artworkResolver,
            authorizedNow = { alive() && manifest === m })
        if (!session.authorizedNow()) return@withLock null
        cached = session
        session
    }
    /** Resolve only one visible card, never walk the catalogue for artwork. */
    private suspend fun representative(catalog: OcIsolatedCatalog, cardId: String): OcCardModel? = mutex.withLock {
        val m = manifest ?: return@withLock null
        if (anonymous == null || !alive() || cached?.catalog !== catalog) return@withLock null
        val group = catalog.universePlan(cardId)
        val variant = if (group != null) group.defaultJourneyId ?: group.primaryJourneyId
            ?: group.journeys.firstOrNull()?.id else cardId
        val journey = m.journeys.items.singleOrNull { it.ocText("variantId") == variant } ?: return@withLock null
        val parent = journey.ocText("parentUniverseId") ?: return@withLock null
        val page = OcPage.Journey(parent, variant ?: return@withLock null)
        val id = m.catalogIds[page.variantId] ?: return@withLock null
        val total = m.totals[page.variantId] ?: return@withLock null
        ocArtworkRepresentative(catalog.entries(page).asSequence())?.let { return@withLock it }
        if (artworkRepresentatives.containsKey(page.variantId)) return@withLock artworkRepresentatives[page.variantId]
        try {
            val url = origin.newBuilder().encodedPath("$basePath/catalog/all/$id.json").build()
            val response = get(url, m.groups.version, optionalArtwork = true) ?: return@withLock null
            val body = requireNotNull(ocJson(response.body))
            val oc = body.getAsJsonObject("oc")
            oc.privateEditorial()
            require(oc.requiredText("contract") == "oc-r28-family-addon-v1" &&
                oc.requiredText("version") == m.groups.version && oc.requiredText("sourceVersion") == m.groups.sourceVersion &&
                oc.requiredText("variantId") == page.variantId && oc.count("total") == total &&
                oc.count("skip") == 0 && oc.getAsJsonObject("attribution") == m.groups.attribution)
            val ch = oc.getAsJsonObject("chronology")
            require(ch.requiredText("parentUniverseId") == parent && ch.requiredText("variantId") == page.variantId)
            val metas = body.rows("metas")
            val entries = oc.rows("entries")
            val actual = entries.filter { !it.get("navigation").isJsonNull }
            require(metas.size <= 20 && entries.size <= total && actual.size == metas.size)
            metas.zip(actual).forEach { (meta, entry) ->
                val nav = requireNotNull(ocNavigation(entry))
                val ext = meta.getAsJsonObject("oc")
                require(meta.requiredText("id") == nav.imdbId && meta.requiredText("type") == nav.type &&
                    ext.requiredText("entryId") == entry.requiredText("entryId") &&
                    ext.get("navigation") == entry.get("navigation"))
            }
            if (!alive() || manifest !== m) return@withLock null
            val selected = ocArtworkRepresentative(actual.asSequence().mapNotNull { ocCard(it, OcKind.DETAIL) })
            // A complete first page already fetched for artwork can serve a later journey click.
            // Promote only after the same complete-detail validation; never cache a partial page.
            val complete = ocCompleteArtworkPage(m, page, oc, ch, entries, metas.size)
            if (complete != null && alive() && manifest === m)
                catalog.acceptJourney(page.universeId, page.variantId, complete)
            artworkRepresentatives[page.variantId] = selected
            selected
        } catch (c: kotlinx.coroutines.CancellationException) { throw c }
        catch (_: Exception) { null }
    }

    internal suspend fun detail(catalog: OcIsolatedCatalog, page: OcPage.Journey): Boolean = mutex.withLock {
        val m = manifest ?: return@withLock false
        if (!alive() || cached?.catalog !== catalog) return@withLock false
        if (catalog.hasJourney(page.variantId)) return@withLock true
        val id = m.catalogIds[page.variantId] ?: return@withLock false
        val total = m.totals[page.variantId] ?: return@withLock false
        val rows = mutableListOf<JsonObject>()
        var chronology: JsonObject? = null
        var navigable = -1
        fun validatePage(skip: Int, rawBody: String?): Pair<List<JsonObject>, Int?> {
            val body = requireNotNull(ocJson(rawBody))
            val oc = body.getAsJsonObject("oc")
            oc.privateEditorial()
            require(oc.requiredText("contract") == "oc-r28-family-addon-v1" &&
                oc.requiredText("version") == m.groups.version && oc.requiredText("sourceVersion") == m.groups.sourceVersion &&
                oc.requiredText("variantId") == page.variantId && oc.count("total") == total &&
                oc.count("skip") == skip && oc.getAsJsonObject("attribution") == m.groups.attribution)
            val ch = oc.getAsJsonObject("chronology")
            require(ch.requiredText("parentUniverseId") == page.universeId && ch.requiredText("variantId") == page.variantId)
            if (chronology == null) chronology = ch else require(chronology == ch)
            val metas = body.rows("metas")
            val entries = oc.rows("entries")
            require(metas.size <= 20 && rows.size + entries.size <= total)
            val n = oc.count("navigableTotal")
            if (navigable < 0) navigable = n else require(navigable == n)
            val actual = entries.filter { !it.get("navigation").isJsonNull }
            require(actual.size == metas.size && skip + metas.size <= n)
            metas.zip(actual).forEach { (meta, entry) ->
                val nav = requireNotNull(ocNavigation(entry))
                val ext = meta.getAsJsonObject("oc")
                require(meta.requiredText("id") == nav.imdbId && meta.requiredText("type") == nav.type &&
                    ext.requiredText("entryId") == entry.requiredText("entryId") &&
                    ext.get("navigation") == entry.get("navigation"))
            }
            val next = oc.get("nextSkip")
            require(next != null)
            val nextSkip = if (next.isJsonNull) {
                require(skip + metas.size == n)
                null
            } else {
                require(metas.isNotEmpty() && next.asInt == skip + metas.size && next.asInt < n)
                next.asInt
            }
            return entries to nextSkip
        }
        try {
            val firstPath = "$basePath/catalog/all/$id.json"
            val firstResponse = get(origin.newBuilder().encodedPath(firstPath).build(), m.groups.version) ?: return@withLock false
            val (firstEntries, firstNextSkip) = validatePage(0, firstResponse.body)
            rows.addAll(firstEntries)
            if (firstNextSkip != null && navigable > firstNextSkip) {
                val pageStep = firstNextSkip.coerceAtLeast(1)
                val remainingSkips = generateSequence(firstNextSkip) { it + pageStep }.takeWhile { it < navigable }.toList()
                val gate = Semaphore(4)
                val fetchedPages = coroutineScope {
                    remainingSkips.map { targetSkip ->
                        async {
                            gate.withPermit {
                                val path = "$basePath/catalog/all/$id/skip=$targetSkip.json"
                                targetSkip to get(origin.newBuilder().encodedPath(path).build(), m.groups.version)?.body
                            }
                        }
                    }.awaitAll()
                }
                for ((targetSkip, pageBody) in fetchedPages) {
                    if (pageBody == null) return@withLock false
                    val (pageEntries, _) = validatePage(targetSkip, pageBody)
                    rows.addAll(pageEntries)
                }
            }
            require(rows.size == total)
            val snapshot = OcSnapshot(m.groups.version, m.groups.sourceVersion, m.groups.attribution, rows, chronology)
            OcContractConsumer({ _, _, _, _, _ -> OcResponse(403, "", "") }).validateSnapshot(
                OcQuery(OcKind.DETAIL, variantId = page.variantId), snapshot)
            alive() && catalog.acceptJourney(page.universeId, page.variantId, snapshot)
        } catch (c: kotlinx.coroutines.CancellationException) { throw c }
        catch (_: Exception) { invalidate(); false }
    }
    suspend fun lookup(session: OcProtectedSession, query: OcQuery, selection: Pair<String, String>? = null,
        narrativePreview: Boolean = false): OcProtectedSession? {
        val snapshot = mutex.withLock {
            val m = manifest ?: return@withLock null
            if (!alive() || cached !== session || query.kind != OcKind.LOOKUP) return@withLock null
            lookupCache.read(profile.id, query)?.takeIf {
                it.version == m.groups.version && it.sourceVersion == m.groups.sourceVersion
            }?.let { return@withLock it }
            runInterruptible(Dispatchers.IO) {
                val consumer = OcContractConsumer({ _, q, offset, limit, _ ->
                    val url = origin.newBuilder().encodedPath(basePath + "/lookup").apply {
                        q.parameters(offset, limit, m.groups.version).forEach { (k,v) -> addQueryParameter(k,v) }
                    }.build()
                    val response = runBlocking { get(url, m.groups.version) }
                    if (response == null) OcResponse(403, "", "") else OcResponse(200, "application/json", response.body.orEmpty())
                }, lookupCache)
                (consumer.load(OcSession(profile.id, true), query) { v ->
                    alive() && (v == null || v == m.groups.version)
                } as? OcResult.Ready)?.snapshot?.takeIf {
                    it.version == m.groups.version && it.sourceVersion == m.groups.sourceVersion &&
                        it.attribution.ocText("name") == m.groups.attribution.ocText("name") &&
                        it.attribution.ocText("notice") == m.groups.attribution.ocText("notice") &&
                        it.attribution.rows("additional").any { credit -> credit.ocText("name") == "TVmaze" }
                }
            }
        } ?: return null
        if (!session.authorizedNow() || snapshot.items.isEmpty()) return null
        val choices = snapshot.items.filter { hit ->
            val parent = hit.ocText("parentUniverseId") ?: return@filter false
            val variant = hit.ocText("variantId") ?: return@filter false
            session.catalog.alternatives(parent).any { it.id == variant } &&
                (anonymous == null || ocAnonymousLookupHit(hit, manifest?.totals?.get(variant)))
        }
        if (choices.size != snapshot.items.size ||
            (anonymous != null && choices.map { it.requiredText("variantId") to it.getAsJsonObject("current").requiredText("entryId") }.distinct().size != choices.size)) { invalidate(); return null }
        val hit = if (selection != null) choices.singleOrNull {
            it.ocText("variantId") == selection.first && it.getAsJsonObject("current").ocText("entryId") == selection.second
        } else if (narrativePreview) ocNarrativeDetailChoice(session.catalog, choices)
        else ocDefaultForDetails(choices) ?: choices.singleOrNull()
        if (hit == null) return if (selection == null) session.copy(lookupChoices = choices, lookupAll = snapshot) else null
        val selected = snapshot.copy(items = listOf(hit.deepCopy().apply { addProperty("defaultForDetails", true) }))
        val page = OcPage.Journey(hit.requiredText("parentUniverseId"), hit.requiredText("variantId"))
        // The anonymous lookup already contains the exact occurrence and neighbors.
        // Catalog pages load only when the user enters the journey.
        if (anonymous == null && !withContext(Dispatchers.IO) { detail(session.catalog, page) }) return null
        if (!session.authorizedNow()) return null
        return session.copy(lookup = selected, lookupChoices = choices, lookupAll = snapshot).takeIf {
            it.catalog.openLookup(OcRouteState(profile.id), selected).page == page
        }
    }
}
