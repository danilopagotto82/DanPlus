package com.nuvio.tv.core.player

import com.nuvio.tv.BuildConfig

/** Session-only ownership; a route or late coroutine cannot inherit another press. */
internal data class FilmCutSessionOwner(
    val profileId: Int,
    val profileRevision: Long,
    val contentId: String,
    val videoId: String,
    val requestId: String
) {
    fun isCurrent(current: FilmCutSessionOwner): Boolean =
        profileRevision >= 0 && contentId.isNotBlank() && videoId.isNotBlank() &&
            requestId.isNotBlank() && this == current
}

/** A restricted choice is valid for one owner, one language and one identified cut. */
internal data class FilmCutSessionSelection(
    val owner: FilmCutSessionOwner,
    val cut: FilmCut,
    val language: String
) {
    fun accepts(current: FilmCutSessionOwner, currentLanguage: String, evidence: FilmCutEvidence): Boolean =
        owner.isCurrent(current) && language == currentLanguage && evidence.matches(cut)
}

// FilmCut is deferred by owner decision on 2026-12-17; preserve implementation.
// Re-enable LAB only after explicit approval and verified edition/source/track evidence.
internal const val FILM_CUT_LAB_ENABLED = false
internal const val FILM_CUT_PRODUCTION_HOMOLOGATED = false
internal val FILM_CUT_CHOOSER_ENABLED: Boolean =
    (BuildConfig.SIGNATURE_LAB && FILM_CUT_LAB_ENABLED) || FILM_CUT_PRODUCTION_HOMOLOGATED

/** Only issued from a successfully admitted source. Nothing in the URL can recreate this grant. */
internal data class FilmCutPlaybackGrant(
    val selection: FilmCutSessionSelection,
    val streamUrl: String,
    val headers: Map<String, String> = emptyMap()
) {
    fun matches(
        profileId: Int?,
        profileRevision: Long,
        contentId: String?,
        videoId: String?,
        language: String?,
        streamUrl: String
    ): Boolean {
        val owner = selection.owner
        return owner.isCurrent(owner) && owner.profileId == profileId &&
            owner.profileRevision == profileRevision && owner.contentId == contentId &&
            owner.videoId == videoId && selection.language == language &&
            this.streamUrl == streamUrl && streamUrl.isNotBlank()
    }
}

/** One handoff can be pending. Replacing it, cancelling, or consuming it invalidates the token. */
internal class FilmCutHandoff(private val nowMs: () -> Long) {
    private data class Pending(val grant: FilmCutPlaybackGrant, val issuedAtMs: Long)
    private var pending: Pending? = null

    @Synchronized
    fun offer(grant: FilmCutPlaybackGrant) {
        pending = Pending(grant.copy(headers = grant.headers.toMap()), nowMs())
    }

    @Synchronized
    fun revoke(requestId: String) {
        if (pending?.grant?.selection?.owner?.requestId == requestId) pending = null
    }

    @Synchronized
    fun claim(requestId: String, matches: (FilmCutPlaybackGrant) -> Boolean): FilmCutPlaybackGrant? {
        val entry = pending ?: return null
        if (entry.grant.selection.owner.requestId != requestId) return null
        pending = null
        return entry.grant.takeIf { nowMs() - entry.issuedAtMs in 0L until 30_000L && matches(it) }
    }
}

internal val filmCutHandoff = FilmCutHandoff { System.nanoTime() / 1_000_000 }

/** Check actual selected tracks before rendering. Missing language metadata is insufficient. */
internal fun filmCutTracksMatch(
    language: PlaybackLanguageChoice,
    originalAudio: String?,
    selectedAudio: Set<String>,
    embeddedSubtitles: Set<String>
): Boolean {
    fun iso3(tag: String?): String? {
        if (tag.isNullOrBlank()) return null
        val locale = java.util.Locale.forLanguageTag(tag.replace('_', '-'))
        if (locale.language.isBlank() || locale.language == "und") return null
        return runCatching { locale.isO3Language }.getOrNull()?.takeIf { it.isNotBlank() }
    }
    fun Set<String>.containsLanguage(iso: String): Boolean = any { iso3(it) == iso }
    return when (language) {
        PlaybackLanguageChoice.DEFAULT -> true
        // Preserve unqualified Portuguese metadata for previously admitted sources;
        // an explicitly non-Brazilian region is not a Brazilian dubbed track.
        PlaybackLanguageChoice.DUBBED -> selectedAudio.any { tag ->
            val locale = java.util.Locale.forLanguageTag(tag.replace('_', '-'))
            iso3(tag) == "por" && (locale.country.isBlank() || locale.country == "BR")
        }
        PlaybackLanguageChoice.SUBTITLED -> iso3(originalAudio)?.let { original ->
            selectedAudio.containsLanguage(original) && embeddedSubtitles.containsLanguage("por")
        } == true
    }
}

/** A source switch may not silently enter or leave an identified cut.
 * Preserve legacy behavior for two unknown cuts; never treat unknown as theatrical.
 * After playback begins, a known cut additionally needs matching file evidence. */
internal object FilmCutFallbackPolicy {
    fun permits(current: FilmCutEvidence, candidate: FilmCutEvidence, timelineCompatible: () -> Boolean = { true }): Boolean {
        if (current.ambiguous || candidate.ambiguous) return false
        if (current.cuts.isEmpty() && candidate.cuts.isEmpty()) return true
        val cut = current.cuts.singleOrNull() ?: return false
        return candidate.matches(cut) && timelineCompatible()
    }
}

/** Exact file evidence, not a label or duration-based guess. */
internal data class FilmCutTimelineEvidence(
    val contentId: String,
    val videoId: String,
    val cut: FilmCut,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val videoHash: String? = null,
    val videoSize: Long? = null,
    val durationMs: Long? = null
) {
    private fun canonical(value: String?, length: Int): String? =
        value?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf {
            it.length == length && it.all { c -> c in '0'..'9' || c in 'a'..'f' }
        }

    /** Must be invoked within an already verified profile scope. Unknown means no automatic reuse. */
    fun compatibleWith(other: FilmCutTimelineEvidence): Boolean {
        if (contentId.isBlank() || videoId.isBlank() || contentId != other.contentId ||
            videoId != other.videoId || cut != other.cut) return false
        if (durationMs != null && other.durationMs != null && durationMs != other.durationMs) return false
        if (videoSize != null && other.videoSize != null && videoSize != other.videoSize) return false
        val hash = canonical(infoHash, 40) ?: canonical(infoHash, 64)
        val otherHash = canonical(other.infoHash, 40) ?: canonical(other.infoHash, 64)
        if (hash != null && otherHash != null) {
            // Different torrents may contain the same movie, but that does not attest the same file.
            if (hash != otherHash) return false
            if (fileIdx != null && other.fileIdx != null) return fileIdx >= 0 && fileIdx == other.fileIdx
        }
        val fileHash = canonical(videoHash, 16)
        return fileHash != null && fileHash == canonical(other.videoHash, 16) &&
            videoSize != null && videoSize > 0 && videoSize == other.videoSize
    }
}
