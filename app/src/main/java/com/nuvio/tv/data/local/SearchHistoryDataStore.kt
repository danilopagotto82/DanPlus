package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nuvio.tv.core.profile.ProfileManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SearchHistoryDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "search_history"
        private const val DEFAULT_MAX_RECENT_SEARCHES = 8
    }

    private fun store(profileId: Int = profileManager.activeProfileId.value) =
        factory.get(profileId, FEATURE)

    private val gson = Gson()
    private val recentSearchesKey = stringPreferencesKey("recent_searches")

    private val sourceKey = stringPreferencesKey("search_source_v1")
    private val tmdbFirstKey = androidx.datastore.preferences.core.booleanPreferencesKey("tmdb_first_v1")
    private val addonsAllowedKey = androidx.datastore.preferences.core.booleanPreferencesKey("search_addons_allowed_v1")
    private val tmdbAllowedKey = androidx.datastore.preferences.core.booleanPreferencesKey("search_tmdb_allowed_v1")
    private val sourcePolicyRevision = kotlinx.coroutines.flow.MutableStateFlow(0L)
    internal val sourcePolicyChanges: Flow<Long> get() = sourcePolicyRevision

    internal suspend fun sourceAvailability(profileId: Int): com.nuvio.tv.ui.screens.search.SearchSourceAvailability {
        val prefs = store(profileId).data.first()
        val addons = prefs[addonsAllowedKey] ?: true
        val tmdb = prefs[tmdbAllowedKey] ?: true
        return if (addons || tmdb) com.nuvio.tv.ui.screens.search.SearchSourceAvailability(addons, tmdb)
            else com.nuvio.tv.ui.screens.search.SearchSourceAvailability()
    }

    internal suspend fun saveSourceAvailability(profileId: Int, revision: Long,
        value: com.nuvio.tv.ui.screens.search.SearchSourceAvailability): Boolean =
        profileManager.selectionMutex.withLock {
            if (!profileManager.activeProfileReady.value || profileManager.activeProfileId.value != profileId ||
                profileManager.profileSelectionRevision.value != revision) return@withLock false
            store(profileId).edit {
                it[addonsAllowedKey] = value.addons
                it[tmdbAllowedKey] = value.tmdb
            }
            sourcePolicyRevision.value += 1L
            true
        }

    internal suspend fun sourcePreference(profileId: Int): Pair<String, Boolean>? {
        val prefs = store(profileId).data.first()
        return prefs[sourceKey]?.let { it to (prefs[tmdbFirstKey] ?: false) }
    }

    internal suspend fun saveSourcePreference(profileId: Int, revision: Long, source: String,
        tmdbFirst: Boolean, current: () -> Boolean) {
        store(profileId).edit { prefs ->
            if (profileManager.activeProfileReady.value && profileManager.activeProfileId.value == profileId &&
                profileManager.profileSelectionRevision.value == revision && current()) {
                prefs[sourceKey] = source
                prefs[tmdbFirstKey] = tmdbFirst
            }
        }
    }

    val recentSearches: Flow<List<String>> = profileManager.activeProfileId.flatMapLatest { profileId ->
        factory.get(profileId, FEATURE).data.map { prefs ->
            parseRecentSearches(prefs[recentSearchesKey])
        }
    }

    suspend fun saveRecentSearch(query: String, maxItems: Int = DEFAULT_MAX_RECENT_SEARCHES) {
        val normalized = query.trim()
        if (normalized.isEmpty()) return

        val owner = profileManager.activeProfileId.value
        val revision = profileManager.profileSelectionRevision.value
        store(owner).edit { prefs ->
            if (!profileManager.activeProfileReady.value || profileManager.activeProfileId.value != owner ||
                profileManager.profileSelectionRevision.value != revision) return@edit
            val current = parseRecentSearches(prefs[recentSearchesKey])
            val updated = buildList {
                add(normalized)
                addAll(
                    current.filterNot { existing ->
                        existing.equals(normalized, ignoreCase = true) ||
                            // Live search saves each query the user pauses on, and on a remote every
                            // prefix of a word is one of those. Collapse them into the query actually
                            // landed on instead of listing "f", "fr", "fri" alongside "frieren".
                            normalized.startsWith(existing, ignoreCase = true)
                    }
                )
            }.take(maxItems.coerceAtLeast(1))
            prefs[recentSearchesKey] = gson.toJson(updated)
        }
    }

    suspend fun clearRecentSearches() {
        store().edit { prefs ->
            prefs.remove(recentSearchesKey)
        }
    }

    suspend fun removeRecentSearch(query: String) {
        val normalized = query.trim()
        if (normalized.isEmpty()) return

        store().edit { prefs ->
            val updated = parseRecentSearches(prefs[recentSearchesKey])
                .filterNot { it.equals(normalized, ignoreCase = true) }

            if (updated.isEmpty()) {
                prefs.remove(recentSearchesKey)
            } else {
                prefs[recentSearchesKey] = gson.toJson(updated)
            }
        }
    }

    private fun parseRecentSearches(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val type = object : TypeToken<List<String>>() {}.type
            val parsed = gson.fromJson<List<String>>(raw, type).orEmpty()
            normalizeRecentSearches(parsed)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun normalizeRecentSearches(items: List<String>): List<String> {
        val seen = linkedSetOf<String>()
        return items.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { value -> seen.add(value.lowercase()) }
            .toList()
    }
}
