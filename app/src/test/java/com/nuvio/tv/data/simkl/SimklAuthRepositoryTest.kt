package com.nuvio.tv.data.simkl

import com.nuvio.tv.core.profile.ProfileManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class SimklAuthRepositoryTest {
    @Test
    fun `pin creation persists documented session fields`() = runTest {
        val harness = Harness(
            response(
                200,
                """{"result":"OK","device_code":"DEVICE_CODE","user_code":"A1B2C","verification_uri":"https://simkl.com/pin","expires_in":900,"interval":5}"""
            )
        )

        val session = harness.repository.startPinAuth()

        assertEquals("A1B2C", session.userCode)
        assertEquals("https://simkl.com/pin", session.verificationUri)
        assertEquals(900_000L, session.expiresAtEpochMs)
        assertEquals(5, session.intervalSeconds)
        assertEquals(SimklConnectionMode.AWAITING_APPROVAL, harness.storage.state.value.mode)
        assertFalse("Authorization" in harness.engine.requests.single().headers)
    }

    @Test
    fun `pending poll keeps the original pin session`() = runTest {
        val harness = Harness(response(200, """{"result":"KO","message":"Authorization pending"}"""))
        harness.storage.savePinSession(session())

        assertEquals(SimklPinPollResult.Pending, harness.repository.pollPin())
        assertEquals("ABCDE", harness.storage.state.value.pinSession?.userCode)
        assertFalse(harness.storage.state.value.isAuthenticated)
    }

    @Test
    fun `approved pin stores token clears code and loads identity`() = runTest {
        val harness = Harness(
            response(200, """{"result":"OK","access_token":"secret-token"}"""),
            response(200, """{"user":{"name":"viewer"},"account":{"id":42}}""")
        )
        harness.storage.savePinSession(session())

        assertEquals(SimklPinPollResult.Authorized, harness.repository.pollPin())

        assertEquals("secret-token", harness.storage.accessToken())
        assertNull(harness.storage.state.value.pinSession)
        assertTrue(harness.storage.state.value.isAuthenticated)
        assertEquals("viewer", harness.storage.state.value.username)
        assertEquals(42L, harness.storage.state.value.accountId)
        assertEquals("Bearer secret-token", harness.engine.requests.last().headers["Authorization"])
    }

    @Test
    fun `approved pin remains connected when identity fetch fails`() = runTest {
        val harness = Harness(
            response(200, """{"result":"OK","access_token":"secret-token"}"""),
            response(400, """{"error":"settings_unavailable"}""")
        )
        harness.storage.savePinSession(session())

        assertEquals(SimklPinPollResult.Authorized, harness.repository.pollPin())
        assertTrue(harness.storage.state.value.isAuthenticated)
        assertEquals("secret-token", harness.storage.accessToken())
        assertNull(harness.storage.state.value.username)
    }

    @Test
    fun `connected account can recover a missing normalized identity`() = runTest {
        val harness = Harness(
            response(200, """{"user":{"name":"  Actual Viewer  "},"account":{"id":42}}""")
        )
        harness.storage.completePinAuthorization("secret-token", harness.storage.currentScope())

        assertEquals("Actual Viewer", harness.repository.refreshUserSettings())
        assertEquals("Actual Viewer", harness.storage.state.value.username)
        assertEquals(42L, harness.storage.state.value.accountId)
        assertTrue(harness.storage.state.value.hasFetchedUserSettings)
    }

    @Test
    fun `fresh init response while polling invalidates original code`() = runTest {
        val harness = Harness(
            response(
                200,
                """{"result":"OK","device_code":"DEVICE_CODE","user_code":"ZZZZZ","verification_uri":"https://simkl.com/pin","expires_in":900,"interval":5}"""
            )
        )
        harness.storage.savePinSession(session())

        assertEquals(SimklPinPollResult.Invalidated, harness.repository.pollPin())
        assertNull(harness.storage.state.value.pinSession)
        assertEquals(SimklAuthError.PIN_INVALIDATED, harness.storage.state.value.error)
    }

    @Test
    fun `expired pin stops without a network request`() = runTest {
        val harness = Harness()
        harness.now = 20_000L
        harness.storage.savePinSession(session(expiresAt = 10_000L))

        assertEquals(SimklPinPollResult.Expired, harness.repository.pollPin())
        assertTrue(harness.engine.requests.isEmpty())
        assertEquals(SimklAuthError.PIN_EXPIRED, harness.storage.state.value.error)
    }

    @Test
    fun `missing client id fails before network access`() {
        val harness = Harness(configuration = SimklApiConfiguration("", "nuvio", "1.0"))

        val error = assertThrows(SimklAuthException::class.java) {
            kotlinx.coroutines.runBlocking { harness.repository.startPinAuth() }
        }

        assertEquals(SimklAuthError.MISSING_CLIENT_ID, error.error)
        assertTrue(harness.engine.requests.isEmpty())
    }

    @Test
    fun `disconnect removes identity pin and access token`() = runTest {
        val harness = Harness()
        harness.storage.completePinAuthorization("token", harness.storage.currentScope())
        harness.storage.saveIdentity("viewer", 42)
        harness.storage.savePinSession(session())

        harness.repository.disconnect()

        assertNull(harness.storage.accessToken())
        assertEquals(SimklAuthState(), harness.storage.state.value)
    }

    @Test
    fun `approved pin is discarded when the active profile changes during polling`() = runTest {
        val harness = Harness(response(200, """{"result":"OK","access_token":"profile-one-token"}"""))
        harness.storage.savePinSession(session())
        harness.engine.beforeResponse = { harness.storage.switchProfile(2) }

        assertEquals(SimklPinPollResult.Invalidated, harness.repository.pollPin())
        assertNull(harness.storage.accessToken())

        harness.storage.switchProfile(1)

        assertNull(harness.storage.accessToken())
        assertFalse(harness.storage.state.value.isAuthenticated)
    }

    @Test
    fun `delayed unauthorized response cannot disconnect the newly active profile`() = kotlinx.coroutines.runBlocking {
        val harness = Harness(response(401))
        harness.storage.completePinAuthorization("profile-one-token", harness.storage.currentScope())
        harness.storage.switchProfile(2)
        harness.storage.completePinAuthorization("profile-two-token", harness.storage.currentScope())
        harness.storage.switchProfile(1)
        harness.engine.beforeResponse = { harness.storage.switchProfile(2) }

        assertThrows(SimklApiException::class.java) {
            kotlinx.coroutines.runBlocking { harness.repository.refreshUserSettings() }
        }

        assertEquals("profile-two-token", harness.storage.accessToken())
        assertTrue(harness.storage.state.value.isAuthenticated)
        assertNull(harness.storage.state.value.error)
    }

    @Test
    fun `stale scope cannot cancel the next profile PIN or disconnect its account`() = runTest {
        val harness = Harness()
        val owner = harness.storage.currentScope()
        harness.storage.switchProfile(2)
        val nextScope = harness.storage.currentScope()
        harness.storage.completePinAuthorization("profile-two", nextScope)
        val pending = session()
        harness.storage.savePinSession(pending, nextScope)

        assertFalse(harness.repository.cancelPinAuth(owner))
        assertFalse(harness.repository.disconnect(owner))
        assertEquals(pending, harness.storage.state.value.pinSession)
        assertTrue(harness.storage.state.value.isAuthenticated)
        assertTrue(harness.engine.requests.isEmpty())
    }

    @Test
    fun `late PIN approval fails at selection boundary even while credential scope is unchanged`() = runTest {
        val revision = MutableStateFlow(0L)
        val selected = MutableStateFlow(1)
        val profiles = mockk<ProfileManager> {
            every { selectionMutex } returns Mutex()
            every { profileSelectionRevision } returns revision
            coEvery { savedActiveProfileId() } coAnswers { selected.value }
        }
        val harness = Harness(
            response(200, """{"result":"OK","access_token":"fixture"}"""),
            profiles = profiles
        )
        val owner = harness.storage.currentScope()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        harness.storage.savePinSession(session())
        harness.engine.beforeResponse = {
            entered.complete(Unit)
            release.await()
        }

        val poll = async { harness.repository.pollPin(owner) }
        entered.await()
        selected.value = 2
        revision.value++
        release.complete(Unit)

        assertEquals(owner, harness.storage.currentScope())
        assertEquals(SimklPinPollResult.Invalidated, poll.await())
        assertFalse(harness.storage.state.value.isAuthenticated)
        assertEquals(1, harness.engine.requests.size)
    }

    private class Harness(
        vararg responses: SimklRawHttpResponse,
        configuration: SimklApiConfiguration = SimklApiConfiguration("client-id", "nuvio", "1.0"),
        profiles: ProfileManager? = null
    ) {
        var now = 0L
        val engine = RecordingEngine(*responses)
        val storage = FakeStorage()
        val client = SimklApiClient(
            engine = engine,
            configuration = configuration,
            authorization = storage::authorization,
            isCurrentScope = storage::isCurrent,
            onUnauthorized = { authorization ->
                storage.clearAuth(
                    error = SimklAuthError.AUTHORIZATION_REVOKED,
                    scope = authorization.scope,
                    expectedAccessToken = authorization.accessToken
                )
            },
            nowEpochMs = { now },
            sleep = { now += it },
            retryJitterMs = { 0L }
        )
        val repository = SimklAuthRepository(client, configuration, storage, profiles) { now }
    }

    internal class FakeStorage : SimklAuthStorage {
        private val profiles = mutableMapOf(1 to StoredProfile())
        private val mutableState = MutableStateFlow(SimklAuthState())
        private var activeProfileId = 1
        private var generation = 0L
        override val state: StateFlow<SimklAuthState> = mutableState
        private val mutableScopedAuth = MutableStateFlow(SimklScopedAuth(currentScope(), mutableState.value))
        override val scopedAuth: StateFlow<SimklScopedAuth> = mutableScopedAuth
        override val scopeMutex = Mutex()

        override fun currentScope() = SimklAuthScope(activeProfileId, generation)

        override fun isCurrent(scope: SimklAuthScope): Boolean = scope == currentScope()

        override fun authorization(): SimklAuthorization? {
            val token = currentProfile().token ?: return null
            return SimklAuthorization(currentScope(), token)
        }

        override fun savePinSession(session: SimklPinSession, scope: SimklAuthScope): Boolean =
            mutate(scope) { profile ->
                profile.state = profile.state.copy(pinSession = session, error = null)
            }

        override fun clearPinSession(error: SimklAuthError?, scope: SimklAuthScope): Boolean =
            mutate(scope) { profile ->
                profile.state = profile.state.copy(pinSession = null, error = error)
            }

        override suspend fun completePinAuthorization(
            token: String, scope: SimklAuthScope, expectedSession: SimklPinSession?
        ): Boolean = scopeMutex.withLock {
            if (expectedSession != null && state.value.pinSession != expectedSession) return@withLock false
            mutate(scope) { profile ->
                profile.token = token
                profile.state = profile.state.copy(
                    isAuthenticated = true,
                    pinSession = null,
                    error = null
                )
            }
        }

        override suspend fun saveIdentity(
            username: String?,
            accountId: Long?,
            settingsActivityWatermark: String?,
            scope: SimklAuthScope
        ): Boolean = scopeMutex.withLock {
            mutate(scope) { profile ->
                profile.state = profile.state.copy(
                    username = username,
                    accountId = accountId,
                    hasFetchedUserSettings = true,
                    settingsActivityWatermark = settingsActivityWatermark
                        ?: profile.state.settingsActivityWatermark
                )
            }
        }

        override fun recordSettingsActivityWatermark(
            watermark: String,
            scope: SimklAuthScope
        ): Boolean = mutate(scope) { profile ->
            profile.state = profile.state.copy(settingsActivityWatermark = watermark)
        }

        override suspend fun clearAuth(
            error: SimklAuthError?,
            scope: SimklAuthScope,
            expectedAccessToken: String?
        ): Boolean = scopeMutex.withLock {
            if (!isCurrent(scope)) return@withLock false
            val profile = currentProfile()
            if (expectedAccessToken != null && profile.token != expectedAccessToken) return@withLock false
            profile.token = null
            profile.state = SimklAuthState(error = error)
            generation += 1L
            publish()
            true
        }

        override fun removeProfile(profileId: Int) {
            profiles.remove(profileId)
            if (profileId == activeProfileId) {
                generation += 1L
                profiles[profileId] = StoredProfile()
                publish()
            }
        }

        override fun clearAllProfiles() {
            profiles.clear()
            generation += 1L
            profiles[activeProfileId] = StoredProfile()
            publish()
        }

        suspend fun switchProfile(profileId: Int) = scopeMutex.withLock {
            if (profileId != activeProfileId) {
                activeProfileId = profileId
                generation += 1L
            }
            profiles.getOrPut(profileId, ::StoredProfile)
            publish()
        }

        private fun currentProfile(): StoredProfile = profiles.getOrPut(activeProfileId, ::StoredProfile)

        private fun mutate(scope: SimklAuthScope, block: (StoredProfile) -> Unit): Boolean {
            if (!isCurrent(scope)) return false
            block(currentProfile())
            publish()
            return true
        }

        private fun publish() {
            val state = currentProfile().state
            mutableScopedAuth.value = SimklScopedAuth(currentScope(), state)
            mutableState.value = state
        }

        private data class StoredProfile(
            var token: String? = null,
            var state: SimklAuthState = SimklAuthState()
        )
    }

    private class RecordingEngine(vararg responses: SimklRawHttpResponse) : SimklHttpEngine {
        private val responses = ArrayDeque(responses.toList())
        val requests = mutableListOf<Request>()
        var beforeResponse: (suspend (Int) -> Unit)? = null

        override suspend fun execute(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: String
        ): SimklRawHttpResponse {
            requests += Request(method, url, headers, body)
            beforeResponse?.invoke(requests.size)
            return responses.removeFirst()
        }
    }

    private data class Request(
        val method: String,
        val url: String,
        val headers: Map<String, String>,
        val body: String
    )

    private fun session(expiresAt: Long = 100_000L) = SimklPinSession(
        userCode = "ABCDE",
        verificationUri = "https://simkl.com/pin",
        expiresAtEpochMs = expiresAt,
        intervalSeconds = 5
    )

    private fun response(status: Int, body: String = "") = SimklRawHttpResponse(status, body)
}
