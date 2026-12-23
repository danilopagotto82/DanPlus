package com.nuvio.tv.data.local

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** A management action addresses exact identities, never a position from a stale screen. */
internal object CollectionRawManagement {
    const val MAX_IMPORT_BYTES = 4 * 1024 * 1024
    private fun items(raw: String?): LinkedHashMap<String, JsonObject> {
        val root = if (raw == null) JsonArray() else JsonParser.parseString(raw).asJsonArray
        val result = linkedMapOf<String, JsonObject>()
        for (entry in root) {
            val obj = entry.asJsonObject
            val id = obj.get("id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString?.takeIf { it.isNotBlank() } ?: error("Missing collection identity")
            check(result.put(id, obj) == null) { "Duplicate collection identity" }
            val folderIds = hashSetOf<String>()
            val folders = obj.get("folders")?.asJsonArray ?: JsonArray()
            for (folder in folders) {
                val key = folder.asJsonObject.get("id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString?.takeIf { it.isNotBlank() } ?: error("Missing folder identity")
                check(folderIds.add(key)) { "Duplicate folder identity" }
            }
        }
        return result
    }
    private fun encode(items: Iterable<JsonObject>): String? = JsonArray().apply {
        items.forEach { add(it.deepCopy()) }
    }.takeIf { it.size() > 0 }?.toString()

    fun move(raw: String?, id: String, neighbor: String, delta: Int): String? {
        require(delta == -1 || delta == 1)
        val current = items(raw)
        val order = current.keys.toMutableList()
        val from = order.indexOf(id)
        check(from >= 0 && order.getOrNull(from + delta) == neighbor) { "Collection order changed" }
        java.util.Collections.swap(order, from, from + delta)
        return encode(order.map(current::getValue))
    }

    fun remove(raw: String?, id: String): String? {
        val current = items(raw)
        check(current.remove(id) != null) { "Collection no longer exists" }
        return encode(current.values)
    }

    /** Non-destructive import: exact duplicates are no-ops; divergent IDs need explicit resolution. */
    fun importNew(raw: String?, incoming: String): String? {
        require(incoming.toByteArray(Charsets.UTF_8).size <= MAX_IMPORT_BYTES)
        val current = items(raw)
        val proposed = items(incoming)
        require(proposed.isNotEmpty())
        for ((id, item) in proposed) {
            val existing = current[id]
            check(existing == null || existing == item) { "Imported collection conflicts with local identity" }
            if (existing == null) current[id] = item
        }
        return encode(current.values)
    }
    /** Append only a new folder, never normalize the existing collection or its sources. */
    fun appendFolder(raw: String?, collectionId: String, folder: JsonObject): String {
        val current = items(raw)
        val target = requireNotNull(current[collectionId]) { "Collection no longer exists" }
        val folders = target.get("folders")?.asJsonArray ?: JsonArray().also { target.add("folders",it) }
        val id = folder.get("id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ?.asString?.takeIf { it.isNotBlank() } ?: error("Missing new folder identity")
        check(folders.none { it.asJsonObject.get("id")?.asString == id }) { "Folder already exists" }
        folders.add(folder.deepCopy())
        val next = requireNotNull(encode(current.values))
        require(next.toByteArray(Charsets.UTF_8).size <= MAX_IMPORT_BYTES)
        return next
    }
    /** Resolve the exact raw slot, not a potentially stale or lossy domain projection. */
    fun themeReferenceCurrent(raw: String?, collectionId: String, folderId: String, themeId: String): Boolean =
        runCatching {
            val collection = items(raw)[collectionId] ?: return@runCatching false
            val folder = collection.getAsJsonArray("folders")?.singleOrNull {
                it.asJsonObject.get("id")?.asString == folderId
            }?.asJsonObject ?: return@runCatching false
            val source = folder.getAsJsonArray("sources")?.singleOrNull()?.asJsonObject
                ?: return@runCatching false
            val provider = source.get("provider")
            val id = source.get("scoutThemeId")
            provider?.isJsonPrimitive == true && provider.asJsonPrimitive.isString &&
                provider.asString == "scout_theme" && id?.isJsonPrimitive == true &&
                id.asJsonPrimitive.isString && id.asString == themeId &&
                com.nuvio.tv.domain.model.ScoutThemeCollectionSource.parse(themeId) != null
        }.getOrDefault(false)
}
