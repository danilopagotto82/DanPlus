package com.nuvio.tv.core.backup

import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.sync.ProfileSettingsSyncService
import com.nuvio.tv.core.sync.ProviderCredentialSyncService
import com.nuvio.tv.domain.model.ServerConfiguration
import io.github.jan.supabase.auth.Auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

internal class OnlineBackupDenied : IOException()
internal class OnlineBackupChanged : IOException()
internal class OnlineBackupDamaged : IOException()
internal class OnlineBackupMissing : IOException()

internal class OnlineBackupSession(val owner: String, val token: String)
internal data class OnlineBackupRevision(val revision: String, val savedAtMs: Long)
internal data class OnlineBackupMetadata(val current: OnlineBackupRevision, val previous: OnlineBackupRevision?)
internal data class OnlineBackupReceipt(val metadata: OnlineBackupMetadata, val emptyCredentials: Boolean)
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
    private val settingsSync: ProfileSettingsSyncService
) {
    internal val enabled: Boolean get() = BuildConfig.DANPLUS_ONLINE_BACKUP
    internal val account = authManager.authState
    private val operation = Mutex()
    private val http = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(25, TimeUnit.SECONDS).build()

    internal fun session(): OnlineBackupSession {
        val owner = authManager.currentUserId ?: throw OnlineBackupDenied()
        val session = auth.currentSessionOrNull() ?: throw OnlineBackupDenied()
        return OnlineBackupSession(owner.lowercase(), session.accessToken).also(::requireCurrent)
    }

    internal fun requireCurrent(session: OnlineBackupSession) {
        val active = auth.currentSessionOrNull()
        if (!enabled || server.isCustom || server.backendUrl.trimEnd('/') != "https://api.nuvio.tv" ||
            session.token.isBlank() || authManager.currentUserId?.lowercase() != session.owner ||
            active?.user?.id?.lowercase() != session.owner || active.accessToken != session.token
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
            val plain = manager.onlinePayload(session.owner, credentials, current)
            val envelope = PortableBackupEnvelope.sealOnline(plain, pin)
            val reopened = PortableBackupEnvelope.openOnline(envelope, pin)
            if (plain != reopened) throw OnlineBackupDamaged()
            val document = OnlineBackupDocument.decode(reopened, session.owner)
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
            val document = OnlineBackupDocument.decode(plain, session.owner)
            BackupRestoreChecks.validateOnline(document.entries)
            OnlineRestorePreview(selected, session.owner, document, manager.onlineRestoreProfileIds(session.owner))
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
                    manager.restoreOnline(session.owner, preview.document, selection, verify = {
                        val latest = metadata(session)
                        if (preview.revision != latest?.current && preview.revision != latest?.previous) throw OnlineBackupChanged()
                    }, current = { requireCurrent(session) })
                }
            }
        }
    }

    private suspend fun request(
        session: OnlineBackupSession,
        operation: String,
        configure: Request.Builder.() -> Unit = {}
    ): JSONObject? = withContext(Dispatchers.IO) {
        requireCurrent(session)
        val request = Request.Builder().url(ENDPOINT.newBuilder().addQueryParameter("op", operation).build())
            .header("Authorization", "Bearer ${session.token}").apply(configure).build()
        http.newCall(request).execute().use { response ->
            requireCurrent(session)
            when (response.code) {
                200 -> Unit
                401, 403 -> throw OnlineBackupDenied()
                404 -> throw OnlineBackupMissing()
                409 -> throw OnlineBackupChanged()
                413 -> throw OnlineBackupTooLarge()
                422 -> throw OnlineBackupDamaged()
                else -> throw IOException("online backup unavailable")
            }
            val source = response.body.source()
            val limit = if (operation == "current" || operation == "previous") {
                PortableBackupEnvelope.MAX_ONLINE_BYTES * 2L + 4096
            } else 4096L
            if (source.request(limit + 1)) throw OnlineBackupTooLarge()
            val root = JSONObject(source.readUtf8())
            requireCurrent(session)
            if (root.getString("owner") != session.owner) throw OnlineBackupDenied()
            if (root.isNull("backup")) null else root.getJSONObject("backup")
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
        val ENDPOINT = "https://thqbxidirbqvbtbfaudc.supabase.co/functions/v1/danplus-online-backup".toHttpUrl()
        val UUID = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    }
}
