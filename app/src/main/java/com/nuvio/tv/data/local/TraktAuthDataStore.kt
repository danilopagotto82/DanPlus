package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.remote.dto.trakt.TraktDeviceCodeResponseDto
import com.nuvio.tv.data.remote.dto.trakt.TraktTokenResponseDto
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private const val TRAKT_LEGACY_FORCED_TOKEN_LIFETIME_SECONDS = 86_400
private const val TRAKT_DOCUMENTED_TOKEN_LIFETIME_SECONDS = 604_800

// TRAKT_ACCESS_TOKEN_MAX_LIFETIME_SECONDS is only a fallback for an absent or
// non-positive expires_in. The server-provided lifetime is otherwise trusted
// as-is: clamping below the real expiry forces premature refresh attempts.
internal fun normalizeTraktTokenLifetimeSeconds(expiresIn: Int): Int {
    return if (expiresIn == TRAKT_LEGACY_FORCED_TOKEN_LIFETIME_SECONDS) {
        TRAKT_DOCUMENTED_TOKEN_LIFETIME_SECONDS
    } else {
        expiresIn
    }
}

data class TraktAuthState(
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val tokenType: String? = null,
    val createdAt: Long? = null,
    val expiresIn: Int? = null,
    val username: String? = null,
    val userSlug: String? = null,
    val deviceCode: String? = null,
    val userCode: String? = null,
    val verificationUrl: String? = null,
    val expiresAt: Long? = null,
    val pollInterval: Int? = null,
    val authorizationGeneration: Long = 0
) {
    val isAuthenticated: Boolean
        get() = !accessToken.isNullOrBlank() && !refreshToken.isNullOrBlank()
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class TraktAuthDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "trakt_auth_store"
    }

    private val accessTokenKey = stringPreferencesKey("access_token")
    private val refreshTokenKey = stringPreferencesKey("refresh_token")
    private val authorizationGenerationKey = longPreferencesKey("authorization_generation")
    private val tokenTypeKey = stringPreferencesKey("token_type")
    private val createdAtKey = longPreferencesKey("created_at")
    private val expiresInKey = intPreferencesKey("expires_in")

    private val usernameKey = stringPreferencesKey("username")
    private val userSlugKey = stringPreferencesKey("user_slug")

    private val deviceCodeKey = stringPreferencesKey("device_code")
    private val userCodeKey = stringPreferencesKey("user_code")
    private val verificationUrlKey = stringPreferencesKey("verification_url")
    private val expiresAtKey = longPreferencesKey("expires_at")
    private val pollIntervalKey = intPreferencesKey("poll_interval")

    internal val activeProfileId: Int get() = profileManager.activeProfileId.value

    private fun store(profileId: Int = activeProfileId) =
        factory.get(profileId, FEATURE)

    val state: Flow<TraktAuthState> = profileManager.activeProfileId.flatMapLatest { profileId ->
        store(profileId).data.map { preferences ->
            TraktAuthState(
                accessToken = preferences[accessTokenKey],
                refreshToken = preferences[refreshTokenKey],
                tokenType = preferences[tokenTypeKey],
                createdAt = preferences[createdAtKey],
                expiresIn = preferences[expiresInKey]?.let(::normalizeTraktTokenLifetimeSeconds),
                username = preferences[usernameKey],
                userSlug = preferences[userSlugKey],
                deviceCode = preferences[deviceCodeKey],
                userCode = preferences[userCodeKey],
                verificationUrl = preferences[verificationUrlKey],
                expiresAt = preferences[expiresAtKey],
                pollInterval = preferences[pollIntervalKey],
                authorizationGeneration = preferences[authorizationGenerationKey] ?: 0
            )
        }
    }

    val isAuthenticated: Flow<Boolean> = state.map { it.isAuthenticated }

    val isEffectivelyAuthenticated: Flow<Boolean> = isAuthenticated

    suspend fun getCurrentState(): TraktAuthState {
        return getCurrentState(profileManager.activeProfileId.value)
    }

    suspend fun getCurrentState(profileId: Int): TraktAuthState {
        val prefs = store(profileId).data.first()
        return TraktAuthState(
            accessToken = prefs[accessTokenKey],
            refreshToken = prefs[refreshTokenKey],
            tokenType = prefs[tokenTypeKey],
            createdAt = prefs[createdAtKey],
            expiresIn = prefs[expiresInKey]?.let(::normalizeTraktTokenLifetimeSeconds),
            username = prefs[usernameKey],
            userSlug = prefs[userSlugKey],
            deviceCode = prefs[deviceCodeKey],
            userCode = prefs[userCodeKey],
            verificationUrl = prefs[verificationUrlKey],
            expiresAt = prefs[expiresAtKey],
            pollInterval = prefs[pollIntervalKey],
            authorizationGeneration = prefs[authorizationGenerationKey] ?: 0
        )
    }

    suspend fun saveToken(token: TraktTokenResponseDto) {
        store().edit { preferences ->
            preferences.writeToken(token)
            preferences[authorizationGenerationKey] = (preferences[authorizationGenerationKey] ?: 0L) + 1
        }
    }

    internal suspend fun saveRefreshedToken(
        profileId: Int,
        previous: TraktAuthState,
        token: TraktTokenResponseDto
    ): Boolean {
        var saved = false
        store(profileId).edit { preferences ->
            if (profileId == activeProfileId && preferences.matchesAuthorization(previous)) {
                preferences.writeToken(token)
                saved = true
            }
        }
        return saved
    }

    private fun MutablePreferences.matchesAuthorization(previous: TraktAuthState): Boolean =
        this[refreshTokenKey] == previous.refreshToken &&
            (this[authorizationGenerationKey] ?: 0L) == previous.authorizationGeneration

    private fun MutablePreferences.writeToken(token: TraktTokenResponseDto) {
        this[accessTokenKey] = token.accessToken
        this[refreshTokenKey] = token.refreshToken
        this[tokenTypeKey] = token.tokenType
        this[createdAtKey] = token.createdAt
        this[expiresInKey] = normalizeTraktTokenLifetimeSeconds(token.expiresIn)
    }

    suspend fun saveUser(username: String?, userSlug: String?) {
        store().edit { preferences ->
            if (username.isNullOrBlank()) {
                preferences.remove(usernameKey)
            } else {
                preferences[usernameKey] = username
            }
            if (userSlug.isNullOrBlank()) {
                preferences.remove(userSlugKey)
            } else {
                preferences[userSlugKey] = userSlug
            }
        }
    }

    suspend fun saveDeviceFlow(data: TraktDeviceCodeResponseDto) {
        val now = System.currentTimeMillis()
        store().edit { preferences ->
            preferences[deviceCodeKey] = data.deviceCode
            preferences[userCodeKey] = data.userCode
            preferences[verificationUrlKey] = data.verificationUrl
            preferences[expiresAtKey] = now + (data.expiresIn * 1000L)
            preferences[pollIntervalKey] = data.interval
        }
    }

    // All network completions must target the profile and device flow that issued them.
    private suspend fun editDeviceFlow(
        profileId: Int,
        previous: TraktAuthState,
        change: (MutablePreferences) -> Unit
    ): Boolean {
        var saved = false
        store(profileId).edit { preferences ->
            if (profileId == activeProfileId &&
                preferences.matchesAuthorization(previous) &&
                preferences[deviceCodeKey] == previous.deviceCode
            ) {
                change(preferences)
                saved = true
            }
        }
        return saved
    }

    internal suspend fun saveDeviceFlowScoped(
        profileId: Int, previous: TraktAuthState, data: TraktDeviceCodeResponseDto
    ): Boolean = editDeviceFlow(profileId, previous) { p ->
        p[deviceCodeKey] = data.deviceCode
        p[userCodeKey] = data.userCode
        p[verificationUrlKey] = data.verificationUrl
        p[expiresAtKey] = System.currentTimeMillis() + data.expiresIn * 1000L
        p[pollIntervalKey] = data.interval
    }

    private fun MutablePreferences.removeDeviceFlow() {
        remove(deviceCodeKey)
        remove(userCodeKey)
        remove(verificationUrlKey)
        remove(expiresAtKey)
        remove(pollIntervalKey)
    }

    internal suspend fun finishDeviceFlow(
        profileId: Int, previous: TraktAuthState, token: TraktTokenResponseDto
    ): Boolean = editDeviceFlow(profileId, previous) { p ->
        p.writeToken(token)
        p[authorizationGenerationKey] = (p[authorizationGenerationKey] ?: 0L) + 1
        p.remove(usernameKey)
        p.remove(userSlugKey)
        p.removeDeviceFlow()
    }

    internal suspend fun clearDeviceFlowScoped(profileId: Int, previous: TraktAuthState): Boolean =
        editDeviceFlow(profileId, previous) { it.removeDeviceFlow() }

    internal suspend fun updatePollIntervalScoped(profileId: Int, previous: TraktAuthState, seconds: Int): Boolean =
        editDeviceFlow(profileId, previous) { it[pollIntervalKey] = seconds }

    internal suspend fun saveUserScoped(
        profileId: Int, previous: TraktAuthState, username: String?, userSlug: String?
    ): Boolean {
        var saved = false
        store(profileId).edit { p ->
            if (profileId == activeProfileId && p.matchesAuthorization(previous) &&
                p[accessTokenKey] == previous.accessToken) {
                if (username.isNullOrBlank()) p.remove(usernameKey) else p[usernameKey] = username
                if (userSlug.isNullOrBlank()) p.remove(userSlugKey) else p[userSlugKey] = userSlug
                saved = true
            }
        }
        return saved
    }

    suspend fun updatePollInterval(seconds: Int) {
        store().edit { preferences ->
            preferences[pollIntervalKey] = seconds
        }
    }

    suspend fun clearDeviceFlow() {
        store().edit { preferences ->
            preferences.remove(deviceCodeKey)
            preferences.remove(userCodeKey)
            preferences.remove(verificationUrlKey)
            preferences.remove(expiresAtKey)
            preferences.remove(pollIntervalKey)
        }
    }

    suspend fun clearAuth() {
        clearAuth(activeProfileId, previous = null)
    }

    internal suspend fun clearAuth(profileId: Int, previous: TraktAuthState?): Boolean {
        var cleared = false
        store(profileId).edit { preferences ->
            if (previous != null && (profileId != activeProfileId || !preferences.matchesAuthorization(previous))) {
                return@edit
            }
            preferences[authorizationGenerationKey] = (preferences[authorizationGenerationKey] ?: 0L) + 1
            preferences.remove(accessTokenKey)
            preferences.remove(refreshTokenKey)
            preferences.remove(tokenTypeKey)
            preferences.remove(createdAtKey)
            preferences.remove(expiresInKey)
            preferences.remove(usernameKey)
            preferences.remove(userSlugKey)
            preferences.remove(deviceCodeKey)
            preferences.remove(userCodeKey)
            preferences.remove(verificationUrlKey)
            preferences.remove(expiresAtKey)
            preferences.remove(pollIntervalKey)
            cleared = true
        }
        return cleared
    }
}
