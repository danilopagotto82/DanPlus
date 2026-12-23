package com.nuvio.tv.core.tmdb

import com.nuvio.tv.domain.model.ContentType
import java.util.Locale

internal enum class ArtworkKind { POSTER, BACKDROP, LOGO }

@ConsistentCopyVisibility
internal data class ArtworkTitleIdentity private constructor(val id: Int, val tv: Boolean) {
    companion object {
        fun create(id: String, type: ContentType): ArtworkTitleIdentity? {
            val numeric = id.toIntOrNull()?.takeIf { it > 0 } ?: return null
            val tv = when (type) {
                ContentType.MOVIE -> false
                ContentType.SERIES, ContentType.TV -> true
                else -> return null
            }
            return ArtworkTitleIdentity(numeric, tv)
        }
    }
}

internal data class ArtworkRawImage(val path: String?, val language: String?, val region: String?)
internal data class ArtworkCandidate(val kind: ArtworkKind, val path: String, val language: String?) {
    val previewUrl: String
        get() = "https://image.tmdb.org/t/p/" + (if (kind == ArtworkKind.BACKDROP) "w780" else "w500") + path
}
internal data class ArtworkCandidateSet(
    val identity: ArtworkTitleIdentity,
    val posters: List<ArtworkCandidate>,
    val backdrops: List<ArtworkCandidate>,
    val logos: List<ArtworkCandidate>
)

/** Keep ambiguous language tags honest and allow only TMDB-relative image paths. */
internal object ArtworkCandidatePolicy {
    private val pathPattern = Regex("^/[A-Za-z0-9_-]+\\.(jpg|jpeg|png|webp)$", RegexOption.IGNORE_CASE)
    internal fun validPath(path: String?): String? = path?.takeIf { pathPattern.matches(it) }

    private val languagePattern = Regex("[a-z]{2,3}(-[a-z]{2})?")
    private const val MAX_PER_KIND = 60

    private fun tag(value: String?): String? =
        value?.trim()?.replace('_', '-')?.lowercase(Locale.ROOT)
            ?.takeIf { languagePattern.matches(it) }

    private fun tag(raw: ArtworkRawImage): String? {
        val language = tag(raw.language) ?: return null
        val region = raw.region?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.matches(Regex("[a-z]{2}")) }
        return if ('-' in language || region == null) language else "$language-$region"
    }

    fun requestLanguages(preferred: String, original: String?): String =
        listOfNotNull(tag(preferred), tag(original), tag(preferred)?.substringBefore('-'),
            tag(original)?.substringBefore('-'), "en", "null").distinct().joinToString(",")

    fun select(kind: ArtworkKind, images: List<ArtworkRawImage>, preferred: String, original: String?): List<ArtworkCandidate> {
        val preferredTag = tag(preferred)
        val originalTag = tag(original)
        fun rank(language: String?): Int = when {
            language != null && language == preferredTag -> 0
            language != null && language == originalTag -> 1
            language != null && language == preferredTag?.substringBefore('-') -> 2
            language == null -> 3
            else -> 4
        }
        return images.mapNotNull { image ->
            val path = validPath(image.path) ?: return@mapNotNull null
            ArtworkCandidate(kind, path, tag(image))
        }.sortedBy { rank(it.language) }.distinctBy { it.path }.take(MAX_PER_KIND)
    }
}
