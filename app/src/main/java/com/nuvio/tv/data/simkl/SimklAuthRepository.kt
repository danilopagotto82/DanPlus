package com.nuvio.tv.data.simkl

import com.nuvio.tv.core.profile.ProfileManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

internal data class SimklProfileAuthState(val owner: SimklAuthScope?, val state: SimklAuthState)

@Singleton
class SimklAuthRepository(
    private val apiClient: SimklApiClient,
    private val configuration: SimklApiConfiguration,
    private val storage: SimklAuthStorage,
    private val profiles: ProfileManager? = null,
    private val nowEpochMs: () -> Long = System::currentTimeMillis
) {
    internal fun currentScope(): SimklAuthScope = storage.currentScope()

    internal fun isCurrent(scope: SimklAuthScope): Boolean = storage.isCurrent(scope)

    @Inject
    constructor(
        apiClient: SimklApiClient,
        configuration: SimklApiConfiguration,
        storage: SimklAuthStorage,
        profiles: ProfileManager
    ) : this(apiClient, configuration, storage, profiles, System::currentTimeMillis)

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    val state: StateFlow<SimklAuthState> = storage.state

    internal fun observeActiveProfile(activeProfileId: StateFlow<Int>): Flow<SimklProfileAuthState> =
        combine(activeProfileId, storage.scopedAuth) { profileId, auth ->
            if (auth.scope.profileId == profileId) SimklProfileAuthState(auth.scope, auth.state)
            else SimklProfileAuthState(null, SimklAuthState())
        }

    internal fun matchesConnection(owner: SimklAuthScope, connected: Boolean): Boolean =
        storage.scopedAuth.value.let { it.scope == owner && it.state.isAuthenticated == connected }

    internal suspend fun <T> withScopeLock(block: suspend () -> T): T =
        withContext(Dispatchers.IO) { storage.scopeMutex.withLock { block() } }

    private suspend fun commitPin(
        owner: SimklAuthScope,
        selectionRevision: Long?,
        commit: suspend () -> Boolean
    ): Boolean {
        val manager = profiles ?: return commit()
        return manager.selectionMutex.withLock {
            if (manager.savedActiveProfileId() != owner.profileId ||
                manager.profileSelectionRevision.value != selectionRevision
            ) return@withLock false
            currentCoroutineContext().ensureActive()
            commit()
        }
    }

    fun hasRequiredCredentials(): Boolean = configuration.enabled && configuration.clientId.isNotBlank()

    suspend fun startPinAuth(authScope: SimklAuthScope = currentScope()): SimklPinSession {
        val selection = profiles?.profileSelectionRevision?.value
        return mutex.withLock {
            if (!isCurrent(authScope) || state.value.isAuthenticated) {
                throw SimklAuthException(SimklAuthError.PIN_INVALIDATED)
            }
            if (!hasRequiredCredentials()) throw SimklAuthException(SimklAuthError.MISSING_CLIENT_ID)
            val response = executeAuthRequest(
                SimklApiRequest(SimklHttpMethod.GET, "/oauth/pin", requiresAuthentication = false),
                authScope
            )
            val payload = decodePinResponse(response.body)
            val userCode = payload.userCode?.trim()?.takeIf(String::isNotBlank)
            val verificationUri = (payload.verificationUri ?: payload.verificationUrl)
                ?.trim()
                ?.takeIf(String::isNotBlank)
            val expiresIn = payload.expiresIn?.takeIf { it > 0L }
            val interval = payload.interval?.coerceAtLeast(1)
            if (payload.result != "OK" || userCode == null || verificationUri == null || expiresIn == null || interval == null) {
                throw SimklAuthException(SimklAuthError.INVALID_PIN_RESPONSE)
            }
            val session = SimklPinSession(
                userCode = userCode,
                verificationUri = verificationUri,
                expiresAtEpochMs = nowEpochMs() + expiresIn * 1_000L,
                intervalSeconds = interval
            )
            currentCoroutineContext().ensureActive()
            if (!commitPin(authScope, selection) { storage.savePinSession(session, authScope) }) {
                throw SimklAuthException(SimklAuthError.PIN_INVALIDATED)
            }
            session
        }
    }

    suspend fun pollPin(authScope: SimklAuthScope = currentScope()): SimklPinPollResult {
        val selection = profiles?.profileSelectionRevision?.value
        return mutex.withLock {
            if (!isCurrent(authScope) || state.value.isAuthenticated) return@withLock SimklPinPollResult.Invalidated
            val session = storage.state.value.pinSession ?: return@withLock SimklPinPollResult.Invalidated
            if (nowEpochMs() >= session.expiresAtEpochMs) {
                storage.clearPinSession(SimklAuthError.PIN_EXPIRED, authScope)
                return@withLock SimklPinPollResult.Expired
            }
            if (!PIN_PATTERN.matches(session.userCode)) {
                storage.clearPinSession(SimklAuthError.PIN_INVALIDATED, authScope)
                return@withLock SimklPinPollResult.Invalidated
            }
            val response = try {
                executeAuthRequest(
                    SimklApiRequest(
                        method = SimklHttpMethod.GET,
                        path = "/oauth/pin/${session.userCode}",
                        requiresAuthentication = false
                    ),
                    authScope
                )
            } catch (error: SimklAuthException) {
                if (error.error == SimklAuthError.PIN_INVALIDATED) return@withLock SimklPinPollResult.Invalidated
                throw error
            }
            currentCoroutineContext().ensureActive()
            if (!isCurrent(authScope) || state.value.pinSession != session) {
                return@withLock SimklPinPollResult.Invalidated
            }
            val payload = decodePinResponse(response.body)
            if (!payload.deviceCode.isNullOrBlank()) {
                storage.clearPinSession(SimklAuthError.PIN_INVALIDATED, authScope)
                return@withLock SimklPinPollResult.Invalidated
            }
            val token = payload.accessToken?.trim()?.takeIf(String::isNotBlank)
            if (payload.result == "OK" && token != null) {
                if (!commitPin(authScope, selection) { storage.completePinAuthorization(token, authScope, session) }) {
                    return@withLock SimklPinPollResult.Invalidated
                }
                try {
                    refreshUserSettings(scope = authScope)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    Unit
                }
                return@withLock if (matchesConnection(authScope, true)) SimklPinPollResult.Authorized
                else SimklPinPollResult.Invalidated
            }
            if (payload.result == "KO") return@withLock SimklPinPollResult.Pending
            throw SimklAuthException(SimklAuthError.INVALID_PIN_RESPONSE)
        }
    }

    suspend fun refreshUserSettings(
        activityWatermark: String? = null,
        scope: SimklAuthScope = storage.currentScope()
    ): String? {
        if (!matchesConnection(scope, true)) return null
        val response = apiClient.execute(
            request = SimklApiRequest(SimklHttpMethod.POST, "/users/settings"),
            expectedAuthScope = scope
        )
        currentCoroutineContext().ensureActive()
        if (!matchesConnection(scope, true)) throw simklScopeChanged()
        val settings = runCatching { json.decodeFromString<SimklUserSettingsResponse>(response.body) }.getOrNull()
            ?: return null
        val username = settings.user?.name?.trim()?.takeIf(String::isNotBlank)
        val saved = commitForSelectedProfile(scope) {
            storage.saveIdentity(username, settings.account?.id, activityWatermark, scope)
        }
        return username.takeIf { saved }
    }

    private suspend fun commitForSelectedProfile(owner: SimklAuthScope, commit: suspend () -> Boolean): Boolean {
        val manager = profiles ?: return commit()
        return manager.selectionMutex.withLock {
            if (manager.savedActiveProfileId() != owner.profileId) return@withLock false
            currentCoroutineContext().ensureActive()
            commit()
        }
    }

    suspend fun synchronizeUserSettings(
        activityWatermark: String?,
        authScope: SimklAuthScope = currentScope()
    ) {
        if (!matchesConnection(authScope, true)) return
        try {
            val auth = storage.scopedAuth.value
            if (auth.scope != authScope) return
            if (auth.state.accountId == null) {
                refreshUserSettings(activityWatermark, authScope)
                return
            }
            when (simklSettingsRefreshAction(auth.state, activityWatermark)) {
                SimklSettingsRefreshAction.NONE -> Unit
                SimklSettingsRefreshAction.RECORD_WATERMARK -> {
                    commitForSelectedProfile(authScope) {
                        storage.recordSettingsActivityWatermark(requireNotNull(activityWatermark), authScope)
                    }
                }
                SimklSettingsRefreshAction.FETCH -> refreshUserSettings(activityWatermark, authScope)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            Unit
        }
    }

    fun cancelPinAuth(scope: SimklAuthScope = currentScope()): Boolean =
        storage.clearPinSession(scope = scope)

    suspend fun disconnect(scope: SimklAuthScope = currentScope()): Boolean =
        storage.clearAuth(scope = scope)

    private suspend fun executeAuthRequest(request: SimklApiRequest, owner: SimklAuthScope): SimklApiResponse = try {
        apiClient.execute(request, expectedAuthScope = owner)
    } catch (error: CancellationException) {
        throw error
    } catch (error: SimklAuthException) {
        throw error
    } catch (error: SimklApiException) {
        val reason = if (error.errorCode == "auth_scope_changed") SimklAuthError.PIN_INVALIDATED else SimklAuthError.NETWORK
        throw SimklAuthException(reason, error)
    } catch (error: Exception) {
        throw SimklAuthException(SimklAuthError.NETWORK, error)
    }

    private fun decodePinResponse(body: String): SimklPinResponse =
        runCatching { json.decodeFromString<SimklPinResponse>(body) }
            .getOrElse { throw SimklAuthException(SimklAuthError.INVALID_PIN_RESPONSE, it) }

    private companion object {
        val PIN_PATTERN = Regex("[A-Za-z0-9]{4,12}")
    }
}
