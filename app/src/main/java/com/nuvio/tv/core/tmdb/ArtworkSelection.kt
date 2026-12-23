package com.nuvio.tv.core.tmdb

/** The original art remains the fallback; only safe TMDB paths are persisted. */
internal data class ArtworkSelection(val poster: String? = null, val backdrop: String? = null, val logo: String? = null) {
    fun path(kind: ArtworkKind): String? = when (kind) {
        ArtworkKind.POSTER -> poster
        ArtworkKind.BACKDROP -> backdrop
        ArtworkKind.LOGO -> logo
    }

    fun withPath(kind: ArtworkKind, path: String?): ArtworkSelection {
        require(path == null || ArtworkCandidatePolicy.validPath(path) != null)
        return when (kind) {
            ArtworkKind.POSTER -> copy(poster = path)
            ArtworkKind.BACKDROP -> copy(backdrop = path)
            ArtworkKind.LOGO -> copy(logo = path)
        }
    }

    fun preview(kind: ArtworkKind, originalUrl: String?): String? =
        ArtworkCandidatePolicy.validPath(path(kind))?.let { ArtworkCandidate(kind, it, null).previewUrl } ?: originalUrl

    fun fullBackdrop(originalUrl: String?, size: String): String? {
        val safeSize = size.takeIf { it == "w1280" || it == "original" } ?: "w1280"
        return ArtworkCandidatePolicy.validPath(backdrop)?.let { "https://image.tmdb.org/t/p/$safeSize$it" } ?: originalUrl
    }

    /** Collection-level Signature artwork remains authoritative; personal art applies to the title. */
    fun collectionBackdrop(signature: String?, original: String?): String? =
        signature ?: preview(ArtworkKind.BACKDROP,original)

    fun sanitized() = ArtworkSelection(
        ArtworkCandidatePolicy.validPath(poster),
        ArtworkCandidatePolicy.validPath(backdrop),
        ArtworkCandidatePolicy.validPath(logo)
    )

    companion object {
        fun key(identity: ArtworkTitleIdentity, kind: ArtworkKind): String =
            (if (identity.tv) "tv" else "movie") + "_" + identity.id + "_" + kind.name.lowercase(java.util.Locale.ROOT)
    }
}
