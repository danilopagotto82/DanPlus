package com.nuvio.tv.core.ordemcerta

import android.content.Intent
import android.os.SystemClock
import androidx.annotation.MainThread
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.ratinglimit.RatingLimitGate
import com.nuvio.tv.domain.model.AuthState
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl

/** Browser and app-link entry points for a future approved LAB registration. */
@Singleton
internal class OcFamilyAccessRuntime @Inject constructor(
    private val profiles: ProfileManager,
    private val ratings: RatingLimitGate,
    private val auth: AuthManager,
    private val compactAccess: OcCompactAccess,
    private val refreshStore: OcRefreshStore
) {
    private class Pending(val origin: HttpUrl, val oauth: OcManagedOAuth, val target: Binding, val epoch: Long, val compact: Boolean)
    private data class Binding(val profile: OcFamilyProfile, val account: String?, val serverProfile: String?)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val epoch = AtomicLong()
    private var target: Binding? = null
    private var pending: Pending? = null
    private var session: OcFamilyHttpsProvider? = null
    private var operation: Job? = null
    private var expiry: Job? = null
    private var automatic: Job? = null
    private var repinned = false
    private val installed = MutableStateFlow<OcFamilyProvider?>(null)
    val provider = installed.asStateFlow()
    private val compactInstalled = MutableStateFlow<OcCompactOAuthGrant?>(null)
    val compactOAuthGrant = compactInstalled.asStateFlow()
    private val conventional = MutableStateFlow<OcConventionalReader?>(null)
    val conventionalReader = conventional.asStateFlow()
    private val conventionalActive = MutableStateFlow<OcProtectedSession?>(null)
    val conventionalSession = conventionalActive.asStateFlow()

    suspend fun refreshConventional() {
        val reader = conventional.value ?: return
        val loaded = withContext(Dispatchers.IO) { reader.open() }
        if (conventional.value !== reader) return
        conventionalActive.value = loaded
    }

    init {
        if (ORDEM_CERTA_NATIVE_HOMOLOGATED) scope.launch {
            val selections = combine(profiles.activeProfileId, profiles.activeProfileReady,
                profiles.profileSelectionRevision, profiles.profileHistoryGenerationChanges) { _, _, _, _ -> Unit }
            combine(selections, ratings.limits, auth.authState) { _, _, _ -> binding() }.collect {
                if (target != null && target != it) revoke()
                if (it != null && target == null && compactAccess.remoteMode.value) resumeRegisteredCompact()
            }
        }
    }

    @MainThread
    fun begin(origin: HttpUrl, registration: OcOAuthRegistration): Intent? {
        if (registration.isCompactNative) return null
        return beginAttempt(origin, registration, false)
    }

    @MainThread
    fun beginRegisteredCompact(): Intent? = beginCompact(OcCompactRemoteBinding.origin, OcCompactRemoteBinding.registration)

    @MainThread
    fun beginCompact(origin: HttpUrl, registration: OcOAuthRegistration): Intent? {
        if (!remoteVariantAllowed() || !registration.isCompactNative) return null
        return beginAttempt(origin, registration, true)
    }

    private fun beginAttempt(origin: HttpUrl, registration: OcOAuthRegistration, compact: Boolean): Intent? {
        if (!registration.matchesOrigin(origin)) return null
        val selected = binding() ?: return null
        if (compact && (selected.profile.id != "1" || registration !== OcCompactRemoteBinding.registration || !compactAccess.selectRemote())) return null
        val oauth = OcManagedOAuth.begin(registration) ?: return null
        revoke()
        if (compact && !refreshStore.clear()) return null
        target = selected
        val attempt = Pending(origin, oauth, selected, epoch.get(), compact)
        pending = attempt
        expiry = scope.launch { delay(300_000L); if (pending === attempt) revoke() }
        return oauth.browserIntent()
    }

    /** Called only by the approved Android App Link handler after the browser returns. */
    @MainThread
    fun acceptCallback(callback: HttpUrl) {
        val attempt = pending ?: return
        if (attempt.compact || operation?.isActive == true) return
        fun current() = epoch.get() == attempt.epoch && binding() == attempt.target
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val opaque = attempt.oauth.finish(callback, ::current) ?: return@launch
                if (!current()) return@launch
                pending = null
                expiry?.cancel()
                lateinit var reader: OcFamilyHttpsProvider
                reader = OcFamilyHttpsProvider(attempt.origin, attempt.target.profile, opaque, ::current) {
                    scope.launch { repin(reader) }
                }
                session = reader
                if (!reader.refreshGrant() || !current()) {
                    revoke()
                    return@launch
                }
                installed.value = reader
                monitor(reader)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current()) revoke()
            }
        }
        operation = job
        job.start()
    }

    // Exact native return is bound to the SAME pending profile/account and one-time PKCE state.
    @MainThread
    fun acceptCompactCallback(raw: String): Boolean {
        val attempt = pending ?: return false
        if (!attempt.compact || operation?.isActive == true || !attempt.oauth.matchesNativeReturn(raw)) return false
        fun current() = epoch.get() == attempt.epoch && binding() == attempt.target
        if (!current()) return false
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val opaque = attempt.oauth.finishNative(raw, ::current)
                if (opaque == null || !current()) {
                    if (current()) revoke()
                    return@launch
                }
                pending = null
                expiry?.cancel()
                val now = System.currentTimeMillis()
                val cacheScope = bindingScope(attempt.target)
                val grant = OcCompactOAuthGrant(attempt.origin, opaque, ::current, refreshStore,
                    cacheScope, now, now + OcRefreshEnvelope.MAX_GRANT_MS)
                val persisted = withContext(Dispatchers.IO) { grant.persistInitial() }
                if (!persisted || !current()) { if (current()) revoke(); return@launch }
                compactInstalled.value = grant
                startCompact(grant, cacheScope, explicit = true)
                if (!grant.retainsRefreshOwnership() && current()) revoke()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current()) revoke()
            }
        }
        operation = job
        job.start()
        return true
    }

    // Cold restore consumes a saved owner-bound refresh token before one official exchange.
    @MainThread
    fun resumeRegisteredCompact() {
        if (!remoteVariantAllowed() || !compactAccess.remoteMode.value ||
            pending != null || operation?.isActive == true || compactInstalled.value?.retainsRefreshOwnership() == true) return
        val selected = binding()?.takeIf { it.profile.id == "1" } ?: return
        target = selected
        val generation = epoch.incrementAndGet()
        val cacheScope = bindingScope(selected)
        fun current() = epoch.get() == generation && binding() == selected
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val record = withContext(Dispatchers.IO) { refreshStore.take(cacheScope, ::current) }
                if (record == null || !current()) return@launch
                val grant = OcCompactOAuthGrant(OcCompactRemoteBinding.origin, null, ::current, refreshStore,
                    cacheScope, record.issued, record.until)
                if (!withContext(Dispatchers.IO) { grant.restore(record) } || !current()) {
                    if (current()) revoke()
                    return@launch
                }
                compactInstalled.value = grant
                startCompact(grant, cacheScope, explicit = false)
                if (!grant.retainsRefreshOwnership() && current()) revoke()
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { if (current()) revoke() }
        }
        operation = job
        job.start()
    }

    private suspend fun startCompact(grant: OcCompactOAuthGrant, cacheScope: String, explicit: Boolean) {
        val selected = binding() ?: return
        if (!grant.current() || selected.profile.id != "1") return
        conventional.value = OcConventionalReader(grant, selected.profile)
        refreshConventional()
    }

    // Historical recovery path only. Not called by the conventional family addon.
    private suspend fun startLegacyCompact(grant: OcCompactOAuthGrant, cacheScope: String, explicit: Boolean) {
        compactAccess.connectRemote(grant, cacheScope, explicit)
        if (!compactAccess.automatic(grant)) {
            compactAccess.refresh()
            return
        }
        fun owner() = compactInstalled.value === grant && compactAccess.automatic(grant)
        if (!owner()) return
        expiry?.cancel()
        expiry = scope.launch {
            compactAccess.edition.collectLatest { edition ->
                if (edition == null || edition.remote !== grant) return@collectLatest
                val deadline = minOf(edition.expiresAtElapsedMs, grant.expiresAt())
                delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                if (owner()) compactAccess.expireRemote(edition)
            }
        }
        automatic?.cancel()
        automatic = scope.launch {
            try {
                while (owner() && grant.retainsRefreshOwnership()) {
                    compactAccess.refresh()
                    if (!owner() || !grant.retainsRefreshOwnership()) break
                    val now = SystemClock.elapsedRealtime()
                    val edition = compactAccess.edition.value
                    val next = edition?.expiresAtElapsedMs?.minus(now)?.minus(30_000L) ?: 60_000L
                    val refreshIn = grant.expiresAt() - now - 25_000L
                    delay(minOf(next, refreshIn, 120_000L).coerceAtLeast(5_000L))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (compactInstalled.value === grant) revoke()
                return@launch
            }
            if (compactInstalled.value === grant) revoke()
        }
    }

    private fun remoteVariantAllowed():Boolean = OcCompactRemoteBinding.homologated &&
        OcCallbackVariantPolicy.allows(BuildConfig.APPLICATION_ID, BuildConfig.FLAVOR,
            BuildConfig.BUILD_TYPE, BuildConfig.DEBUG, BuildConfig.SIGNATURE_LAB)

    private fun bindingScope(b: Binding): String {
        fun part(s: String?) = s?.let { it.length.toString() + ":" + it } ?: "-"
        return "oc-family-v1|" + part(OcCompactRemoteBinding.registration.clientId) + "|" +
            part(OcCompactRemoteBinding.manifest.toString()) + "|" + part(b.account) + "|" +
            part(b.serverProfile) + "|" + part(b.profile.id) + "|" + b.profile.historyGeneration
    }

    @MainThread
    private suspend fun repin(reader: OcFamilyHttpsProvider) {
        if (session !== reader) return
        if (repinned) {
            revoke()
            return
        }
        repinned = true
        expiry?.cancel()
        if (reader.refreshGrant() && session === reader) monitor(reader)
        else if (session === reader) revoke()
    }

    private fun monitor(reader: OcFamilyHttpsProvider) {
        expiry?.cancel()
        expiry = scope.launch {
            reader.activeGrant.collectLatest { grant ->
                if (grant == null) return@collectLatest
                delay((grant.expiresAtElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                if (session === reader && reader.activeGrant.value === grant) revoke()
            }
        }
    }

    @MainThread
    fun revoke() {
        epoch.incrementAndGet()
        automatic?.cancel()
        automatic = null
        expiry?.cancel()
        operation?.cancel()
        expiry = null
        operation = null
        pending = null
        target = null
        session?.revoke()
        session = null
        installed.value = null
        conventional.value = null
        conventionalActive.value = null
        compactInstalled.value?.revoke()
        compactInstalled.value = null
        compactAccess.detachRemote()
        if (compactAccess.remoteMode.value) refreshStore.clear()
        repinned = false
    }

    private fun binding(): Binding? {
        if (!ORDEM_CERTA_NATIVE_HOMOLOGATED || !profiles.activeProfileReady.value ||
            auth.authState.value is AuthState.Loading) return null
        val id = profiles.activeProfileId.value
        if (ratings.limitFor(id) != null) return null
        val profile = profiles.activeProfile ?: return null
        return Binding(OcFamilyProfile(id.toString(), profiles.profileSelectionRevision.value,
            profiles.profileHistoryGenerationChanges.value), auth.currentUserId, profile.serverProfileId?.toString())
    }
}
