package com.nuvio.tv.core.ordemcerta

import android.os.SystemClock
import java.io.IOException
import java.security.PublicKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.nuvio.tv.core.ordemcerta.OcVersionedEditionPolicy as P
import com.nuvio.tv.core.ordemcerta.OcEditionStore.State
import com.nuvio.tv.core.ordemcerta.OcEditionStore.Payload

internal interface OcEditionGrant {
    fun current(): Boolean
    fun expiresAt(): Long
    suspend fun ensureFresh(): Boolean
}

/**
 * An exchange is bound to one grant, stable family/profile scope and owner generation.
 * Implementation must authorize each individual request, enforce approved HTTPS origin,
 * routes, no redirects, bounded bodies and unique metadata. Server time and authorization
 * must come from this fresh authenticated exchange. No cached or conditional head.
 */
internal interface OcEditionExchange {
    class Envelope(val canonical: ByteArray, val signature: ByteArray,
        val serverNow: Long, val authorizedUntil: Long)
    class Part(val bytes: ByteArray?, val manifest: String, val snapshot: String,
        val etag: String, val authorizedUntil: Long)
    class Reply<T>(val code: Int, val value: T? = null)
    suspend fun head(): Reply<Envelope>
    suspend fun manifest(head: P.Head, conditionalDigest: String?): Reply<Part>
    suspend fun snapshot(head: P.Head): Reply<Part>
}

internal interface OcEditionExchangeFactory {
    fun bind(grant: OcCompactOAuthGrant, scope: String, channel: String): OcEditionExchange
}

internal class OcVersionedTransport(
    private val store: OcEditionStore,
    private val channel: String,
    private val pinned: PublicKey,
    private val factory: OcEditionExchangeFactory,
    private val elapsed: () -> Long = { SystemClock.elapsedRealtime() }
) {
    sealed class Result {
        class Ready(val staged: OcAuthenticatedEditionPayload.Staged, val until: Long) : Result()
        object Withdrawn : Result()
        object Removed : Result()
        object Unavailable : Result()
    }

    // One app process owns the no-backup directory, including across binding changes.
    private companion object { val mutex = Mutex() }
    private var clockBase: Pair<Long, Long>? = null

    suspend fun refresh(grant: OcCompactOAuthGrant, scope: String, bound: () -> Boolean,
        hide: () -> Unit): Result {
        val live = object : OcEditionGrant {
            override fun current() = bound() && grant.current()
            override fun expiresAt() = grant.expiresAt()
            override suspend fun ensureFresh() = grant.ensureFresh()
        }
        val exchange = try {
            factory.bind(grant, scope, channel)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return Result.Withdrawn
        }
        return refresh(live, scope, exchange, hide)
    }

    private class Denied : Exception()
    private class Removed : Exception()
    private class Conflict : Exception()
    private class Unavailable : Exception()

    private suspend fun <T> request(call: suspend () -> T): T = try {
        call()
    } catch (_: IOException) {
        // An interrupted exchange may be coroutine cancellation.
        currentCoroutineContext().ensureActive()
        throw Unavailable()
    }

    suspend fun refresh(grant: OcEditionGrant, scope: String, exchange: OcEditionExchange,
        hide: () -> Unit = {}): Result =
        mutex.withLock {
            val context = currentCoroutineContext()
            fun live() {
                context.ensureActive()
                if (!grant.current() || elapsed() >= grant.expiresAt()) throw Denied()
            }
            lateinit var session: OcEditionStore.Session
            suspend fun <T> accept(reply: OcEditionExchange.Reply<T>, conditional: Boolean = false): T {
                if (OcRemoteCompactPolicy.withdraw(reply.code)) {
                    hide()
                    // No write under a denied authorization. A signed withdrawal
                    // is persisted only through the approved head below.
                    if (reply.code == 410) throw Removed()
                    throw Denied()
                }
                live()
                if (reply.code == 409) throw Conflict()
                if (reply.code != 200 && !(conditional && reply.code == 304)) throw Unavailable()
                return reply.value ?: throw Unavailable()
            }

            try {
                context.ensureActive()
                if (!grant.current() || !request { grant.ensureFresh() }) throw Denied()
                live()
                for (attempt in 0..1) try {
                    live()
                    session = store.openSession(scope, channel)
                    live()
                    val start = elapsed()
                    val envelope = accept(request { exchange.head() })
                    if (envelope.canonical.size !in 1..512 || envelope.signature.size !in 8..80)
                        throw Unavailable()
                    val canonical = envelope.canonical.copyOf()
                    val signature = envelope.signature.copyOf()
                    val h = P.parseCanonical(canonical) ?: throw Unavailable()
                    val server = envelope.serverNow
                    if (server !in 1..Long.MAX_VALUE - P.MAX_LEASE_MS || start !in 0..Long.MAX_VALUE - P.MAX_LEASE_MS)
                        throw Unavailable()
                    // Never move the authorization clock backwards, even on a retry.
                    val base = clockBase?.let { (epoch, tick) ->
                        if (start < tick || start - tick > Long.MAX_VALUE - epoch) throw Denied()
                        maxOf(server, epoch + (start - tick))
                    } ?: server
                    clockBase = base to start
                    val previous = session.state
                    val seen = previous?.seen?.let(P::floor)
                    val installed = previous?.installed?.head?.let(P::floor)
                    val decision = P.evaluate(true, grant.current(), pinned, h, signature, channel,
                        base, OC_COMPACT_MANIFEST_LIMIT, OC_COMPACT_PRIVATE_SNAPSHOT_LIMIT, seen, installed)
                    if (decision !in setOf(P.Decision.STAGE, P.Decision.RENEW, P.Decision.WITHDRAW))
                        throw Unavailable()
                    if (h.issued > server) throw Unavailable()
                    val old = previous?.seen
                    if (old != null && old.seq == h.seq && (h.issued < old.issued || h.expires < old.expires))
                        throw Unavailable()
                    var until = minOf(grant.expiresAt(), start + (h.expires - base))
                    fun narrow(authorizedUntil: Long) {
                        if (authorizedUntil <= base) throw Denied()
                        until = minOf(until, OcRemoteCompactPolicy.deadline(
                            authorizedUntil, base, start, grant.expiresAt()))
                    }
                    fun valid() {
                        live()
                        val tick = elapsed()
                        if (tick < start || tick >= until) throw Unavailable()
                    }
                    if (decision == P.Decision.WITHDRAW) hide()
                    narrow(envelope.authorizedUntil)
                    valid()
                    if (decision == P.Decision.WITHDRAW) {
                        session.save(State(h, null), ::valid)
                        throw Removed()
                    }
                    // Persist a higher floor before staging. A renewal of the
                    // same identity needs only the final atomic slot switch.
                    if (seen != P.floor(h)) session.save(State(h, previous?.installed), ::valid)
                    valid()
                    val cached = previous?.installed?.takeIf { decision == P.Decision.RENEW && attempt == 0 }
                    fun verify(part: OcEditionExchange.Part, manifest: Boolean) {
                        if (!OcRemoteCompactPolicy.match(h.manifest, h.snapshot, part.manifest,
                                part.snapshot, part.etag, manifest)) throw Unavailable()
                        narrow(part.authorizedUntil)
                        valid()
                    }
                    valid()
                    val response = request { exchange.manifest(h, cached?.head?.manifest) }
                    val part = accept(response, cached != null)
                    verify(part, true)
                    val manifest = if (response.code == 304) {
                        if (part.bytes != null) throw Unavailable()
                        cached?.manifest ?: throw Unavailable()
                    } else part.bytes?.takeIf { it.size == h.manifestBytes }?.copyOf() ?: throw Unavailable()
                    if (P.digest(manifest) != h.manifest) throw Unavailable()
                    val snapshot = cached?.snapshot ?: run {
                        valid()
                        val body = accept(request { exchange.snapshot(h) })
                        verify(body, false)
                        body.bytes?.takeIf { it.size == h.snapshotBytes }?.copyOf() ?: throw Unavailable()
                    }
                    valid()
                    val staged = OcAuthenticatedEditionPayload.stage(true, grant.current(), pinned,
                        canonical, signature, channel, base + (elapsed() - start), P.floor(h), installed,
                        manifest, snapshot) ?: throw Unavailable()
                    valid()
                    if (cached == null || cached.head != h)
                        session.save(State(h, Payload(h, manifest, snapshot)), ::valid)
                    valid()
                    return@withLock Result.Ready(staged, minOf(until, grant.expiresAt()))
                } catch (_: OcAnchorConflict) {
                    // A new CAS can only follow a fresh authoritative read.
                    if (attempt != 0) break
                } catch (_: Conflict) {
                    if (!OcRemoteCompactPolicy.retryManifest(409, attempt != 0)) break
                }
                Result.Unavailable
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Denied) {
                Result.Withdrawn
            } catch (_: Removed) {
                Result.Removed
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                if (grant.current() && elapsed() < grant.expiresAt()) Result.Unavailable else Result.Withdrawn
            } catch (_: Unavailable) {
                context.ensureActive()
                if (grant.current() && elapsed() < grant.expiresAt()) Result.Unavailable else Result.Withdrawn
            } catch (_: Exception) {
                // Includes invalid, missing or unverifiable committed storage.
                Result.Withdrawn
            }
        }
}
