package com.nuvio.tv.core.ordemcerta

import android.content.Context
import android.net.Uri
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import android.os.SystemClock
import android.util.AtomicFile
import com.nuvio.tv.core.network.PrivateAdapterHttp
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Request

/** Binding from the existing editorial approval, reviewed with the exact public manifest bytes. */
internal class OcCompactPublication(
    val manifest: HttpUrl,
    val approvedManifestDigests: Set<String>,
    val validUntilUnixMs: Long,
    val offlineMs: Long
) {
    fun valid(now: Long): Boolean = manifest.isHttps && manifest.port == 443 &&
        manifest.username.isEmpty() && manifest.password.isEmpty() && manifest.query == null && manifest.fragment == null &&
        manifest.encodedPath.matches(Regex("/[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*\\.json")) &&
        manifest.pathSegments.none { it.lowercase() in setOf("admin", "family", "private", "cdn-cgi") } &&
        approvedManifestDigests.size in 1..8 &&
        approvedManifestDigests.all(ocCompactDigestPattern::matches) &&
        OcCompactFixture.MANIFEST !in approvedManifestDigests && now in 1L until validUntilUnixMs &&
        offlineMs in 1..86_400_000L

    fun snapshotUrl(header: OcCompactManifest): HttpUrl? =
        manifest.newBuilder().removePathSegment(manifest.pathSize - 1)
            .addPathSegment(header.snapshotFile).build().takeIf { !header.fixture && !header.privateLocal && it != manifest }
}

private val approvedPublication: OcCompactPublication? = null
// Only exact bytes approved for this personal/family installation. No catalogue embedded.
private val approvedPrivateManifests = setOf(
    "2e7d541c2a4546ea4f76018ce073ad03ba52c054924419a2fa52349aa0925157",
    "d00d8ab9728e9bdf692e45074c3ec15335662564443719c6cac527353a3abb32",
    "4d7c1b6e3be094c47fba79f3005583b44cac41a55c8494b1e4b03c0861581213"
)
private data class OcReadPrivateArchive(val manifest: ByteArray, val snapshot: ByteArray, val editorial: OcCompactEditorial)
internal fun readOcPrivateArchive(stream: InputStream, approved: Set<String>): Pair<ByteArray, ByteArray> =
    decodeOcPrivateArchive(stream, approved).let { it.manifest to it.snapshot }

private fun decodeOcPrivateArchive(stream: InputStream, approved: Set<String>): OcReadPrivateArchive {
    ZipInputStream(stream).use { zip ->
        fun entry(expected: String, limit: Int): ByteArray {
            val item = requireNotNull(zip.nextEntry)
            require(!item.isDirectory && item.name == expected)
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) break
                require(bytes.size() <= limit - n)
                bytes.write(buffer, 0, n)
            }
            zip.closeEntry()
            return bytes.toByteArray()
        }
        val manifest = entry("MANIFESTO.json", OC_COMPACT_MANIFEST_LIMIT)
        val header = OcCompactManifest.read(manifest, approved, privateLocal = true)
        require(header.snapshotFile == "SNAPSHOT.json")
        val snapshot = entry("SNAPSHOT.json", header.byteLength)
        require(zip.nextEntry == null)
        return OcReadPrivateArchive(manifest, snapshot, OcCompactEditorial.read(header, snapshot))
    }
}
private val withdrawalStatuses = setOf(401, 403, 404, 410)

@Singleton
internal class OcCompactAccess(
    private val context: Context,
    private val versioned: OcVersionedTransport?,
    private val bridge: ((OcCompactOAuthGrant, String) -> OcEditionBridgeFactory.Bound)? = null
) {
    @Inject constructor(@ApplicationContext context: Context) : this(context, null)

    internal class Edition(val editorial: OcCompactEditorial, val manifestDigest: String, val expiresAtElapsedMs: Long,
        val privateLocal: Boolean = false, internal val remote: OcCompactOAuthGrant? = null,
        internal val authenticated: OcAuthenticatedEditionPayload.Staged? = null)
    private class Cache(val checkedAt: Long, val manifest: ByteArray, val snapshot: ByteArray)

    private class RemoteBinding(val grant: OcCompactOAuthGrant, val scope: String,
        val configuration: OcEditionEnrollment? = null) {
        var bridgeBound: OcEditionBridgeFactory.Bound? = null
    }
    private val mode = context.getSharedPreferences("oc-family-mode-v1", Context.MODE_PRIVATE)
    @Volatile private var remoteBinding: RemoteBinding? = null
    private val remoteTransport = OcRemoteCompactTransport(context.noBackupFilesDir)
    private var lastRemoteAttempt: Pair<RemoteBinding, Long>? = null
    private val remoteSelected = MutableStateFlow(mode.getBoolean("selected", false))
    val remoteMode = remoteSelected.asStateFlow()

    // Selecting remote is explicit and survives restart: no silent fallback to the imported ZIP.
    fun selectRemote(): Boolean {
        if (!OcCompactRemoteBinding.homologated || !mode.edit().putBoolean("selected", true).commit()) return false
        remoteSelected.value = true
        active.value = null
        return true
    }

    @Synchronized fun attachRemote(grant: OcCompactOAuthGrant, scope: String) {
        if (!OcCompactRemoteBinding.homologated || !remoteSelected.value || !grant.current()) return
        check(!mode.getBoolean("versioned", false) && OcEditionEnrollment.configured(context) == null)
        remoteBinding = RemoteBinding(grant, scope)
        active.value = null
    }

    suspend fun connectRemote(grant: OcCompactOAuthGrant, scope: String, explicit: Boolean) =
        withContext(Dispatchers.IO) {
            enrollmentMutex.withLock {
                check(OcCompactRemoteBinding.homologated && remoteSelected.value && grant.current())
                val config = OcEditionEnrollment.configured(context)
                if (config == null) {
                    attachRemote(grant, scope)
                    return@withLock
                }
                check(mode.edit().putBoolean("versioned", true).commit())
                check(grant.ensureFresh())
                val bound = config.bind(context, grant, scope, explicit)
                currentCoroutineContext().ensureActive()
                synchronized(this@OcCompactAccess) {
                    check(grant.current() && remoteSelected.value && OcEditionEnrollment.configured(context) == config)
                    remoteBinding = RemoteBinding(grant, scope, config).also { it.bridgeBound = bound }
                    active.value = null
                }
            }
        }

    @Synchronized fun expireRemote(target: Edition) {
        if (active.value === target && target.remote != null && !isCurrent(target)) active.value = null
    }

    fun automatic(grant: OcCompactOAuthGrant): Boolean =
        remoteBinding?.let { it.grant === grant && it.configuration != null } == true

    @Synchronized fun detachRemote() {
        remoteBinding?.grant?.revoke()
        remoteBinding = null
        if (remoteSelected.value) active.value = null
    }

    private val active = MutableStateFlow<Edition?>(null)
    val edition = active.asStateFlow()
    private val mutex = Mutex()
    private val enrollmentMutex = Mutex()
    private var lastAttempt: Long? = null
    private var withdrawn = false
    private var privateWithdrawn = false
    private fun file() = AtomicFile(File(context.noBackupFilesDir, "oc-compact-edition-v1"))
    private fun privateFile() = AtomicFile(File(context.noBackupFilesDir, "oc-compact-private-v1"))

    private fun privateEdition(cache: Cache): Edition? = decode {
        val header = OcCompactManifest.read(cache.manifest, approvedPrivateManifests, privateLocal = true)
        Edition(OcCompactEditorial.read(header, cache.snapshot), ocCompactHash(cache.manifest), Long.MAX_VALUE, true)
    }

    suspend fun importPrivate(uri: Uri, authorized: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!ORDEM_CERTA_NATIVE_HOMOLOGATED || remoteSelected.value || !authorized()) return@withContext false
        mutex.withLock {
            val archive = decode { context.contentResolver.openInputStream(uri)?.use { decodeOcPrivateArchive(it, approvedPrivateManifests) } }
                ?: return@withLock false
            val cache = Cache(System.currentTimeMillis(), archive.manifest, archive.snapshot)
            val accepted = Edition(archive.editorial, ocCompactHash(archive.manifest), Long.MAX_VALUE, true)
            currentCoroutineContext().ensureActive()
            if (remoteSelected.value || !authorized() || !write(privateFile(), cache, privateLocal = true)) return@withLock false
            if (remoteSelected.value || !authorized()) return@withLock false
            privateWithdrawn = false
            active.value = accepted
            true
        }
    }

    suspend fun removePrivate(authorized: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (remoteSelected.value || !authorized()) return@withLock false
            val file = privateFile()
            // Keep a durable tombstone. A failed write is reported and fails closed in this process.
            privateWithdrawn = true
            active.value = active.value?.takeUnless { it.privateLocal }
            decode {
                val stream = file.startWrite()
                try { stream.write(0); file.finishWrite(stream) }
                catch (failure: Exception) { file.failWrite(stream); throw failure }
                file.openRead().use { it.read() == 0 && it.read() == -1 }
            } ?: false
        }
    }

    fun isCurrent(target: Edition): Boolean =
        active.value === target && SystemClock.elapsedRealtime() < target.expiresAtElapsedMs &&
            (if (target.remote != null) remoteSelected.value &&
                remoteBinding?.grant === target.remote && target.remote.current() && SystemClock.elapsedRealtime() < target.remote.expiresAt() &&
                (if (versioned == null && bridge == null && remoteBinding?.configuration == null)
                    target.authenticated == null && target.manifestDigest == OcCompactRemoteBinding.manifestHash
                else target.authenticated?.let {
                    it.editorial === target.editorial && it.floor.status == OcVersionedEditionPolicy.Status.RELEASE &&
                        it.manifestDigest == target.manifestDigest && active.value === target
                } == true)
            else !remoteSelected.value && if (target.privateLocal) target.manifestDigest in approvedPrivateManifests
            else approvedPublication?.valid(System.currentTimeMillis()) == true)

    suspend fun refresh() {
        if (!ORDEM_CERTA_NATIVE_HOMOLOGATED) return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (remoteSelected.value) {
                    val b = remoteBinding
                    if (!OcCompactRemoteBinding.homologated || b == null || !b.grant.current()) {
                        active.value = null
                        return@withLock
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (lastRemoteAttempt?.let { it.first === b && now - it.second in 0 until 5_000L } == true) return@withLock
                    lastRemoteAttempt = b to now
                    if (b.configuration != null) {
                        if (OcEditionEnrollment.configured(context) != b.configuration) {
                            synchronized(this@OcCompactAccess) { if (remoteBinding === b) detachRemote() }
                            return@withLock
                        }
                        val bound = checkNotNull(b.bridgeBound)
                        refreshVersioned(bound.transport, b, bound.scope)
                        return@withLock
                    }
                    if (bridge != null) {
                        val bound = try {
                            b.bridgeBound ?: bridge.invoke(b.grant, b.scope).also { b.bridgeBound = it }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            if (remoteBinding === b) active.value = null
                            return@withLock
                        }
                        refreshVersioned(bound.transport, b, bound.scope)
                        return@withLock
                    }
                    if (versioned != null) {
                        refreshVersioned(versioned, b)
                        return@withLock
                    }
                    when (val result = remoteTransport.refresh(b.grant, b.scope)) {
                        is OcRemoteCompactTransport.Result.Ready -> if (remoteBinding === b && b.grant.current()) {
                            val e = result.edition
                            active.value = Edition(e.editorial, e.digest, e.expiresAt, remote = b.grant)
                        }
                        OcRemoteCompactTransport.Result.Withdrawn -> if (remoteBinding === b) detachRemote()
                        OcRemoteCompactTransport.Result.Unavailable -> if (remoteBinding === b &&
                            active.value?.let(::isCurrent) != true) active.value = null
                    }
                    return@withLock
                }
                val cachedPrivate = if (privateWithdrawn) null else read(privateFile(), privateLocal = true)
                val local = cachedPrivate?.let { cache ->
                    val existing = active.value?.takeIf { it.privateLocal }
                    val header = decode { OcCompactManifest.read(cache.manifest, approvedPrivateManifests, privateLocal = true) }
                    if (existing != null && header != null && existing.manifestDigest == ocCompactHash(cache.manifest) &&
                        cache.snapshot.size == header.byteLength && ocCompactHash(cache.snapshot) == header.version) existing
                    else privateEdition(cache)
                }
                if (remoteSelected.value) return@withLock
                if (local != null) {
                    if (active.value?.let { it.privateLocal && it.manifestDigest == local.manifestDigest } != true) active.value = local
                    return@withLock
                }
                if (active.value?.privateLocal == true) active.value = null
                val publication = approvedPublication ?: return@withLock
                val now = System.currentTimeMillis()
                if (!publication.valid(now)) {
                    active.value = null
                    return@withLock
                }
                val elapsed = SystemClock.elapsedRealtime()
                if (lastAttempt?.let { elapsed - it in 0 until 300_000L } == true) return@withLock
                val file = file()
                val cached = if (withdrawn) null else read(file)
                if (active.value?.let(::isCurrent) != true) active.value = cached?.let { validated(publication, it) }
                val manifest = download(publication.manifest, OC_COMPACT_MANIFEST_LIMIT)
                lastAttempt = elapsed
                if (manifest?.let { it.code in withdrawalStatuses } == true) {
                    withdraw(file)
                    return@withLock
                }
                val raw = manifest?.body ?: return@withLock
                val header = decode { OcCompactManifest.read(raw, publication.approvedManifestDigests) } ?: return@withLock
                val previous = cached?.snapshot?.takeIf {
                    it.size == header.byteLength && ocCompactHash(it) == header.version
                }
                val downloaded = if (previous == null) publication.snapshotUrl(header)?.let {
                    download(it, header.byteLength)
                } else null
                if (downloaded?.let { it.code in withdrawalStatuses && it.code != 404 } == true) {
                    withdraw(file)
                    return@withLock
                }
                val snapshot = previous ?: downloaded?.body ?: return@withLock
                val update = Cache(System.currentTimeMillis(), raw, snapshot)
                val accepted = validated(publication, update) ?: return@withLock
                currentCoroutineContext().ensureActive()
                if (!remoteSelected.value && write(file, update)) {
                    withdrawn = false
                    active.value = accepted
                }
            }
        }
    }

    private suspend fun refreshVersioned(transport: OcVersionedTransport, binding: RemoteBinding, scope: String = binding.scope) {
        val grant = binding.grant
        fun bound() = remoteSelected.value && remoteBinding === binding
        val job = currentCoroutineContext()
        val result = try {
            transport.refresh(grant, scope, ::bound) {
                synchronized(this) { if (bound()) active.value = null }
            }
        } catch (cancelled: CancellationException) {
            synchronized(this) { if (bound()) active.value = null }
            throw cancelled
        }
        synchronized(this) {
            if (!bound()) return
            when (result) {
                OcVersionedTransport.Result.Withdrawn -> detachRemote()
                OcVersionedTransport.Result.Removed -> active.value = null
                OcVersionedTransport.Result.Unavailable ->
                    if (active.value?.let(::isCurrent) != true) active.value = null
                is OcVersionedTransport.Result.Ready -> {
                    job.ensureActive()
                    val staged = result.staged
                    val until = minOf(result.until, grant.expiresAt())
                    active.value = if (grant.current() && SystemClock.elapsedRealtime() < until)
                        Edition(staged.editorial, staged.manifestDigest, until,
                            remote = grant, authenticated = staged)
                    else null
                }
            }
        }
    }

    private suspend fun download(url: HttpUrl, limit: Int) =
        PrivateAdapterHttp.exchangeBytes(PrivateAdapterHttp.call(Request.Builder().url(url)
            .header("Accept", "application/json").build()), limit)

    private fun validated(publication: OcCompactPublication, cache: Cache): Edition? = decode {
        val now = System.currentTimeMillis()
        require(publication.valid(now) && cache.checkedAt in 1..now)
        val age = now - cache.checkedAt
        val remaining = minOf(publication.offlineMs - age, publication.validUntilUnixMs - now)
        require(remaining > 0)
        val header = OcCompactManifest.read(cache.manifest, publication.approvedManifestDigests)
        val digest = ocCompactHash(cache.manifest)
        val existing = active.value?.takeIf { it.manifestDigest == digest &&
            cache.snapshot.size == header.byteLength && ocCompactHash(cache.snapshot) == header.version }
        Edition(existing?.editorial ?: OcCompactEditorial.read(header, cache.snapshot), digest,
            SystemClock.elapsedRealtime() + remaining)
    }

    private fun withdraw(file: AtomicFile) {
        withdrawn = true
        active.value = null
        // A zero-length logical record remains withdrawn even if deletion cannot remove all copies.
        val stream = decode { file.startWrite() }
        if (stream == null) file.delete() else {
            file.finishWrite(stream)
            file.delete()
        }
    }

    private fun read(file: AtomicFile, privateLocal: Boolean = false): Cache? = decode {
        DataInputStream(file.openRead()).use { input ->
            val at = input.readLong()
            fun readBytes(limit: Int): ByteArray {
                val size = input.readInt()
                require(size in 1..limit)
                return ByteArray(size).also(input::readFully)
            }
            val manifest = readBytes(OC_COMPACT_MANIFEST_LIMIT)
            val snapshot = readBytes(if (privateLocal) OC_COMPACT_PRIVATE_SNAPSHOT_LIMIT else OC_COMPACT_SNAPSHOT_LIMIT)
            require(input.read() == -1)
            Cache(at, manifest, snapshot)
        }
    }

    private fun write(file: AtomicFile, cache: Cache, privateLocal: Boolean = false): Boolean = decode {
        val stream = file.startWrite()
        try {
            val data = DataOutputStream(stream)
            data.writeLong(cache.checkedAt)
            data.writeInt(cache.manifest.size)
            data.write(cache.manifest)
            data.writeInt(cache.snapshot.size)
            data.write(cache.snapshot)
            data.flush()
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
        read(file, privateLocal)?.let {
            it.checkedAt == cache.checkedAt && it.manifest.contentEquals(cache.manifest) &&
                it.snapshot.contentEquals(cache.snapshot)
        } == true
    } ?: false

    private inline fun <T> decode(block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
