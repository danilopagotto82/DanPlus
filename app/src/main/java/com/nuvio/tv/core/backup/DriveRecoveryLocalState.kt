package com.nuvio.tv.core.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal data class DriveRecoveryPrepared(val undo: DriveRecoveryUndo, val slots: Map<String, Int>)

internal data class DriveRecoveryLocalState(
    val applied: DriveRecoveryApplied? = null,
    val prepared: DriveRecoveryPrepared? = null
) {
    fun encode(): String = buildJsonObject {
        put("version", 1)
        applied?.let {
            put("applied", buildJsonObject {
                put("namespace", it.namespace)
                put("revision", it.revision)
                put("fingerprint", it.fingerprint)
            })
        }
        prepared?.let {
            put("pending", buildJsonObject {
                put("namespace", it.undo.scope.namespace)
                put("before", DriveRecoverySnapshots.encodeImage(it.undo.before))
                put("slots", buildJsonObject {
                    it.slots.toSortedMap().forEach { (id, slot) -> put(id, slot) }
                })
            })
        }
    }.toString()

    companion object {
        fun decode(text: String): DriveRecoveryLocalState {
            val root = Json.parseToJsonElement(text).jsonObject
            val applied = root["applied"]?.jsonObject?.let {
                DriveRecoveryApplied(it.digest("namespace"), it.digest("revision"), it.digest("fingerprint"))
            }
            val prepared = root["pending"]?.jsonObject?.let {
                val slots = it.getValue("slots").jsonObject.mapValues { (_, slot) -> slot.jsonPrimitive.int }
                check(slots.isNotEmpty() && slots.values.all { slot -> slot > 0 } && slots.values.toSet().size == slots.size)
                val scope = DriveRecoveryLocalScope(it.digest("namespace"), slots.keys)
                val before = DriveRecoverySnapshots.decodeImage(it.getValue("before").jsonObject)
                check(before.keys == scope.profiles && before.values.all { profile ->
                    profile.stores.keys == DriveRecoverySnapshots.storeKeys.keys && profile.stores.all { (store, values) ->
                        values.keys.all { key -> key in DriveRecoverySnapshots.storeKeys.getValue(store) }
                    }
                })
                DriveRecoveryPrepared(DriveRecoveryUndo(scope, before), slots)
            }
            check(applied == null || prepared == null || applied.namespace == prepared.undo.scope.namespace)
            return DriveRecoveryLocalState(applied, prepared).also { check(it.encode() == text) }
        }

        private fun JsonObject.digest(key: String) = getValue(key).jsonPrimitive.content
            .also { require(recoveryRevisionId.matches(it)) }
    }
}
