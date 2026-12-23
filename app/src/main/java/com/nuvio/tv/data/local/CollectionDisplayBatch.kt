package com.nuvio.tv.data.local

import com.google.gson.JsonParser
import com.nuvio.tv.domain.model.CollectionCardFormat
import com.nuvio.tv.domain.model.FolderViewMode

/** Null means keep current, not reset. Never serializes unrelated model fields. */
internal object CollectionDisplayBatch {
    data class Result(val json: String, val changedCount: Int)

    fun apply(json: String, ids: Set<String>, viewMode: FolderViewMode?, cardFormat: CollectionCardFormat?): Result {
        if (ids.isEmpty() || (viewMode == null && cardFormat == null)) return Result(json, 0)
        val array = JsonParser.parseString(json).asJsonArray
        var changed = 0
        for (element in array) {
            if (!element.isJsonObject) continue
            val entry = element.asJsonObject
            val id = entry.get("id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            if (id !in ids) continue
            val before = entry.deepCopy()
            if (viewMode != null) entry.addProperty("viewMode", viewMode.name)
            if (cardFormat != null) {
                if (cardFormat == CollectionCardFormat.INHERIT) entry.remove("contentCardFormat")
                else entry.addProperty("contentCardFormat", cardFormat.name)
            }
            if (before != entry) changed++
        }
        return if (changed == 0) Result(json, 0) else Result(array.toString(), changed)
    }
}
