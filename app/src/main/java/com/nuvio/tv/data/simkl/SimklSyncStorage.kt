package com.nuvio.tv.data.simkl

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

interface SimklSyncStorage {
    suspend fun load(profileId: Int): String?
    // Replace the snapshot and discard its playback override in the same transaction.
    suspend fun save(profileId: Int, payload: String)
    suspend fun remove(profileId: Int)
    suspend fun loadPlayback(profileId: Int): String? = null
    suspend fun savePlayback(profileId: Int, payload: String) {}
}

@Singleton
class AndroidSimklSyncStorage @Inject constructor(
    private val factory: ProfileDataStoreFactory
) : SimklSyncStorage {
    override suspend fun load(profileId: Int): String? =
        factory.get(profileId, FEATURE_NAME).data.first()[SNAPSHOT_KEY]

    override suspend fun save(profileId: Int, payload: String) {
        factory.get(profileId, FEATURE_NAME).edit { preferences ->
            preferences[SNAPSHOT_KEY] = payload
            preferences.remove(PLAYBACK_KEY)
        }
    }

    override suspend fun remove(profileId: Int) {
        factory.get(profileId, FEATURE_NAME).edit { preferences ->
            preferences.remove(SNAPSHOT_KEY)
            preferences.remove(PLAYBACK_KEY)
        }
        factory.get(profileId, LEGACY_PLAYBACK_FEATURE_NAME).edit { it.remove(PLAYBACK_KEY) }
    }

    override suspend fun loadPlayback(profileId: Int): String? =
        factory.get(profileId, FEATURE_NAME).data.first()[PLAYBACK_KEY]

    override suspend fun savePlayback(profileId: Int, payload: String) {
        factory.get(profileId, FEATURE_NAME).edit { preferences ->
            preferences[PLAYBACK_KEY] = payload
        }
    }

    private companion object {
        const val FEATURE_NAME = "simkl_sync"
        const val LEGACY_PLAYBACK_FEATURE_NAME = "simkl_playback"
        val SNAPSHOT_KEY = stringPreferencesKey("snapshot")
        val PLAYBACK_KEY = stringPreferencesKey("playback")
    }
}
