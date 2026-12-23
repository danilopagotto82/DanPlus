package com.nuvio.tv.core.scout

/** Prepared policy only: no cross-profile reads, writes or sharing are authorized by this model. */
internal data class FamilyTitleKey(val id: String, val movie: Boolean) {
    companion object {
        fun exact(id: String, type: String): FamilyTitleKey? {
            val movie = when (type.trim().lowercase()) {
                "movie" -> true
                "series", "tv" -> false
                else -> return null
            }
            // Only typed stable IDs. No fuzzy titles or guessed cross-provider aliases.
            if (!id.matches(Regex("tt[0-9]+|tmdb:[1-9][0-9]*"))) return null
            return FamilyTitleKey(id, movie)
        }
    }
}
internal data class FamilyMatchInput(
    val profileId: Int, val consent: Boolean,
    val saved: Set<FamilyTitleKey>, val watched: Set<FamilyTitleKey>, val liked: Set<FamilyTitleKey>
)
internal data class FamilyMatch(val title: FamilyTitleKey, val savedBy: Set<Int>, val likedBy: Set<Int>)

internal object ScoutFamilyMatch {
    fun compare(requester: Int, inputs: List<FamilyMatchInput>, allowed: Set<FamilyTitleKey>): List<FamilyMatch> {
        // Ambiguous profile identity fails closed. Caller must separately enforce PIN/account and rating gate.
        if (requester <= 0 || inputs.any { it.profileId <= 0 } ||
            inputs.map { it.profileId }.distinct().size != inputs.size ||
            inputs.none { it.profileId == requester && it.consent }) return emptyList()
        val participants = inputs.filter { it.consent }
        return allowed.mapNotNull { title ->
            val saved = participants.filter { title in it.saved && title !in it.watched }.mapTo(sortedSetOf()) { it.profileId }
            val liked = participants.filter { title in it.watched && title in it.liked }.mapTo(sortedSetOf()) { it.profileId }
            if ((saved.size >= 2 && requester in saved) || (liked.size >= 2 && requester in liked))
                FamilyMatch(title, saved.takeIf { requester in it && it.size >= 2 }.orEmpty(),
                    liked.takeIf { requester in it && it.size >= 2 }.orEmpty())
            else null
        }.sortedWith(compareByDescending<FamilyMatch> { maxOf(it.savedBy.size, it.likedBy.size) }
            .thenBy { it.title.id }.thenBy { it.title.movie })
    }
}
