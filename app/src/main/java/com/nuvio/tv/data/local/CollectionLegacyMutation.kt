package com.nuvio.tv.data.local

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * A legacy editor may change fields it understands, never rewrite personal title data
 * or discard unrecognized fields from surviving objects. The normalized current
 * snapshot is used only to determine which known fields actually changed.
 */
internal object CollectionLegacyMutation {
    private val personal = setOf("manualTitles", "excludedAutomaticTitles", "watchedFilter", "sourceWatchedFilters", "loadedTitleOrder", "scoutThemeId")
    private val collectionFields = setOf("title", "backdropImageUrl", "pinToTop", "focusGlowEnabled",
        "viewMode", "showAllTab", "contentCardFormat", "signatureDynamicHero", "signatureDescription", "signatureLogoUrl")
    private val folderFields = setOf("title", "coverImageUrl", "focusGifUrl", "focusGifEnabled", "coverEmoji",
        "tileShape", "hideTitle", "heroBackdropUrl", "heroVideoUrl", "titleLogoUrl")
    private val sourceFields = setOf("sources", "catalogSources")

    private fun array(raw: String?): JsonArray = if (raw.isNullOrBlank()) JsonArray()
        else JsonParser.parseString(raw).asJsonArray

    private fun byId(array: JsonArray): LinkedHashMap<String, JsonObject> {
        val result = linkedMapOf<String, JsonObject>()
        for (entry in array) {
            val obj = entry.asJsonObject
            val id = obj.get("id")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?.takeIf { it.isNotBlank() } ?: error("Missing collection identity")
            check(result.put(id, obj) == null) { "Ambiguous collection identity" }
        }
        return result
    }

    private fun folders(obj: JsonObject): JsonArray =
        obj.get("folders")?.asJsonArray ?: JsonArray()

    // Exact values can differ due to legacy normalization. Unknown structure, however, is not disposable.
    private fun represented(raw: JsonElement, known: JsonElement?): Boolean {
        if (known == null) return raw.isJsonNull
        if (raw.isJsonObject) return known.isJsonObject &&
            raw.asJsonObject.entrySet().all { (key, value) -> represented(value, known.asJsonObject.get(key)) }
        if (raw.isJsonArray) return known.isJsonArray && raw.asJsonArray.size() == known.asJsonArray.size() &&
            raw.asJsonArray.withIndex().all { (index, value) -> represented(value, known.asJsonArray[index]) }
        return raw == known
    }

    private fun containsPersonal(element: JsonElement): Boolean = when {
        element.isJsonObject -> element.asJsonObject.entrySet().any { (key, value) ->
            (key in personal && !value.isJsonNull) || containsPersonal(value)
        }
        element.isJsonArray -> element.asJsonArray.any(::containsPersonal)
        else -> false
    }

    private fun removable(raw: JsonObject, normalized: JsonObject): Boolean =
        !containsPersonal(raw) && represented(raw, normalized)

    private fun overlay(raw: JsonObject, before: JsonObject, proposed: JsonObject, fields: Set<String>): JsonObject =
        raw.deepCopy().apply {
            for (key in fields) {
                if (before.get(key) == proposed.get(key)) continue
                val value = proposed.get(key)
                if (value == null || value.isJsonNull) remove(key) else add(key, value.deepCopy())
            }
        }

    /** Whole-list editor writes are merged by stable identity. Explicit deletion is separate. */
    fun merge(current: String?, normalized: String, proposed: String, explicitRemoval: String? = null): String {
        val raw = byId(array(current))
        val old = byId(array(normalized))
        val next = byId(array(proposed))
        check(raw.keys == old.keys) { "Unrepresentable current collections" }
        for ((id, item) in raw) {
            if (id !in next && id != explicitRemoval) {
                check(removable(item, old.getValue(id))) { "Collection contains protected data" }
            }
        }
        val result = JsonArray()
        for ((id, incoming) in next) {
            val original = raw[id]
            if (original == null) {
                byId(folders(incoming))
                result.add(incoming.deepCopy())
                continue
            }
            val baseline = old.getValue(id)
            val out = overlay(original, baseline, incoming, collectionFields)
            val originalFolders = byId(folders(original))
            val baselineFolders = byId(folders(baseline))
            val incomingFolders = byId(folders(incoming))
            check(originalFolders.keys == baselineFolders.keys) { "Unrepresentable current folders" }
            for ((folderId, folder) in originalFolders) {
                if (folderId !in incomingFolders) {
                    check(removable(folder, baselineFolders.getValue(folderId))) { "Folder contains protected data" }
                }
            }
            val updatedFolders = JsonArray()
            for ((folderId, updated) in incomingFolders) {
                val folder = originalFolders[folderId]
                if (folder == null) {
                    updatedFolders.add(updated.deepCopy())
                    continue
                }
                val base = baselineFolders.getValue(folderId)
                val merged = overlay(folder, base, updated, folderFields)
                if (sourceFields.any { base.get(it) != updated.get(it) }) {
                    check(folder.get("sources")?.asJsonArray?.any { entry ->
                        entry.isJsonObject && entry.asJsonObject.has("scoutThemeId")
                    } != true) { "Theme reference requires explicit removal" }
                    // A source array has no universal item ID. Do not guess which unknown metadata belongs to which source.
                    for (key in sourceFields) {
                        val value = folder.get(key) ?: continue
                        check(represented(value, base.get(key))) { "Source contains unrecognized data" }
                    }
                    for (key in sourceFields) {
                        val value = updated.get(key)
                        if (value == null || value.isJsonNull) merged.remove(key) else merged.add(key, value.deepCopy())
                    }
                }
                updatedFolders.add(merged)
            }
            out.add("folders", updatedFolders)
            result.add(out)
        }
        return result.toString()
    }
}
