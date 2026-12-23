package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.ArtworkKind
import com.nuvio.tv.core.tmdb.ArtworkSelection
import com.nuvio.tv.core.tmdb.ArtworkTitleIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TitleArtworkDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profiles: ProfileManager,
    private val tmdbIds: com.nuvio.tv.core.tmdb.TmdbService
) {
    companion object { const val FEATURE = "title_artwork" }

    internal fun observe(profileId: Int, identity: ArtworkTitleIdentity): Flow<ArtworkSelection> =
        factory.get(profileId, FEATURE).data.map { decode(it, identity) }.distinctUntilChanged()

    internal fun observeItem(profileId: Int, id: String, type: com.nuvio.tv.domain.model.ContentType, imdbId: String?): Flow<ArtworkSelection> =
        factory.get(profileId, FEATURE).data.map { prefs ->
            if (prefs.asMap().isEmpty()) return@map ArtworkSelection()
            val explicit = id.trim().takeIf { it.matches(Regex("tmdb:[1-9][0-9]*")) }?.substringAfter(':')
            val imdb = id.trim().takeIf { it.matches(Regex("tt[0-9]+")) }
                ?: imdbId?.trim()?.takeIf { it.matches(Regex("tt[0-9]+")) }
            val canonical = explicit ?: imdb?.let { tmdbIds.cachedArtworkTmdbId(it, type.toApiString())?.toString() }
            val identity = canonical?.let { ArtworkTitleIdentity.create(it, type) }
            if (identity == null) ArtworkSelection() else decode(prefs, identity)
        }.distinctUntilChanged()

    /** Compare with the draft baseline in the transaction, so an older editor cannot overwrite a newer choice. */
    internal suspend fun save(
        profileId: Int, revision: Long, identity: ArtworkTitleIdentity,
        expected: ArtworkSelection, selection: ArtworkSelection
    ) {
        require(selection == selection.sanitized())
        factory.get(profileId, FEATURE).edit { prefs ->
            check(profiles.activeProfileReady.value && profiles.activeProfileId.value == profileId &&
                profiles.profileSelectionRevision.value == revision && profiles.savedActiveProfileId() == profileId)
            check(decode(prefs, identity) == expected) { "Artwork changed" }
            for (kind in ArtworkKind.entries) {
                val key = stringPreferencesKey(ArtworkSelection.key(identity, kind))
                val path = selection.path(kind)
                if (path == null) prefs.remove(key) else prefs[key] = path
            }
        }
    }

    private fun decode(prefs: Preferences, identity: ArtworkTitleIdentity): ArtworkSelection {
        fun path(kind: ArtworkKind) = prefs[stringPreferencesKey(ArtworkSelection.key(identity, kind))]
        return ArtworkSelection(path(ArtworkKind.POSTER), path(ArtworkKind.BACKDROP), path(ArtworkKind.LOGO)).sanitized()
    }
}
