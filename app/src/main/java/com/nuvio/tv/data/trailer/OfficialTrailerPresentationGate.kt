package com.nuvio.tv.data.trailer

/**
 * UI ownership only. Neither this ticket nor an enabled boolean grants API access.
 * The caller must obtain the candidate through the authorized discovery service,
 * and observe the live profile, request, consent and revocation state.
 */
internal data class OfficialTrailerUiOwner(
    val profileId: String,
    val profileRevision: Long,
    val itemId: String,
    val requestRevision: Long,
    val itemType: String = "movie"
)

// A profile-tagged snapshot must be loaded before the official trailer can be admitted.
internal data class OfficialTrailerProfilePreferences(
    val profileId: Int, val revision: Long, val generation: Long,
    val useTrailers: Boolean, val youtube: Boolean
) {
    fun allows(id: Int, currentRevision: Long, currentGeneration: Long): Boolean =
        profileId == id && revision == currentRevision && generation == currentGeneration &&
            useTrailers && youtube
}

internal data class OfficialTrailerUiSelection(
    val owner: OfficialTrailerUiOwner,
    val candidate: OfficialTrailerDiscovery.Candidate
)

internal object OfficialTrailerPresentationGate {
    fun allows(
        expected: OfficialTrailerUiOwner,
        selected: OfficialTrailerUiSelection?,
        authorizedNow: Boolean,
        consent: Boolean,
        detailsResumed: Boolean,
        nativePlaybackStopped: Boolean,
        windowVisible: Boolean,
        surfaceVisible: Boolean
    ): Boolean =
        expected.profileId.isNotBlank() && expected.itemId.isNotBlank() &&
            expected.itemType in setOf("movie", "tv", "series") && expected.profileRevision >= 0 && expected.requestRevision >= 0 &&
            selected != null && selected.owner == expected &&
            selected.candidate.id.matches(Regex("[A-Za-z0-9_-]{11}")) &&
            authorizedNow && consent && detailsResumed && nativePlaybackStopped &&
            windowVisible && surfaceVisible
}
