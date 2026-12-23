package com.nuvio.tv.core.player

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

internal const val CINEMA_NEXUS_V2_HOMOLOGATED = false

internal enum class NexusCinemaOperation(val pathname: String, val action: String) {
    QUEUE("/g2/cinema/v2/queue", "cinema-v2"),
    RESOLVE("/g2/cinema/v2/resolve", "cinema-v2-resolve")
}

internal enum class NexusCinemaProfile(val wireId: String) {
    REMUX("remux"), FIRE_4K("fire4k"), FHD("fhd"), DUBBED("dublado"),
    ANIME("bf9a3723-00f5-4b60-b151-ddb3da151627"),
    KIDS("99033bac-696a-4a11-9371-6f032a91bbbd"),
    AIO_INSTANT("74493bca-60a0-4c3d-a956-d3e14b24463f")
}

internal enum class NexusCinemaLanguage(val wireValue: String) {
    DUBBED("dubbed"), SUBTITLED("subtitled"), ASK("ask")
}

internal sealed interface NexusCinemaMedia {
    val type: String

    data object Movie : NexusCinemaMedia { override val type = "movie" }
    data class Series(val season: Int, val episode: Int) : NexusCinemaMedia {
        override val type = "series"

        init {
            require(season >= 0 && episode >= 1)
        }
    }
}

internal data class NexusG2Identity(
    val authorityId: String,
    val realm: String,
    val deviceId: String,
    val instance: String,
    val fingerprint: String,
    val keyVersion: Long
) {
    init {
        val id = Regex("[A-Za-z0-9_-]{1,64}")
        require(listOf(authorityId, realm, deviceId, instance).all(id::matches))
        require(Regex("[a-f0-9]{64}").matches(fingerprint))
        require(keyVersion in 1..MAX_SAFE_INTEGER)
    }
}

internal data class NexusCinemaScope(
    val familyProfileId: Int,
    val profileSelectionRevision: Long,
    val sourceProfile: NexusCinemaProfile,
    val identity: NexusG2Identity,
    val contentKey: String,
    val media: NexusCinemaMedia,
    val language: NexusCinemaLanguage
) {
    init {
        require(familyProfileId >= 1 && profileSelectionRevision >= 0)
        require(Regex("[A-Za-z0-9_.:-]{1,96}").matches(contentKey))
    }
}

/** An Android implementation must sign with the provisioned G2 Ed25519 key for this identity. */
internal fun interface NexusG2Signer {
    suspend fun sign(identity: NexusG2Identity, canonicalRequest: ByteArray): ByteArray?
}

internal class NexusCinemaHttpResponse(val status: Int, val json: String)

/** Explicitly negotiated V2 only. The caller supplies the authorized staging origin out of band. */
internal fun interface NexusCinemaV2Transport {
    suspend fun post(operation: NexusCinemaOperation, envelope: ByteArray): NexusCinemaHttpResponse
}

internal class NexusCinemaReference internal constructor(
    internal val scope: NexusCinemaScope,
    internal val owner: Any,
    val opaqueId: String,
    val expiresAt: Long,
    internal val refreshUsed: AtomicBoolean
)

internal class NexusCinemaPlan internal constructor(val fallbackOrder: List<NexusCinemaReference>)

internal class NexusCinemaRevalidated internal constructor(
    val reference: NexusCinemaReference,
    val expiresAt: Long
)

/** Local identity mapping only. A metadata reference is never a playback URL. */
internal fun interface NexusCinemaSourceMapping<T> {
    suspend fun map(reference: NexusCinemaRevalidated): T?
}

internal enum class NexusCinemaStop {
    OFF, LANGUAGE_CHOICE, MANUAL_REQUIRED, AUTHORIZATION_HOLD, EVIDENCE_HOLD, REFERENCE_HOLD,
    EXPIRED, SCOPE_CHANGED, ACTION_NOT_GRANTED, SIGNER_UNAVAILABLE, TRANSPORT_UNAVAILABLE, INVALID_RESPONSE
}

internal sealed interface NexusCinemaResult<out T> {
    class Accepted<T>(val value: T) : NexusCinemaResult<T>
    class Stopped(val reason: NexusCinemaStop) : NexusCinemaResult<Nothing>
}

internal class CinemaNexusV2(
    private val activeScope: () -> NexusCinemaScope?,
    private val grants: (NexusCinemaScope, NexusCinemaOperation) -> Boolean,
    private val signer: NexusG2Signer?,
    private val transport: NexusCinemaV2Transport?,
    private val now: () -> Long = System::currentTimeMillis,
    private val enabled: Boolean = CINEMA_NEXUS_V2_HOMOLOGATED
) {
    private val owner = Any()
    private val random by lazy { SecureRandom() }

    private inline fun permitted(check: () -> Boolean): Boolean = try {
        check()
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { false }

    private fun scopeCurrent(scope: NexusCinemaScope) = permitted { activeScope() == scope }
    private fun granted(scope: NexusCinemaScope, operation: NexusCinemaOperation) =
        permitted { grants(scope, operation) }

    suspend fun queue(scope: NexusCinemaScope): NexusCinemaResult<NexusCinemaPlan> =
        exchange(scope, NexusCinemaOperation.QUEUE) { json, timestamp ->
            parsePlan(json, scope, timestamp)
        }

    /** Only an unmapped or locally ineligible candidate may advance the server order.
     * The caller supplies the current authorized pool, including same-file and language checks.
     * No provisioning, URL resolution or playback is performed here.
     */
    suspend fun <T : Any> selectMapped(
        scope: NexusCinemaScope,
        mapping: NexusCinemaSourceMapping<T>?,
        eligibleNow: () -> Collection<T>
    ): NexusCinemaResult<T> {
        if (!enabled) return stopped(NexusCinemaStop.OFF)
        if (mapping == null) return stopped(NexusCinemaStop.MANUAL_REQUIRED)
        if (!scopeCurrent(scope)) return stopped(NexusCinemaStop.SCOPE_CHANGED)
        if (scope.language == NexusCinemaLanguage.ASK) return stopped(NexusCinemaStop.LANGUAGE_CHOICE)
        if (!granted(scope, NexusCinemaOperation.RESOLVE)) return stopped(NexusCinemaStop.ACTION_NOT_GRANTED)
        val plan = when (val result = queue(scope)) {
            is NexusCinemaResult.Stopped -> return result
            is NexusCinemaResult.Accepted -> result.value
        }
        for (reference in plan.fallbackOrder.take(3)) {
            if (!scopeCurrent(scope)) return stopped(NexusCinemaStop.SCOPE_CHANGED)
            if (!granted(scope, NexusCinemaOperation.QUEUE)) return stopped(NexusCinemaStop.ACTION_NOT_GRANTED)
            val resolved = when (val result = revalidate(scope, reference)) {
                is NexusCinemaResult.Stopped -> return result
                is NexusCinemaResult.Accepted -> result.value
            }
            val start = now()
            if (start >= resolved.expiresAt) return stopped(NexusCinemaStop.EXPIRED)
            // A resolved reference is not a durable grant. Recheck both permissions and
            // the live scope before invoking a caller-supplied mapper.
            if (!granted(scope, NexusCinemaOperation.QUEUE) || !granted(scope, NexusCinemaOperation.RESOLVE))
                return stopped(NexusCinemaStop.ACTION_NOT_GRANTED)
            if (!scopeCurrent(scope)) return stopped(NexusCinemaStop.SCOPE_CHANGED)
            currentCoroutineContext().ensureActive()
            val mapped = attempt { listOfNotNull(mapping.map(resolved)) }
                ?: return stopped(NexusCinemaStop.REFERENCE_HOLD)
            val candidate = mapped.singleOrNull()
            val local = if (candidate == null) null else try {
                eligibleNow().singleOrNull { it == candidate }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { return stopped(NexusCinemaStop.REFERENCE_HOLD) }
            currentCoroutineContext().ensureActive()
            if (!scopeCurrent(scope)) return stopped(NexusCinemaStop.SCOPE_CHANGED)
            if (!granted(scope, NexusCinemaOperation.RESOLVE) || !granted(scope, NexusCinemaOperation.QUEUE))
                return stopped(NexusCinemaStop.ACTION_NOT_GRANTED)
            if (now() !in start until resolved.expiresAt) return stopped(NexusCinemaStop.EXPIRED)
            if (local != null) return NexusCinemaResult.Accepted(local)
        }
        return stopped(NexusCinemaStop.MANUAL_REQUIRED)
    }

    suspend fun revalidate(
        scope: NexusCinemaScope,
        reference: NexusCinemaReference
    ): NexusCinemaResult<NexusCinemaRevalidated> {
        if (!enabled) return stopped(NexusCinemaStop.OFF)
        if (!scopeCurrent(scope) || reference.scope != scope || reference.owner !== owner) {
            return stopped(NexusCinemaStop.SCOPE_CHANGED)
        }
        if (reference.expiresAt <= now()) return stopped(NexusCinemaStop.EXPIRED)
        return exchange(scope, NexusCinemaOperation.RESOLVE, reference.opaqueId, reference.expiresAt) { json, timestamp ->
            val expiry = json.number("expiresAt")
            val (profile, media) = NexusCinemaWire.scopes(scope)
            if (("profileScope" in json && json.string("profileScope") != profile) ||
                ("mediaScope" in json && json.string("mediaScope") != media) ||
                ("profileSwitchAllowed" in json && !json.flag("profileSwitchAllowed", false))) return@exchange null
            if (json.string("status") != "reference_revalidated" || !json.flag("metadataOnly", true) ||
                json.string("sourceOpaqueId") != reference.opaqueId || expiry == null ||
                expiry <= now() || expiry > minOf(reference.expiresAt, timestamp + REFERENCE_WINDOW_MS)
            ) null else NexusCinemaRevalidated(reference, expiry)
        }
    }

    /** A caller may request one new queue for a locally expired reference. A 403 always ends the action. */
    suspend fun revalidateOrRefreshOnce(
        scope: NexusCinemaScope,
        reference: NexusCinemaReference,
        allowFreshQueue: Boolean
    ): NexusCinemaResult<NexusCinemaRevalidated> {
        val result = revalidate(scope, reference)
        if (!allowFreshQueue || result !is NexusCinemaResult.Stopped || result.reason != NexusCinemaStop.EXPIRED) {
            return result
        }
        if (!granted(scope, NexusCinemaOperation.RESOLVE) || !reference.refreshUsed.compareAndSet(false, true)) {
            return result
        }
        return when (val refreshed = exchange(scope, NexusCinemaOperation.QUEUE) { json, timestamp ->
            parsePlan(json, scope, timestamp, reference.refreshUsed)
        }) {
            is NexusCinemaResult.Stopped -> refreshed
            is NexusCinemaResult.Accepted -> revalidate(scope, refreshed.value.fallbackOrder.first())
        }
    }

    private suspend fun <T> exchange(
        scope: NexusCinemaScope,
        operation: NexusCinemaOperation,
        opaqueId: String? = null,
        referenceExpiry: Long? = null,
        parse: (JsonObject, Long) -> T?
    ): NexusCinemaResult<T> {
        if (!enabled) return stopped(NexusCinemaStop.OFF)
        if (!scopeCurrent(scope)) return stopped(NexusCinemaStop.SCOPE_CHANGED)
        if (scope.language == NexusCinemaLanguage.ASK) return stopped(NexusCinemaStop.LANGUAGE_CHOICE)
        if (!granted(scope, operation)) return stopped(NexusCinemaStop.ACTION_NOT_GRANTED)
        currentCoroutineContext().ensureActive()
        val signer = signer ?: return stopped(NexusCinemaStop.SIGNER_UNAVAILABLE)
        val transport = transport ?: return stopped(NexusCinemaStop.TRANSPORT_UNAVAILABLE)
        val timestamp = now()
        if (timestamp !in 1..(MAX_SAFE_INTEGER - REFERENCE_WINDOW_MS) ||
            (referenceExpiry != null && timestamp >= referenceExpiry)
        ) return stopped(NexusCinemaStop.EXPIRED)
        val request = NexusCinemaWire.request(scope, operation, opaqueId, timestamp, token(32), token(16))
        val signature = attempt { signer.sign(scope.identity, request.canonicalRequest) }
            ?.takeIf { it.size == 64 } ?: return stopped(NexusCinemaStop.SIGNER_UNAVAILABLE)
        if (!scopeCurrent(scope)) return stopped(NexusCinemaStop.SCOPE_CHANGED)
        if (!granted(scope, operation)) return stopped(NexusCinemaStop.ACTION_NOT_GRANTED)
        if (now() !in timestamp until minOf(timestamp + REFERENCE_WINDOW_MS, referenceExpiry ?: Long.MAX_VALUE)) {
            return stopped(NexusCinemaStop.EXPIRED)
        }
        currentCoroutineContext().ensureActive()
        val response = attempt { transport.post(operation, request.envelope(signature)) }
            ?: return stopped(NexusCinemaStop.TRANSPORT_UNAVAILABLE)
        if (!scopeCurrent(scope)) return stopped(NexusCinemaStop.SCOPE_CHANGED)
        if (!granted(scope, operation)) return stopped(NexusCinemaStop.ACTION_NOT_GRANTED)

        val json = response.json.takeIf { it.length <= MAX_RESPONSE_CHARS }?.let {
            runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull()
        }
        if (response.status == 403) return stopped(holdReason(json))
        if (response.status == 404 || response.status in 500..599) return stopped(NexusCinemaStop.TRANSPORT_UNAVAILABLE)
        if (response.status != 200 || json == null || json.number("schemaVersion") != 2L ||
            !json.flag("labOnly", true) || !json.flag("releaseEligible", false)
        ) return stopped(NexusCinemaStop.INVALID_RESPONSE)
        if (json.string("status") == "hold") return stopped(holdReason(json))
        if (now() !in timestamp until minOf(timestamp + REFERENCE_WINDOW_MS, referenceExpiry ?: Long.MAX_VALUE))
            return stopped(NexusCinemaStop.EXPIRED)
        if (json.string("status") == "manual_required") {
            return stopped(if (json.string("reason") == "language_choice") {
                NexusCinemaStop.LANGUAGE_CHOICE
            } else NexusCinemaStop.MANUAL_REQUIRED)
        }
        val parsed = parse(json, timestamp) ?: return stopped(NexusCinemaStop.INVALID_RESPONSE)
        currentCoroutineContext().ensureActive()
        if (!scopeCurrent(scope)) return stopped(NexusCinemaStop.SCOPE_CHANGED)
        if (!granted(scope, operation)) return stopped(NexusCinemaStop.ACTION_NOT_GRANTED)
        return NexusCinemaResult.Accepted(parsed)
    }

    private fun parsePlan(
        json: JsonObject, scope: NexusCinemaScope, timestamp: Long, refreshUsed: AtomicBoolean = AtomicBoolean()
    ): NexusCinemaPlan? {
        if (json.string("status") != "candidate_plan" || !json.flag("metadataOnly", true) ||
            !json.flag("profileSwitchAllowed", false) || !json.flag("revalidationRequired", true)
        ) return null
        val eligible = json["eligible"] as? JsonArray ?: return null
        val order = json["fallbackOrder"] as? JsonArray ?: return null
        if (order.size !in 1..MAX_REFERENCES || eligible.isEmpty() || eligible.size > order.size) return null
        val (profileScope, mediaScope) = NexusCinemaWire.scopes(scope)
        val time = now()
        fun reference(node: JsonObject): NexusCinemaReference? {
            val id = node.string("sourceOpaqueId") ?: return null
            val expiry = node.number("expiresAt") ?: return null
            if (!REFERENCE_ID.matches(id) || node.string("evidenceStatus") != "lab_verified_metadata" ||
                node.string("profileScope") != profileScope || node.string("mediaScope") != mediaScope ||
                expiry <= time || expiry > timestamp + REFERENCE_WINDOW_MS
            ) return null
            return NexusCinemaReference(scope, owner, id, expiry, refreshUsed)
        }
        val references = mutableListOf<NexusCinemaReference>()
        for (entry in eligible) {
            val primary = entry as? JsonObject ?: return null
            references += reference(primary) ?: return null
            val variants = primary["fallbackVariants"] as? JsonArray ?: return null
            if (variants.size > order.size - references.size) return null
            for (variant in variants) references += reference(variant as? JsonObject ?: return null) ?: return null
        }
        val ids = references.map { it.opaqueId }
        if (ids.size != order.size || ids.toSet().size != ids.size ||
            order.map { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content } != ids
        ) return null
        return NexusCinemaPlan(references.toList())
    }

    private fun holdReason(json: JsonObject?): NexusCinemaStop = when (json?.string("reason")) {
        "selection_hold" -> NexusCinemaStop.REFERENCE_HOLD
        "issuer_hold", "evidence_hold", "expired", "flag_off" -> NexusCinemaStop.EVIDENCE_HOLD
        else -> NexusCinemaStop.AUTHORIZATION_HOLD
    }

    private fun token(bytes: Int): String = ByteArray(bytes).also(random::nextBytes).let(NexusCinemaWire::base64Url)

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        withTimeoutOrNull(5_000) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun stopped(reason: NexusCinemaStop) = NexusCinemaResult.Stopped(reason)
}

@OptIn(ExperimentalEncodingApi::class)
internal object NexusCinemaWire {
    internal class Request(
        val canonicalRequest: ByteArray,
        private val body: ByteArray,
        private val proof: JsonObject
    ) {
        fun envelope(signature: ByteArray): ByteArray = JsonObject(mapOf(
            "body" to JsonPrimitive(Base64.Default.encode(body)),
            "proof" to proof,
            "signature" to JsonPrimitive(base64Url(signature))
        )).toString().encodeToByteArray()
    }

    fun request(
        scope: NexusCinemaScope,
        operation: NexusCinemaOperation,
        opaqueId: String?,
        timestamp: Long,
        nonce: String,
        requestId: String
    ): Request {
        require((operation == NexusCinemaOperation.RESOLVE) == (opaqueId != null))
        require(opaqueId == null || REFERENCE_ID.matches(opaqueId))
        val media = scope.media
        val bodyFields = linkedMapOf(
            "schemaVersion" to JsonPrimitive(2),
            "profileId" to JsonPrimitive(scope.sourceProfile.wireId),
            "contentKey" to JsonPrimitive(scope.contentKey),
            "mediaType" to JsonPrimitive(media.type),
            "language" to JsonPrimitive(scope.language.wireValue),
            "requestId" to JsonPrimitive(requestId)
        )
        if (media is NexusCinemaMedia.Series) {
            bodyFields["season"] = JsonPrimitive(media.season)
            bodyFields["episode"] = JsonPrimitive(media.episode)
        }
        if (opaqueId != null) bodyFields["sourceOpaqueId"] = JsonPrimitive(opaqueId)
        val body = JsonObject(bodyFields).toString().encodeToByteArray()
        val proof = JsonObject(identityFields(scope.identity) + linkedMapOf(
            "method" to JsonPrimitive("POST"),
            "pathname" to JsonPrimitive(operation.pathname),
            "bodyHash" to JsonPrimitive(sha256(body)),
            "profile" to JsonPrimitive(scope.sourceProfile.wireId),
            "action" to JsonPrimitive(operation.action),
            "timestamp" to JsonPrimitive(timestamp),
            "nonce" to JsonPrimitive(nonce),
            "requestId" to JsonPrimitive(requestId)
        ))
        val canonical = JsonArray(listOf(JsonPrimitive("smart-source-g2/request/1")) + proof.values)
        return Request(canonical.toString().encodeToByteArray(), body, proof)
    }

    fun scopes(scope: NexusCinemaScope): Pair<String, String> {
        val media = scope.media as? NexusCinemaMedia.Series
        val profileScope = JsonArray(identityFields(scope.identity).values.toList() + JsonPrimitive(scope.sourceProfile.wireId))
        val mediaScope = JsonArray(listOf(
            JsonPrimitive(scope.contentKey), JsonPrimitive(scope.media.type),
            JsonPrimitive(media?.season), JsonPrimitive(media?.episode), JsonPrimitive(scope.language.wireValue)
        ))
        return ("sha256:" + sha256(profileScope.toString().encodeToByteArray())) to
            ("sha256:" + sha256(mediaScope.toString().encodeToByteArray()))
    }

    private fun identityFields(identity: NexusG2Identity) = linkedMapOf(
        "authorityId" to JsonPrimitive(identity.authorityId),
        "realm" to JsonPrimitive(identity.realm),
        "deviceId" to JsonPrimitive(identity.deviceId),
        "instance" to JsonPrimitive(identity.instance),
        "fingerprint" to JsonPrimitive(identity.fingerprint),
        "keyVersion" to JsonPrimitive(identity.keyVersion)
    )

    fun base64Url(bytes: ByteArray): String = Base64.UrlSafe.encode(bytes).trimEnd('=')
    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}

private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
private const val REFERENCE_WINDOW_MS = 30_001L
private const val MAX_REFERENCES = 4096
private const val MAX_RESPONSE_CHARS = 2_000_000
private val REFERENCE_ID = Regex("cinema-v2:[a-f0-9]{64}")

private fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.number(key: String): Long? =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

private fun JsonObject.flag(key: String, value: Boolean): Boolean =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == value
