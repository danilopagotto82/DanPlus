package com.nuvio.tv.core.backup

import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.sync.ProfileSettingsSyncService
import com.nuvio.tv.core.sync.ProviderCredentialSyncService
import com.nuvio.tv.domain.model.ServerConfiguration
import io.github.jan.supabase.auth.Auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import javax.inject.Inject
import javax.inject.Singleton

internal class OnlineBackupDenied : IOException()
internal class OnlineBackupChanged : IOException()
internal class OnlineBackupDamaged : IOException()
internal class OnlineBackupMissing : IOException()
internal class OnlineBackupQuotaUnavailable : IOException()

/** One exchange per individual request even if the HTTP stack proposes a follow-up. */
internal class IndividualBackupExchange {
    private val sent = AtomicBoolean()
    fun claim(): Boolean = sent.compareAndSet(false, true)
}

/** Keep cancellation tied to the real HTTP call, not only the waiting coroutine. */
internal suspend fun <T> Call.awaitIndividualBackup(read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!continuation.isActive) return
                    try {
                        val result = read(it)
                        if (continuation.isActive) continuation.resume(result)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }

// Keep quota refusal distinct from network errors. Never retry a rejected save implicitly.
internal fun checkIndividualBackupStatus(code: Int) {
    when (code) {
        200 -> Unit
        401, 403 -> throw OnlineBackupDenied()
        404 -> throw OnlineBackupMissing()
        409 -> throw OnlineBackupChanged()
        413 -> throw OnlineBackupTooLarge()
        422 -> throw OnlineBackupDamaged()
        507 -> throw OnlineBackupQuotaUnavailable()
        else -> throw IOException("online backup unavailable")
    }
}

internal fun readIndividualBackupResponse(root: JSONObject, operation: String): JSONObject? {
    if (!root.has("backup")) throw OnlineBackupDamaged()
    if (root.isNull("backup")) {
        if (operation != "meta") throw OnlineBackupDamaged()
        return null
    }
    return root.optJSONObject("backup") ?: throw OnlineBackupDamaged()
}

internal data class OnlineBackupUiIdentity(val owner: String?, val profile: String?, val slot: Int,
    val ready: Boolean, val revision: Long, val generation: Long)
internal class OnlineBackupSession(val scope: IndividualBackupScope, val token: String,
    val revision: Long, val generation: Long) {
    val owner get() = scope.owner
}
internal data class OnlineBackupRevision(val revision: String, val savedAtMs: Long)
internal data class OnlineBackupMetadata(val current: OnlineBackupRevision, val previous: OnlineBackupRevision?)
internal data class OnlineBackupReceipt(val metadata: OnlineBackupMetadata, val emptyCredentials: Boolean)
internal data class OnlineDeviceBackup(val identity: DeviceBackupIdentity, val metadata: OnlineBackupMetadata)
internal data class OnlineDevicePreview(val snapshot: DeviceBackupSnapshot, val revision: OnlineBackupRevision,
    val previous: Boolean, val destination: DeviceBackupIdentity, val profiles: Map<String,String>) {
    val matchingHardware get() = snapshot.identity.matchesHardware(destination)
    val sameInstallation get() = snapshot.identity.installation == destination.installation
}
internal class OnlineRestorePreview(
    val revision: OnlineBackupRevision,
    val owner: String,
    val document: BackupDocument,
    val availableProfiles: Set<String>
) {
    val profileNames = OnlineBackupDocument.profileNames(document)
    val keys = document.entries[BackupPart.SECRETS].orEmpty().flatMap(PortableKey::available).toSet()
    val hasExtras = document.entries[BackupPart.SECRETS].orEmpty().any {
        it.store == "addon_preferences" || it.store == "layout_settings"
    }
}

@Singleton
class OnlineBackupClient @Inject constructor(
    private val manager: BackupManager,
    private val authManager: AuthManager,
    private val auth: Auth,
    private val server: ServerConfiguration,
    private val providerSync: ProviderCredentialSyncService,
    private val settingsSync: ProfileSettingsSyncService,
    private val profiles: ProfileManager
) {
    internal val enabled: Boolean get() = BuildConfig.DANPLUS_ONLINE_BACKUP
    internal val deviceEnabled: Boolean get() = enabled && BuildConfig.DANPLUS_DEVICE_BACKUP
    internal val account = authManager.authState
    internal fun uiIdentity() = OnlineBackupUiIdentity(authManager.currentUserId?.lowercase(),
        profiles.activeProfile?.serverProfileId?.lowercase(), profiles.activeProfileId.value,
        profiles.activeProfileReady.value, profiles.profileSelectionRevision.value,
        profiles.profileHistoryGenerationChanges.value)
    internal val identityChanges = combine(account, combine(
        profiles.activeProfileId, profiles.activeProfileReady, profiles.profiles,
        profiles.profileSelectionRevision, profiles.profileHistoryGenerationChanges
    ) { _, _, _, _, _ -> Unit }) { _, _ -> uiIdentity() }.distinctUntilChanged()
    private val operation = Mutex()
    private val http = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(25, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val exchange = chain.request().tag(IndividualBackupExchange::class.java)
            if (exchange != null && !exchange.claim()) throw IOException("Repeated individual backup exchange")
            chain.proceed(chain.request())
        }.build()

    internal fun session(): OnlineBackupSession {
        val owner = authManager.currentUserId ?: throw OnlineBackupDenied()
        val session = auth.currentSessionOrNull() ?: throw OnlineBackupDenied()
        val profile = profiles.activeProfile ?: throw OnlineBackupDenied()
        val stable = profile.serverProfileId?.lowercase() ?: throw OnlineBackupDenied()
        val scope = IndividualBackupScope(owner.lowercase(), stable, profile.id, profile.name)
        return OnlineBackupSession(scope, session.accessToken, profiles.profileSelectionRevision.value,
            profiles.profileHistoryGenerationChanges.value).also(::requireCurrent)
    }

    internal fun requireCurrent(session: OnlineBackupSession) {
        val active = auth.currentSessionOrNull()
        if (!enabled || server.isCustom || server.backendUrl.trimEnd('/') != "https://api.nuvio.tv" ||
            session.token.isBlank() || authManager.currentUserId?.lowercase() != session.owner ||
            active?.user?.id?.lowercase() != session.owner || active.accessToken != session.token ||
            !profiles.activeProfileReady.value || profiles.activeProfileId.value != session.scope.slot ||
            profiles.activeProfile?.serverProfileId?.lowercase() != session.scope.profile ||
            profiles.profileSelectionRevision.value != session.revision ||
            profiles.profileHistoryGenerationChanges.value != session.generation
        ) throw OnlineBackupDenied()
    }

    internal suspend fun metadata(session: OnlineBackupSession): OnlineBackupMetadata? =
        request(session, "meta")?.let(::readMetadata)

    internal suspend fun save(
        session: OnlineBackupSession,
        expected: OnlineBackupRevision?,
        credentials: Boolean,
        pin: String
    ): OnlineBackupReceipt = operation.withLock {
        withContext(Dispatchers.IO) {
            val current = { requireCurrent(session) }
            val plain = manager.onlinePayload(session.scope, credentials, current)
            val envelope = PortableBackupEnvelope.sealOnline(plain, pin)
            val reopened = PortableBackupEnvelope.openOnline(envelope, pin)
            if (plain != reopened) throw OnlineBackupDamaged()
            val document = IndividualBackupDocument.decode(reopened, session.scope)
            BackupRestoreChecks.validateOnline(document.entries)
            val hash = digest(envelope)
            val saved = request(session, "save") {
                header("If-Match", expected?.revision ?: "none")
                header("X-Backup-SHA256", hash)
                post(envelope.toRequestBody("application/json".toMediaType()))
            } ?: throw OnlineBackupDamaged()
            val metadata = readMetadata(saved)
            if (saved.getString("sha256") != hash || metadata.previous != expected) throw OnlineBackupDamaged()
            OnlineBackupReceipt(metadata, credentials && document.entries[BackupPart.SECRETS].isNullOrEmpty())
        }
    }

    internal suspend fun preview(
        session: OnlineBackupSession,
        selected: OnlineBackupRevision,
        previous: Boolean,
        pin: String
    ): OnlineRestorePreview = operation.withLock {
        withContext(Dispatchers.IO) {
            val saved = request(session, if (previous) "previous" else "current") ?: throw OnlineBackupMissing()
            if (readRevision(saved) != selected) throw OnlineBackupChanged()
            val envelope = saved.getString("envelope")
            if (digest(envelope) != saved.getString("sha256")) throw OnlineBackupDamaged()
            val plain = PortableBackupEnvelope.openOnline(envelope, pin)
            val document = IndividualBackupDocument.decode(plain, session.scope)
            BackupRestoreChecks.validateOnline(document.entries)
            OnlineRestorePreview(selected, session.owner, document, manager.onlineRestoreProfileIds(session.scope) { requireCurrent(session) })
        }
    }

    internal suspend fun restore(
        session: OnlineBackupSession,
        preview: OnlineRestorePreview,
        selection: OnlineRestoreSelection
    ): Boolean = operation.withLock {
        withContext(Dispatchers.IO) {
            requireCurrent(session)
            if (preview.owner != session.owner) throw OnlineBackupDenied()
            settingsSync.withBackupRestore {
                providerSync.withBackupRestore {
                    manager.restoreOnline(session.scope, preview.document, selection, verify = {
                        val latest = metadata(session)
                        if (preview.revision != latest?.current && preview.revision != latest?.previous) throw OnlineBackupChanged()
                    }, current = { requireCurrent(session) })
                }
            }
        }
    }

    internal suspend fun deviceIdentity(): DeviceBackupIdentity = withContext(Dispatchers.IO) {
        manager.deviceBackupIdentity()
    }

    internal suspend fun deviceBackups(session: OnlineBackupSession): List<OnlineDeviceBackup> = operation.withLock {
        val array = deviceRequest(session, "list").getJSONArray("devices")
        if (array.length() > 16) throw OnlineBackupDamaged()
        (0 until array.length()).map { i ->
            val j = array.getJSONObject(i)
            OnlineDeviceBackup(readDeviceIdentity(j), readMetadata(j))
        }.also { rows -> if (rows.distinctBy { it.identity.installation }.size != rows.size) throw OnlineBackupDamaged() }
    }

    internal suspend fun saveDevice(session: OnlineBackupSession, name: String, expected: OnlineBackupRevision?, pin: String): OnlineBackupMetadata =
        operation.withLock {
            withContext(Dispatchers.IO) {
                requireCurrent(session)
                val identity = manager.deviceBackupIdentity(name)
                val plain = manager.deviceBackupPayload(session.owner, identity) { requireCurrent(session) }
                val envelope = PortableBackupEnvelope.sealOnline(plain,pin)
                val reopened = PortableBackupEnvelope.openOnline(envelope,pin)
                if (reopened != plain) throw OnlineBackupDamaged()
                DeviceBackupDocument.decode(reopened,session.owner,identity.installation)
                val hash = digest(envelope)
                val response = deviceRequest(session,"save",identity.installation) {
                    header("If-Match",expected?.revision ?: "none")
                    header("X-Backup-SHA256",hash)
                    header("X-Device-Name",deviceHeader(identity.name))
                    header("X-Device-Manufacturer",deviceHeader(identity.device.manufacturer))
                    header("X-Device-Model",deviceHeader(identity.device.model))
                    header("X-Device-Sdk",identity.device.sdk.toString())
                    post(envelope.toRequestBody("application/json".toMediaType()))
                }.getJSONObject("backup")
                val result = readMetadata(response)
                if (response.getString("installation") != identity.installation ||
                    response.getString("sha256") != hash || result.previous != expected) throw OnlineBackupDamaged()
                result
            }
        }

    internal suspend fun previewDevice(session: OnlineBackupSession, device: OnlineDeviceBackup,
        previous: Boolean, pin: String): OnlineDevicePreview = operation.withLock {
        withContext(Dispatchers.IO) {
            val selected = if (previous) device.metadata.previous ?: throw OnlineBackupMissing() else device.metadata.current
            val response = deviceRequest(session,if(previous) "previous" else "current",device.identity.installation)
                .getJSONObject("backup")
            if (response.getString("installation") != device.identity.installation || readRevision(response) != selected)
                throw OnlineBackupChanged()
            val envelope = response.getString("envelope")
            if (digest(envelope) != response.getString("sha256")) throw OnlineBackupDamaged()
            val snapshot = DeviceBackupDocument.decode(PortableBackupEnvelope.openOnline(envelope,pin),
                session.owner,device.identity.installation)
            val profiles = manager.deviceProfileNames(session.owner).filterKeys { it in snapshot.profiles.values }
            OnlineDevicePreview(snapshot,selected,previous,manager.deviceBackupIdentity(),profiles)
        }
    }

    internal suspend fun restoreDevice(session: OnlineBackupSession, preview: OnlineDevicePreview, selected: Set<String>): Boolean =
        operation.withLock {
            withContext(Dispatchers.IO) {
                requireCurrent(session)
                if (!preview.matchingHardware || preview.snapshot.owner != session.owner) throw OnlineBackupDenied()
                settingsSync.withBackupRestore {
                    providerSync.withBackupRestore {
                        manager.restoreDeviceBackup(session.owner,preview.snapshot,selected,verify = {
                            val meta = deviceRequest(session,"meta",preview.snapshot.identity.installation)
                            val json = meta.optJSONObject("backup") ?: throw OnlineBackupMissing()
                            val revisions = readMetadata(json)
                            if (json.getString("installation") != preview.snapshot.identity.installation ||
                                preview.revision != (if (preview.previous) revisions.previous else revisions.current))
                                throw OnlineBackupChanged()
                        },current = { requireCurrent(session) })
                    }
                }
            }
        }

    private fun readDeviceIdentity(j: JSONObject) = DeviceBackupIdentity(
        j.getString("installation"),j.getString("name"),
        BackupDevice(j.getString("manufacturer"),j.getString("model"),j.getInt("sdk")))

    private fun deviceHeader(value: String) =
        java.net.URLEncoder.encode(value,"UTF-8").replace("+","%20")

    private suspend fun deviceRequest(session: OnlineBackupSession, operation: String, installation: String? = null,
        configure: Request.Builder.() -> Unit = {}): JSONObject = withContext(Dispatchers.IO) {
        requireCurrent(session)
        if (!deviceEnabled) throw OnlineBackupDenied()
        val url = DEVICE_ENDPOINT.newBuilder().addQueryParameter("op",operation)
        installation?.let { url.addQueryParameter("installation",it) }
        val request = Request.Builder().url(url.build()).header("Authorization","Bearer ${session.token}")
            .apply(configure).build()
        http.newCall(request).execute().use { response ->
            requireCurrent(session)
            when(response.code) {
                200 -> Unit
                401,403 -> throw OnlineBackupDenied()
                404 -> throw OnlineBackupMissing()
                409 -> throw OnlineBackupChanged()
                413 -> throw OnlineBackupTooLarge()
                422 -> throw OnlineBackupDamaged()
                else -> throw IOException("device backup unavailable")
            }
            val source = response.body.source()
            val limit = if (operation == "current" || operation == "previous")
                PortableBackupEnvelope.MAX_ONLINE_BYTES * 2L + 4096 else 64L * 1024
            if (source.request(limit + 1)) throw OnlineBackupTooLarge()
            val root = JSONObject(source.readUtf8())
            requireCurrent(session)
            if (root.getString("owner") != session.owner) throw OnlineBackupDenied()
            root
        }
    }

    private suspend fun request(
        session: OnlineBackupSession,
        operation: String,
        configure: Request.Builder.() -> Unit = {}
    ): JSONObject? = withContext(Dispatchers.IO) {
        requireCurrent(session)
        currentCoroutineContext().ensureActive()
        val request = Request.Builder().url(ENDPOINT.newBuilder().addQueryParameter("op", operation).build())
            .header("Authorization", "Bearer ${session.token}")
            .header("X-Backup-Profile", session.scope.profile).apply(configure)
            .tag(IndividualBackupExchange::class.java, IndividualBackupExchange()).build()
        http.newCall(request).awaitIndividualBackup { response ->
            requireCurrent(session)
            checkIndividualBackupStatus(response.code)
            val source = response.body.source()
            val limit = if (operation == "current" || operation == "previous") {
                PortableBackupEnvelope.MAX_ONLINE_BYTES * 2L + 4096
            } else 4096L
            if (source.request(limit + 1)) throw OnlineBackupTooLarge()
            val root = JSONObject(source.readUtf8())
            requireCurrent(session)
            if (root.getString("owner") != session.owner ||
                root.getString("profile") != session.scope.profile) throw OnlineBackupDenied()
            readIndividualBackupResponse(root, operation)
        }
    }

    private fun readMetadata(json: JSONObject): OnlineBackupMetadata {
        val current = readRevision(json)
        val previous = if (json.isNull("previousRevision") && json.isNull("previousSavedAt")) null
        else revision(json.getString("previousRevision"), json.getString("previousSavedAt"))
        return OnlineBackupMetadata(current, previous)
    }

    private fun readRevision(json: JSONObject) = revision(json.getString("revision"), json.getString("savedAt"))

    private fun revision(revision: String, date: String): OnlineBackupRevision {
        if (!UUID.matches(revision)) throw OnlineBackupDamaged()
        return OnlineBackupRevision(revision, OffsetDateTime.parse(date).toInstant().toEpochMilli())
    }

    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private companion object {
        val ENDPOINT = "https://thqbxidirbqvbtbfaudc.supabase.co/functions/v1/danplus-individual-backup".toHttpUrl()
        val DEVICE_ENDPOINT = "https://thqbxidirbqvbtbfaudc.supabase.co/functions/v1/danplus-device-backup".toHttpUrl()
        val UUID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    }
}
