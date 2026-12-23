package com.nuvio.tv.core.ordemcerta

import com.google.gson.JsonObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class OcFamilyProfile(val id: String, val revision: Long, val historyGeneration: Long)

/** The authenticated family adapter supplies the principal, pinned edition and editorial scope.
 * Grant identity changes on renewal/revocation. A local Android profile alone carries no authority. */
internal class OcFamilyGrant(
    val principalId: String,
    val profileId: String,
    val profileRevision: Long,
    val expiresAtElapsedMs: Long,
    val version: String,
    val sourceVersion: String,
    universeIds: Set<String>,
    searchableUniverseIds: Set<String> = emptySet(),
    val featuredUniverseId: String? = null
) {
    val universes = universeIds.toSet()
    val searchable = searchableUniverseIds.toSet()

    fun admits(profile: OcFamilyProfile, elapsedMs: Long): Boolean =
        principalId.isNotBlank() && profileId.isNotBlank() && profile.id == profileId &&
            profile.revision == profileRevision && profileRevision >= 0 && profile.historyGeneration >= 0 &&
            elapsedMs in 0 until expiresAtElapsedMs &&
            version.matches(OC_FAMILY_EDITION_HASH) && sourceVersion.matches(OC_FAMILY_EDITION_HASH) &&
            universes.isNotEmpty() && universes.none(String::isBlank) &&
            universes.containsAll(searchable) && (featuredUniverseId == null || featuredUniverseId in universes)
}

private val OC_FAMILY_EDITION_HASH = Regex("[a-fA-F0-9]{64}")

/** GET on the independently authorized family read service. The adapter maps kind to its
 * approved route, binds the live credential to grant identity, refuses redirects and supports
 * interruption. No endpoint, credential, administrative transport or provider is installed. */
internal interface OcFamilyProvider {
    val activeGrant: StateFlow<OcFamilyGrant?>
    fun get(grant: OcFamilyGrant, kind: OcKind, variantId: String?, parameters: Map<String, String>): OcResponse
}

internal class OcFamilyConsumer(
    private val provider: OcFamilyProvider,
    private val grant: OcFamilyGrant,
    private val profile: OcFamilyProfile,
    private val currentProfile: () -> OcFamilyProfile?,
    private val elapsedMs: () -> Long
) {
    private val memory = OcMemoryCache()
    private val revoked = MutableStateFlow(false)
    val revocations = revoked.asStateFlow()
    private val authorization: () -> Boolean = ::isLive

    fun isLive(): Boolean = !revoked.value && provider.activeGrant.value === grant &&
        currentProfile() == profile && grant.admits(profile, elapsedMs())

    fun revoke() = synchronized(memory) {
        revoked.value = true
        memory.clearProfile(profile.id)
    }

    private val cache = object : OcCache {
        override fun read(profileId: String, query: OcQuery): OcSnapshot? = synchronized(memory) {
            if (profileId == profile.id && isLive()) memory.read(profileId, query) else null
        }

        override fun write(profileId: String, query: OcQuery, snapshot: OcSnapshot) = synchronized(memory) {
            check(profileId == profile.id && isLive())
            memory.write(profileId, query, snapshot)
        }

        override fun clearProfile(profileId: String) {
            if (profileId == profile.id) revoke()
        }
    }

    private val consumer = OcContractConsumer(
        transport = { _, query, offset, limit, version ->
            if (Thread.currentThread().isInterrupted || !isLive() || version != null && version != grant.version) {
                OcResponse(403, "", "")
            } else {
                provider.get(grant, query.kind, query.variantId, query.parameters(offset, limit, grant.version))
                    .also { if (it.status in listOf(302, 401, 403)) revoke() }
            }
        },
        cache = cache,
        validateScope = ::validateScope
    )

    private fun JsonObject.text(field: String): String? =
        get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun validateScope(query: OcQuery, snapshot: OcSnapshot) {
        require(snapshot.version == grant.version && snapshot.sourceVersion == grant.sourceVersion)
        val field = when (query.kind) {
            OcKind.GROUPS -> "id"
            OcKind.DETAIL -> {
                val parent = snapshot.chronology?.text("parentUniverseId")
                require(parent != null && parent in grant.universes)
                return
            }
            OcKind.JOURNEYS, OcKind.LOOKUP -> "parentUniverseId"
        }
        require(snapshot.items.all { item -> item.text(field)?.let(grant.universes::contains) == true })
    }

    private fun load(query: OcQuery): OcSnapshot? {
        if (!isLive()) return null
        val result = consumer.load(OcSession(profile.id, authorized = true), query) { version ->
            !Thread.currentThread().isInterrupted && isLive() && (version == null || grant.version == version)
        }
        return (result as? OcResult.Ready)?.snapshot?.takeIf { isLive() }
    }

    fun catalog(): OcProtectedSession? {
        val groups = load(OcQuery(OcKind.GROUPS)) ?: return null
        if (groups.items.isEmpty()) return null
        val journeys = load(OcQuery(OcKind.JOURNEYS)) ?: return null
        val parents = mutableMapOf<String, String>()
        for (group in groups.items) {
            val id = group.text("id") ?: return null
            val plan = ocUniversePlan(groups, journeys, id) ?: return null
            for (journey in plan.journeys) {
                if (parents.put(journey.id, id) != null) return null
            }
        }
        if (parents.keys != journeys.items.mapNotNull { it.text("variantId") }.toSet()) return null
        val details = mutableMapOf<String, OcSnapshot>()
        for ((variant, parent) in parents) {
            val query = runCatching { OcQuery(OcKind.DETAIL, variantId = variant) }.getOrNull() ?: return null
            val detail = load(query) ?: return null
            if (detail.chronology?.text("parentUniverseId") != parent ||
                detail.attribution != groups.attribution || detail.items.any { ocCard(it, OcKind.DETAIL) == null }) return null
            details[variant] = detail
        }
        if (!isLive() || groups.attribution != journeys.attribution) return null
        val catalog = OcIsolatedCatalog(profile.id, groups, journeys, details)
        return OcProtectedSession(
            profile.id, profile.revision, profile.historyGeneration, catalog, history = null,
            featuredUniverseId = grant.featuredUniverseId?.takeIf { catalog.universePlan(it) != null },
            searchableUniverseIds = grant.searchable,
            authorizedNow = authorization
        )
    }

    fun lookup(session: OcProtectedSession, query: OcQuery): OcProtectedSession? {
        if (query.kind != OcKind.LOOKUP || session.authorizedNow !== authorization || !session.authorizedNow() ||
            session.profileId != profile.id || session.profileRevision != profile.revision ||
            session.historyGeneration != profile.historyGeneration) return null
        val snapshot = load(query) ?: return null
        val base = OcRouteState(profile.id)
        if (!isLive() || session.catalog.openLookup(base, snapshot) == base) return null
        return session.copy(lookup = snapshot)
    }
}
