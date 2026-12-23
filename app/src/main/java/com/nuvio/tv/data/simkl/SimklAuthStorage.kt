package com.nuvio.tv.data.simkl

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex

data class SimklAuthScope(
    val profileId: Int,
    val generation: Long
)

data class SimklAuthorization(
    val scope: SimklAuthScope,
    val accessToken: String
)

data class SimklScopedAuth(val scope: SimklAuthScope, val state: SimklAuthState)

interface SimklAuthStorage {
    val scopedAuth: StateFlow<SimklScopedAuth>
    // Scope transitions and account-owned durable writes share this lock.
    val scopeMutex: Mutex
    val state: StateFlow<SimklAuthState>

    fun currentScope(): SimklAuthScope
    fun isCurrent(scope: SimklAuthScope): Boolean
    fun authorization(): SimklAuthorization?
    fun accessToken(): String? = authorization()?.accessToken
    fun savePinSession(session: SimklPinSession, scope: SimklAuthScope = currentScope()): Boolean
    fun clearPinSession(
        error: SimklAuthError? = null,
        scope: SimklAuthScope = currentScope()
    ): Boolean
    suspend fun completePinAuthorization(
        token: String, scope: SimklAuthScope, expectedSession: SimklPinSession? = null
    ): Boolean
    suspend fun saveIdentity(
        username: String?,
        accountId: Long?,
        settingsActivityWatermark: String? = null,
        scope: SimklAuthScope = currentScope()
    ): Boolean
    fun recordSettingsActivityWatermark(
        watermark: String,
        scope: SimklAuthScope = currentScope()
    ): Boolean
    suspend fun clearAuth(
        error: SimklAuthError? = null,
        scope: SimklAuthScope = currentScope(),
        expectedAccessToken: String? = null
    ): Boolean
    fun removeProfile(profileId: Int)
    fun clearAllProfiles()
}
