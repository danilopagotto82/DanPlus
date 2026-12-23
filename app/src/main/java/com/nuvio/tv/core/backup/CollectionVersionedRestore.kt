package com.nuvio.tv.core.backup

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Local restore proposal only. No remote writes, no implied authorization or automatic conflict merge. */
internal object CollectionVersionedRestore {
    const val VERSION = 1
    private const val MAX_BYTES = 4 * 1024 * 1024

    data class Snapshot(val owner: String, val revision: Long, val json: String, val digest: String) {
        companion object {
            fun capture(owner: String, revision: Long, json: String): Snapshot {
                require(owner.isNotBlank() && revision >= 0 && json.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
                validate(json)
                return Snapshot(owner, revision, json, sha(json))
            }
        }
    }

    class Proposal private constructor(val version: Int, val base: Snapshot, val incoming: Snapshot) {
        companion object {
            fun prepare(version: Int, base: Snapshot, incoming: Snapshot): Proposal? {
                if (version != VERSION || base.owner != incoming.owner || incoming.revision <= base.revision ||
                    !valid(base) || !valid(incoming) || base.digest == incoming.digest) return null
                return Proposal(version, base, incoming)
            }
        }

        /** The caller must perform the eventual write inside an owner-scoped atomic CAS. */
        fun confirmedReplacement(current: Snapshot, activeOwner: String, explicitConsent: Boolean): String? =
            incoming.json.takeIf { explicitConsent && activeOwner == base.owner &&
                current == base && valid(current) && valid(incoming) }
    }

    private fun valid(snapshot: Snapshot): Boolean =
        runCatching { Snapshot.capture(snapshot.owner, snapshot.revision, snapshot.json) == snapshot }.getOrDefault(false)

    private fun sha(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) }

    private fun validate(text: String) {
        fun objects(array: JsonArray): List<JsonObject> {
            val seen = hashSetOf<String>()
            return array.map { item ->
                val obj = item as? JsonObject ?: error("Invalid collection object")
                val id = (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?.takeIf { it.isNotBlank() } ?: error("Missing collection identity")
                require(seen.add(id)) { "Duplicate collection identity" }
                obj
            }
        }
        val root = Json.parseToJsonElement(text) as? JsonArray ?: error("Invalid collection snapshot")
        for (collection in objects(root)) {
            val folders = collection["folders"] as? JsonArray ?: error("Invalid collection folders")
            objects(folders)
        }
    }
}
