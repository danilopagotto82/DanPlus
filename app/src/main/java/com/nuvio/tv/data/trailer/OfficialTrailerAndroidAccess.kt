package com.nuvio.tv.data.trailer

import android.content.Context
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.AtomicFile
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.profile.ProfilePreferenceCipher
import com.nuvio.tv.core.ratinglimit.RatingLimitGate
import com.nuvio.tv.core.sync.ProfileSyncService
import com.nuvio.tv.data.local.ProfileLockStateDataStore
import com.nuvio.tv.domain.model.ServerConfiguration
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.UserProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val ACCESS_MS = 30L * 60 * 1000
internal const val OFFICIAL_TRAILER_EDIT_MS = 120_000L

@Singleton
internal class OfficialTrailerAndroidAccess @Inject constructor(
    @ApplicationContext private val context: Context,
    private val auth: AuthManager,
    private val server: ServerConfiguration,
    private val profiles: ProfileManager,
    private val rating: RatingLimitGate,
    private val pinService: ProfileSyncService,
    lockStates: ProfileLockStateDataStore
) {
    internal data class Binding(
        val authority: String, val user: String, val remoteProfile: String, val revision: Long, val generation: Long
    )
    internal class Edit internal constructor(
        internal val binding: Binding, internal val until: Long, internal val deviceLock: TrailerDeviceLock? = null
    ) {
        private val used = AtomicBoolean()
        fun available() = !used.get()
        fun consume() = used.compareAndSet(false, true)
        fun cancel() { used.set(true) }
    }
    internal class Commission internal constructor(
        internal val binding: Binding,
        val challenge: TrailerOwnerChallenge
    )
    private class Credential(val revision: String, val key: String, val channels: Set<String>,
        val localGrant: TrailerLocalGrant? = null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pinEnabled = if (OFFICIAL_TRAILER_DETAILS_ENABLED) {
        lockStates.pinEnabled.stateIn(scope, SharingStarted.Eagerly, emptyMap())
    } else MutableStateFlow(emptyMap<Int, Boolean>())
    private val edits = Mutex()
    private val change = MutableStateFlow(0L)
    @Volatile private var localInstallation: String? = null
    private val rejected = ConcurrentHashMap.newKeySet<String>()
    private val source = MutableStateFlow<OfficialTrailerAccess?>(null)
    val access = source.asStateFlow()
    private val centralKey = BuildConfig.DANPLUS_YOUTUBE_DATA_API_KEY.takeIf {
        officialTrailerKey.matches(it)
    }
    val centralMode: Boolean get() = centralKey != null
    private val centralPreference = MutableStateFlow<Boolean?>(null)
    val centralEnabled = centralPreference.asStateFlow()

    private fun centralConsentFile(target: Binding) =
        AtomicFile(File(context.noBackupFilesDir, "official-trailer-central-consent-" + slot(target)))

    private fun centralConsent(target: Binding): Boolean = runCatching {
        val file = centralConsentFile(target)
        file.baseFile.length() == 1L && file.readFully().contentEquals(byteArrayOf(1))
    }.getOrDefault(false)

    // A centrally provisioned key is not a profile grant. Preserve the existing
    // authenticated primary-profile, PIN-enabled, custom-server and rating gates.
    // The user consents once on this installation; no local API-key entry is needed.
    suspend fun setCentralEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!centralMode) return@withContext false
        edits.withLock {
            profiles.selectionMutex.withLock selection@{
                val target = binding()?.takeIf { profiles.savedActiveProfileId() == 1 }
                    ?: return@selection false
                currentCoroutineContext().ensureActive()
                source.value = null
                change.value += 1L
                try {
                    val file = centralConsentFile(target)
                    if (enabled) {
                        val stream = file.startWrite()
                        try {
                            stream.write(byteArrayOf(1))
                            file.finishWrite(stream)
                        } catch (failure: Exception) {
                            file.failWrite(stream)
                            throw failure
                        }
                    } else file.delete()
                    val success = centralConsent(target) == enabled
                    centralPreference.value = if (binding() == target) centralConsent(target) else null
                    if (enabled && success) rejected.remove("central-lab-v1")
                    success
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                } finally {
                    change.value += 1L
                }
            }
        }
    }

    init {
        if (OFFICIAL_TRAILER_DETAILS_ENABLED) scope.launch {
            // Read the installation identity only on IO. Creation requires explicit commissioning.
            edits.withLock { localInstallation = installationId(create = false) }
            val selection = combine(profiles.activeProfileId, profiles.activeProfileReady,
                profiles.profileSelectionRevision, profiles.profileHistoryGenerationChanges, profiles.profiles) {
                    _, _, _, _, _ -> Unit
                }
            combine(selection, auth.authState, pinEnabled, rating.limits, change) { _, _, _, _, revision -> revision }
                .collectLatest { revision ->
                    val target = profiles.selectionMutex.withLock {
                        accessBinding()?.takeIf { profiles.savedActiveProfileId() == 1 }
                    }
                    val central = target != null && target.authority != LOCAL_AUTHORITY && centralMode
                    val optedIn = central && target != null && edits.withLock { centralConsent(target) }
                    centralPreference.value = if (central) optedIn else null
                    if (target == null || (central && !optedIn)) return@collectLatest
                    val credential = if (central) Credential("central-lab-v1", requireNotNull(centralKey), emptySet())
                        else edits.withLock { read(target) } ?: return@collectLatest
                    val local = target.authority == LOCAL_AUTHORITY
                    // Local playback permission comes only from a successfully enrolled, encrypted record.
                    // The short-lived proof still protects all edits; it is not a playback timer.
                    val expires = if (local) Long.MAX_VALUE else SystemClock.elapsedRealtime() + ACCESS_MS
                    fun live() = revision == change.value && target == accessBinding() &&
                        (!local || credential.localGrant?.matches(OfficialTrailerOwnerProof.fingerprint, currentDeviceLock()) == true) &&
                        credential.revision !in rejected && SystemClock.elapsedRealtime() < expires
                    if (!live()) return@collectLatest
                    lateinit var issued: OfficialTrailerAccess
                    val client = AndroidOfficialTrailerApiClient.create(context, credential.key, ::live) {
                        rejected.add(credential.revision)
                        source.compareAndSet(issued, null)
                    } ?: return@collectLatest
                    // Both central opted-in LAB credentials and owner-enrolled manual credentials
                    // have already passed PIN/commission, HTTPS, profile and rating gates.
                    // Enabling generalConsent allows automatic Extras discovery and best-trailer
                    // resolution on detail entry (REV06-YT-DETAIL-AUTO-01) without embedding secrets.
                    issued = OfficialTrailerAccess("1", target.revision, expires, credential.channels, true, client,
                        generalConsent = true)
                    try {
                        if (live()) {
                            source.value = issued
                            if (local) awaitCancellation()
                            else {
                                delay((expires - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                                if (central && revision == change.value && target == accessBinding() &&
                                    credential.revision !in rejected) change.value += 1L
                            }
                        }
                    } finally {
                        source.compareAndSet(issued, null)
                        client.close()
                    }
                }
        }
    }

    internal enum class ConnectionStatus {
        CONNECTED, NOT_CONFIGURED, LIMIT, UNAVAILABLE, DAILY_QUOTA, RATE_LIMIT, INVALID_KEY,
        API_DISABLED, RESTRICTION, FORBIDDEN, NETWORK, SERVICE, BAD_RESPONSE, STORAGE_ERROR
    }
    private fun status(outcome: OfficialYoutubeOutcome?): ConnectionStatus = when(outcome) {
        null -> ConnectionStatus.UNAVAILABLE
        OfficialYoutubeOutcome.LOCAL_LIMIT -> ConnectionStatus.LIMIT
        else -> ConnectionStatus.valueOf(outcome.name)
    }
    suspend fun quotaUsage(): OfficialYoutubeUsage? =
        if (accessBinding() != null) OfficialTrailerQuota.snapshot(context).takeIf { accessBinding() != null } else null

    /** A manual test may recover a rejected lease only after rechecking the same owner and consent.
     * It never clears quotas, mutates keys, relaxes PIN/rating/identity or issues an extra network probe. */
    private suspend fun retryDeniedLease(target: Binding): OfficialTrailerAccess? {
        val revived = edits.withLock {
            if (accessBinding() != target) return@withLock false
            val revision = if (target.authority != LOCAL_AUTHORITY && centralMode) {
                if (!centralConsent(target)) return@withLock false
                "central-lab-v1"
            } else read(target)?.revision ?: return@withLock false
            if (rejected.remove(revision)) change.value += 1L
            true
        }
        if (!revived || accessBinding() != target) return null
        return kotlinx.coroutines.withTimeoutOrNull(2500L) { access.filterNotNull().first() }
            ?.takeIf { accessBinding() == target && it.profileRevision == target.revision }
    }

    /** User-initiated connectivity check, using the same scoped client and details quota. */
    suspend fun testConnection(): ConnectionStatus {
        try {
            val target = accessBinding() ?: return ConnectionStatus.NOT_CONFIGURED
            val issued = source.value ?: retryDeniedLease(target) ?: return ConnectionStatus.NOT_CONFIGURED
            fun live() = source.value === issued && target == accessBinding() &&
                SystemClock.elapsedRealtime() < issued.expiresAtElapsedMs
            if (!live()) return ConnectionStatus.NOT_CONFIGURED
            // A public IFrame documentation sample; availability is not required to prove HTTP connectivity.
            val request = OfficialTrailerDiscovery.details(listOf("M7lc1UVf-VE")) ?: return ConnectionStatus.UNAVAILABLE
            if (!OfficialTrailerQuota.reserve(context, request)) {
                val bucket = OfficialTrailerQuota.snapshot(context).details
                val outcome = bucket.last?.outcome
                return if (bucket.used >= bucket.limit && outcome != OfficialYoutubeOutcome.STORAGE_ERROR)
                    ConnectionStatus.LIMIT
                else status(outcome).let {
                    if (it == ConnectionStatus.CONNECTED || it == ConnectionStatus.UNAVAILABLE) ConnectionStatus.LIMIT else it
                }
            }
            if (!live()) return ConnectionStatus.NOT_CONFIGURED
            val started = System.currentTimeMillis()
            val body = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
                issued.execute(request, ::live)
            }
            if (body != null && live() && officialTrailerConnectionAccepted(body)) return ConnectionStatus.CONNECTED
            if (accessBinding() != target) return ConnectionStatus.NOT_CONFIGURED
            val last = OfficialTrailerQuota.snapshot(context).details.last?.takeIf { it.atMs >= started }
            return if (last?.outcome == OfficialYoutubeOutcome.CONNECTED) ConnectionStatus.BAD_RESPONSE
                else status(last?.outcome)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return ConnectionStatus.UNAVAILABLE
        }
    }

    fun editorProfile(): UserProfile? = binding()?.let { profiles.activeProfile }

    fun needsPrimaryPinSetup(): Boolean = false

    suspend fun verifyEditor(pin: String): Edit? = withContext(Dispatchers.IO) {
        edits.withLock {
            val target = profiles.selectionMutex.withLock {
                binding()?.takeIf { profiles.savedActiveProfileId() == 1 }
            } ?: return@withLock null
            if (!pinService.verifyPrimaryPinForCredentialEdit(target.user, target.remoteProfile, pin)) return@withLock null
            currentCoroutineContext().ensureActive()
            if (binding() != target) return@withLock null
            Edit(target, SystemClock.elapsedRealtime() + OFFICIAL_TRAILER_EDIT_MS)
        }
    }

    fun canEdit(edit: Edit) = edit.available() && editBinding(edit) == edit.binding &&
        (edit.deviceLock == null || secureLock() == (edit.deviceLock == TrailerDeviceLock.REQUIRED)) &&
        SystemClock.elapsedRealtime() < edit.until

    fun localCommissionAvailable(): Boolean =
        OfficialTrailerOwnerProof.key != null && localBinding("pending") != null

    fun isLocalCommissionProfile(): Boolean = localBinding("pending") != null

    suspend fun startCommission(): Commission? = withContext(Dispatchers.IO) {
        if (!localCommissionAvailable()) return@withContext null
        edits.withLock {
            profiles.selectionMutex.withLock selection@{
                val id = installationId(create = true) ?: return@selection null
                localInstallation = id
                val target = localBinding(id)?.takeIf { profiles.savedActiveProfileId() == 1 }
                    ?: return@selection null
                val lock = if (secureLock()) TrailerDeviceLock.REQUIRED else TrailerDeviceLock.UNAVAILABLE
                Commission(target, TrailerOwnerChallenge(id, 1, target.revision, target.generation,
                    UUID.randomUUID().toString(), SystemClock.elapsedRealtime() + OFFICIAL_TRAILER_EDIT_MS, lock))
            }
        }
    }

    @Suppress("DEPRECATION")
    fun confirmDeviceCredential(commission: Commission, title: String): Intent? =
        if (commission.challenge.lock == TrailerDeviceLock.REQUIRED && secureLock() &&
            localBinding(commission.binding.user) == commission.binding) {
            context.getSystemService(KeyguardManager::class.java)?.createConfirmDeviceCredentialIntent(title, null)
        } else null

    suspend fun verifyCommission(commission: Commission, proof: String, deviceConfirmed: Boolean): Edit? =
        withContext(Dispatchers.IO) {
            val key = OfficialTrailerOwnerProof.key ?: return@withContext null
            val challenge = commission.challenge
            val signed = OfficialTrailerOwnerProof.verify(key, challenge.request, proof)
            currentCoroutineContext().ensureActive()
            profiles.selectionMutex.withLock {
                val current = localBinding(commission.binding.user) == commission.binding &&
                    profiles.savedActiveProfileId() == 1 &&
                    (secureLock() == (challenge.lock == TrailerDeviceLock.REQUIRED))
                val now = SystemClock.elapsedRealtime()
                if (challenge.accept(now, current, deviceConfirmed, signed)) {
                    Edit(commission.binding, now + OFFICIAL_TRAILER_EDIT_MS, challenge.lock)
                } else null
            }
        }

    // A null input removes this owner's local credential. The UI never loads the old secret.
    suspend fun save(edit: Edit, key: String?, rawChannels: String): Boolean = withContext(Dispatchers.IO) {
        val credential = if (key == null) null else {
            if (!officialTrailerKey.matches(key)) return@withContext false
            val ids = officialTrailerChannels(rawChannels) ?: return@withContext false
            val grant = if (edit.binding.authority == LOCAL_AUTHORITY) {
                val fingerprint = OfficialTrailerOwnerProof.fingerprint ?: return@withContext false
                TrailerLocalGrant(fingerprint, edit.deviceLock ?: return@withContext false)
            } else null
            Credential(UUID.randomUUID().toString(), key, ids, grant)
        }
        edits.withLock {
            profiles.selectionMutex.withLock selection@{
                currentCoroutineContext().ensureActive()
                if (!canEdit(edit) || profiles.savedActiveProfileId() != 1 || !edit.consume()) return@selection false
                // Invalidate the active client before touching the credential on disk.
                source.value = null
                change.value += 1L
                try {
                    write(edit.binding, credential)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                } finally {
                    // Refresh only after the atomic write (or verified previous record on failure).
                    change.value += 1L
                }
            }
        }
    }

    private fun accessBinding(): Binding? = binding() ?:
        localInstallation?.let(::localBinding)

    private fun editBinding(edit: Edit) =
        if (edit.binding.authority == LOCAL_AUTHORITY) localBinding(edit.binding.user) else binding()

    private fun localBinding(installation: String): Binding? {
        if (!OFFICIAL_TRAILER_DETAILS_ENABLED || !BuildConfig.DANPLUS_FAMILY_LOCAL ||
            OfficialTrailerOwnerProof.fingerprint == null || server.isCustom || auth.authState.value != AuthState.SignedOut ||
            !profiles.activeProfileReady.value || !profiles.isPrimaryProfileActive || rating.limitFor(1) != null ||
            profiles.activeProfile?.let { it.isPrimary && it.serverProfileId.isNullOrBlank() } != true) return null
        return Binding(LOCAL_AUTHORITY, installation, "1", profiles.profileSelectionRevision.value,
            profiles.profileHistoryGenerationChanges.value)
    }

    private fun secureLock() = context.packageManager.hasSystemFeature(PackageManager.FEATURE_SECURE_LOCK_SCREEN) &&
        context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    private fun currentDeviceLock() = if (secureLock()) TrailerDeviceLock.REQUIRED else TrailerDeviceLock.UNAVAILABLE

    private fun installationId(create: Boolean): String? = try {
        val file = AtomicFile(File(context.noBackupFilesDir, "official-trailer-installation"))
        if (file.baseFile.exists()) {
            require(file.baseFile.length() == 36L)
            UUID.fromString(file.readFully().toString(Charsets.US_ASCII)).toString()
        } else if (!create) null else {
            val id = UUID.randomUUID().toString()
            val stream = file.startWrite()
            try {
                stream.write(id.toByteArray(Charsets.US_ASCII))
                file.finishWrite(stream)
            } catch (failure: Exception) {
                file.failWrite(stream)
                throw failure
            }
            id.takeIf { file.readFully().toString(Charsets.US_ASCII) == id }
        }
    } catch (_: Exception) {
        null
    }

    private fun binding(): Binding? {
        if (!OFFICIAL_TRAILER_DETAILS_ENABLED || server.isCustom || !server.isSecure || !profiles.activeProfileReady.value ||
            !profiles.isPrimaryProfileActive ||
            rating.limitFor(1) != null || !auth.hasLiveSession()) return null
        val user = auth.currentUserId ?: return null
        val remote = profiles.activeProfile?.takeIf(UserProfile::isPrimary)?.serverProfileId
            ?.takeIf(String::isNotBlank) ?: return null
        return Binding(server.backendUrl.trimEnd('/'), user, remote,
            profiles.profileSelectionRevision.value, profiles.profileHistoryGenerationChanges.value)
    }

    internal fun centralBlockReason(): String? {
        if (!OFFICIAL_TRAILER_DETAILS_ENABLED) return "Recurso de trailers oficiais desativado nesta compilação."
        if (server.isCustom) return "Servidor customizado detectado; use o servidor oficial seguro."
        if (!server.isSecure) return "Conexão não segura (HTTPS obrigatório)."
        if (!auth.hasLiveSession() || auth.currentUserId == null) return "Sessão expirada ou desconectada. Faça login novamente."
        if (!profiles.activeProfileReady.value) return "Perfil ainda carregando. Aguarde alguns segundos."
        if (!profiles.isPrimaryProfileActive) return "Troque para o perfil principal (ID 1) para ativar o YouTube."
        if (profiles.activeProfile?.takeIf(UserProfile::isPrimary)?.serverProfileId.isNullOrBlank()) return "Perfil principal sem vínculo de servidor."
        if (rating.limitFor(1) != null) return "Remova o limite de classificação indicativa do perfil principal."
        return null
    }

    private val cipher = ProfilePreferenceCipher("danplus.official.trailer.local.v1")

    private fun slot(binding: Binding): String {
        val identity = JSONArray(listOf(binding.authority, binding.user, binding.remoteProfile)).toString()
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun file(slot: String) = AtomicFile(File(context.noBackupFilesDir, "official-trailer-$slot"))

    private fun read(binding: Binding): Credential? = try {
        val slot = slot(binding)
        val file = file(slot)
        require(file.baseFile.length() <= 8192L)
        val record = JSONObject(cipher.open(slot, file.readFully().toString(Charsets.UTF_8)))
        val revision = UUID.fromString(record.getString("revision")).toString()
        val key = record.getString("key")
        val ids = record.getJSONArray("channels")
        require(officialTrailerKey.matches(key) && ids.length() in 0..50)
        val channels = (0 until ids.length()).map(ids::getString).toSet()
        require(channels.size == ids.length() && channels.all(officialTrailerChannel::matches))
        val grant = if (binding.authority == LOCAL_AUTHORITY) {
            // Records from the temporary-lease design are not silently promoted.
            val value = record.getJSONObject("localGrant")
            require(value.getInt("version") == 1)
            TrailerLocalGrant(value.getString("ownerFingerprint"), TrailerDeviceLock.valueOf(value.getString("deviceLock")))
                .also { require(it.matches(OfficialTrailerOwnerProof.fingerprint, currentDeviceLock())) }
        } else null
        Credential(revision, key, channels, grant)
    } catch (_: Exception) {
        null
    }

    private fun write(binding: Binding, credential: Credential?) {
        val slot = slot(binding)
        val file = file(slot)
        if (credential == null) {
            file.delete()
            check(!file.baseFile.exists())
            return
        }
        val json = JSONObject().put("revision", credential.revision).put("key", credential.key)
            .put("channels", JSONArray(credential.channels.toList()))
        if (binding.authority == LOCAL_AUTHORITY) {
            val grant = requireNotNull(credential.localGrant)
            require(grant.matches(OfficialTrailerOwnerProof.fingerprint, currentDeviceLock()))
            json.put("localGrant", JSONObject().put("version", 1)
                .put("ownerFingerprint", grant.ownerFingerprint).put("deviceLock", grant.deviceLock.name))
        } else require(credential.localGrant == null)
        val encrypted = cipher.seal(slot, json.toString()).toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
        check(file.readFully().contentEquals(encrypted))
    }
}

private const val LOCAL_AUTHORITY = "danplus:local-trailer-owner:v1"
