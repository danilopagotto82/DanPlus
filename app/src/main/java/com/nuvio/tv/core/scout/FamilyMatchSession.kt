package com.nuvio.tv.core.scout

/** Ephemeral opt-in publication. No disk, credentials, remote sync or other profile's raw history. */
internal const val FAMILY_MATCH_HOMOLOGATED = false
internal data class FamilyParticipant(val slot: Int, val stableId: String)
internal data class FamilySessionScope(val account: String, val generation: Long)
internal data class FamilyPublication(
    val scope: FamilySessionScope, val participant: FamilyParticipant,
    val saved: Set<FamilyTitleKey>, val liked: Set<FamilyTitleKey>, val publishedAt: Long
)
internal fun familyEligible(
    members: List<Pair<Int, String?>>, pins: Map<Int, Boolean>, restricted: (Int) -> Boolean
): Set<FamilyParticipant> {
    if (members.distinctBy { it.first }.size != members.size) return emptySet()
    val known = members.mapNotNull { (id, stable) ->
        stable?.takeIf { it.isNotBlank() }?.let { FamilyParticipant(id, it) }
    }
    if (known.distinctBy { it.stableId }.size != known.size) return emptySet()
    return known.filter { it.slot > 0 && pins[it.slot] == false && !restricted(it.slot) }.toSet()
}

internal class FamilyMatchSession {
    companion object {
        const val TTL_MS = 15 * 60_000L
        const val MAX_TITLES = 2_000
    }
    private var scope: FamilySessionScope? = null
    private val publications = linkedMapOf<FamilyParticipant, FamilyPublication>()
    private var revision = 0L
    @Synchronized fun stamp(): Long = revision
    @Synchronized fun clear() { scope = null; publications.clear(); revision++ }
    private fun validParticipants(eligible: Set<FamilyParticipant>): Boolean =
        eligible.all { it.slot > 0 && it.stableId.isNotBlank() } &&
            eligible.map { it.slot }.distinct().size == eligible.size &&
            eligible.map { it.stableId }.distinct().size == eligible.size

    @Synchronized fun retain(current: FamilySessionScope?, eligible: Set<FamilyParticipant>, now: Long) {
        if (current == null || current != scope) {
            publications.clear()
            scope = current
            revision++
        }
        if (!validParticipants(eligible)) {
            if (publications.isNotEmpty()) {
                publications.clear()
                revision++
            }
            return
        }
        if (publications.entries.removeAll { (owner, data) ->
            owner !in eligible || now < data.publishedAt || now - data.publishedAt >= TTL_MS
        }) revision++
    }
    @Synchronized fun publish(current: FamilySessionScope, participant: FamilyParticipant,
        input: FamilyMatchInput, eligible: Set<FamilyParticipant>, now: Long, consent: Boolean): Boolean {
        retain(current, eligible, now)
        if (participant !in eligible || input.profileId != participant.slot ||
            current.account.isBlank() || !validParticipants(eligible)) return false
        if (!consent || !input.consent) {
            revoke(current,participant)
            return false
        }
        val saved = input.saved - input.watched
        val liked = input.liked.intersect(input.watched)
        if (saved.size + liked.size > MAX_TITLES) {
            revoke(current, participant)
            return false
        }
        publications[participant] = FamilyPublication(current, participant, saved.toSet(), liked.toSet(), now)
        revision++
        return true
    }
    @Synchronized fun revoke(current: FamilySessionScope, participant: FamilyParticipant) {
        if (current == scope && publications.remove(participant) != null) revision++
    }
    @Synchronized fun matches(current: FamilySessionScope, requester: FamilyParticipant,
        own: FamilyMatchInput, allowed: Set<FamilyTitleKey>, eligible: Set<FamilyParticipant>, now: Long): List<FamilyMatch> {
        retain(current, eligible, now)
        if (own.profileId != requester.slot || requester !in eligible || !validParticipants(eligible))
            return emptyList()
        if (!own.consent) {
            revoke(current,requester)
            return emptyList()
        }
        val original = publications[requester] ?: return emptyList()
        // A new local read may narrow the originally consented title set, never expand it.
        val requesterSaved = original.saved.intersect(own.saved - own.watched)
        val requesterLiked = original.liked.intersect(own.liked.intersect(own.watched))
        val inputs = publications.values.map { p ->
            if (p.participant == requester) FamilyMatchInput(requester.slot, true, requesterSaved, requesterLiked, requesterLiked)
            else FamilyMatchInput(p.participant.slot, true, p.saved, p.liked, p.liked)
        }
        return ScoutFamilyMatch.compare(requester.slot, inputs, allowed.intersect(requesterSaved + requesterLiked))
    }
}
