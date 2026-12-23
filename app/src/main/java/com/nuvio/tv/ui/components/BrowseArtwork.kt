package com.nuvio.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.core.tmdb.TmdbPosterArt
import com.nuvio.tv.data.repository.TraktRelatedService
import com.nuvio.tv.data.repository.parseContentIds
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.DEFAULT_TMDB_LANGUAGE
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BrowseArtworkEntryPoint {
    fun tmdbMetadata(): TmdbMetadataService
    fun tmdbIds(): TmdbService
    fun profileManager(): ProfileManager
    fun tmdbSettings(): TmdbSettingsDataStore
    fun traktRelated(): TraktRelatedService
}

internal data class BrowseArtwork(
    val backdrop: String?,
    val logo: String? = null,
    val details: TmdbPosterArt? = null,
    val ageRating: String? = null,
    val originalLogo: String? = null
)

/** Resolves only the admitted title. The existing TMDB cache and Coil still own metadata and images. */
@Composable
internal fun rememberBrowseArtwork(
    id: String,
    mediaType: String,
    backdrop: String?,
    imdbId: String? = null,
    withLogo: Boolean = false,
    resolve: Boolean = true,
    tmdbId: Int? = null,
    traktId: Int? = null,
    sourceDescription: String? = null
): BrowseArtwork {
    val app = LocalContext.current.applicationContext
    val services = remember(app) { EntryPointAccessors.fromApplication(app, BrowseArtworkEntryPoint::class.java) }
    val profiles = services.profileManager()
    val profileId by profiles.activeProfileId.collectAsState()
    val language = if (withLogo) key(profileId) {
        remember(services, profileId) { services.tmdbSettings().observeLanguage(profileId) }
            .collectAsState(initial = null).value
    } else DEFAULT_TMDB_LANGUAGE
    val type = when (ContentType.fromString(mediaType)) {
        ContentType.TV -> ContentType.SERIES
        else -> ContentType.fromString(mediaType)
    }
    val supplied = backdrop?.takeIf(String::isNotBlank)
    var artwork by remember(profileId, id, type, imdbId, tmdbId, traktId, supplied, withLogo, resolve, language, sourceDescription) {
        mutableStateOf(BrowseArtwork(supplied))
    }
    LaunchedEffect(app, profileId, id, type, imdbId, tmdbId, traktId, supplied, withLogo, resolve, language, sourceDescription) {
        val preferredLanguage = language ?: return@LaunchedEffect
        if (!resolve || (supplied != null && !withLogo)) return@LaunchedEffect
        if (type != ContentType.MOVIE && type != ContentType.SERIES) return@LaunchedEffect
        val owner = profileId
        if (withLogo) delay(180)
        if (profiles.activeProfileId.value != owner) return@LaunchedEffect
        val explicitTrakt = id.trim().startsWith("trakt:", ignoreCase = true)
        val legacyTrakt = traktId != null && id.trim().substringBefore(':').toIntOrNull() != null
        val titleId = if (explicitTrakt || legacyTrakt) imdbId.orEmpty() else id.trim()
        val canonicalId = tmdbId?.takeIf { it > 0 }?.toString()
            ?: services.tmdbIds().ensureTmdbId(titleId, type.toApiString(), imdbId)?.validBrowseTmdbId()
            ?: (traktId ?: parseContentIds(id).trakt.takeIf { explicitTrakt })
                ?.takeIf { it > 0 }?.let { trakt ->
                    val ids = services.traktRelated().resolveBrowseIds(trakt, type)
                    ids?.tmdb?.toString()?.validBrowseTmdbId()
                        ?: ids?.imdb?.let { services.tmdbIds().ensureTmdbId(it, type.toApiString()) }?.validBrowseTmdbId()
                }
            ?: return@LaunchedEffect
        val metadata = services.tmdbMetadata()
        val art = metadata.fetchPosterArt(canonicalId, type, preferredLanguage)
        coroutineContext.ensureActive()
        if (profiles.activeProfileId.value != owner) return@LaunchedEffect
        val cachedRating = if (withLogo) metadata.cachedBrowseAgeRating(canonicalId, type, preferredLanguage) else null
        artwork = BrowseArtwork(supplied ?: art?.backdrop, details = art, ageRating = cachedRating)
        if (withLogo && art != null) coroutineScope {
            val logo = async { metadata.fetchFocusDockLogo(canonicalId, type, art.originalLanguage, preferredLanguage) }
            val ageRating = async { cachedRating ?: metadata.fetchHomeAgeRating(canonicalId, type, preferredLanguage) }
            val fallbackDescription = async {
                if (!art.description.isNullOrBlank() || !sourceDescription.isNullOrBlank()) return@async null
                val preferredBase = preferredLanguage.replace('_', '-').substringBefore('-')
                val original = art.originalLanguage?.takeUnless { it.equals(preferredBase, ignoreCase = true) }
                val originalDescription = original?.let { metadata.fetchPosterArt(canonicalId, type, it)?.description }
                originalDescription ?: if (!preferredBase.equals("en", ignoreCase = true) && !original.equals("en", ignoreCase = true)) {
                    metadata.fetchPosterArt(canonicalId, type, "en")?.description
                } else null
            }
            val resolvedLogo = logo.await()
            val resolvedRating = ageRating.await()
            val description = fallbackDescription.await()
            coroutineContext.ensureActive()
            if (profiles.activeProfileId.value == owner) {
                artwork = artwork.copy(
                    logo = resolvedLogo,
                    ageRating = resolvedRating,
                    details = if (description == null) art else art.copy(description = description)
                )
            }
        }
    }
    val personal = rememberPersonalArtwork(tmdbId?.takeIf { it > 0 }?.let { "tmdb:$it" } ?: id, type, imdbId)
    val selectedLogo = if (withLogo) personal.preview(com.nuvio.tv.core.tmdb.ArtworkKind.LOGO, artwork.logo) else artwork.logo
    return artwork.copy(
        backdrop = personal.fullBackdrop(artwork.backdrop, com.nuvio.tv.core.tmdb.TmdbImageSizes.backdrop),
        logo = selectedLogo,
        originalLogo = artwork.logo?.takeIf { it != selectedLogo }
    )
}

private fun String.validBrowseTmdbId(): String? = toIntOrNull()?.takeIf { it > 0 }?.toString()
