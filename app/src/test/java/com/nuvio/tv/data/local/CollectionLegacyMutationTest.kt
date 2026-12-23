package com.nuvio.tv.data.local

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class CollectionLegacyMutationTest {
    private val raw = """[{"id":"a","title":"A","future":7,"watchedFilter":"UNWATCHED","folders":[{"id":"f","title":"F","manualTitles":[{"future":true}],"future":9,"sources":[{"provider":"addon","addonId":"a","future":true}]}]},{"id":"b","title":"B","folders":[]}]"""
    private val normalized = """[{"id":"a","title":"A","watchedFilter":"UNWATCHED","folders":[{"id":"f","title":"F","sources":[{"provider":"addon","addonId":"a"}]}]},{"id":"b","title":"B","folders":[]}]"""
    private fun json(text: String) = JsonParser.parseString(text).asJsonArray

    @Test fun staleEditorPreservesPersonalAndUnknownData() {
        val next = """[{"id":"a","title":"New","folders":[{"id":"f","title":"Renamed","sources":[{"provider":"addon","addonId":"a"}]}]},{"id":"b","title":"B","folders":[]}]"""
        val result = json(CollectionLegacyMutation.merge(raw, normalized, next))
        val collection = result[0].asJsonObject
        val folder = collection.getAsJsonArray("folders")[0].asJsonObject
        assertEquals("New", collection.get("title").asString)
        assertEquals("UNWATCHED", collection.get("watchedFilter").asString)
        assertEquals(7, collection.get("future").asInt)
        assertEquals(9, folder.get("future").asInt)
        assertEquals("Renamed", folder.get("title").asString)
        assertEquals(json(raw)[0].asJsonObject.getAsJsonArray("folders")[0].asJsonObject.get("manualTitles"), folder.get("manualTitles"))
        assertTrue(folder.getAsJsonArray("sources")[0].asJsonObject.get("future").asBoolean)
    }

    @Test fun reorderRetainsWholeObjects() {
        val next = json(normalized)
        val reordered = com.google.gson.JsonArray().apply { add(next[1]); add(next[0]) }
        val result = json(CollectionLegacyMutation.merge(raw, normalized, reordered.toString()))
        assertEquals(json(raw)[0], result[1])
        assertEquals(json(raw)[1], result[0])
    }

    @Test fun implicitDeletionAndUnknownSourceReplacementAreRejected() {
        assertTrue(runCatching { CollectionLegacyMutation.merge(raw, normalized, """[{"id":"b","title":"B","folders":[]}]""") }.isFailure)
        val next = json(normalized)
        next[0].asJsonObject.add("folders", com.google.gson.JsonArray())
        assertTrue(runCatching { CollectionLegacyMutation.merge(raw, normalized, next.toString()) }.isFailure)
        val changed = json(normalized)
        changed[0].asJsonObject.getAsJsonArray("folders")[0].asJsonObject.add("sources", com.google.gson.JsonArray())
        assertTrue(runCatching { CollectionLegacyMutation.merge(raw, normalized, changed.toString()) }.isFailure)
    }

    @Test fun duplicateIdAndExplicitDeletion() {
        assertTrue(runCatching { CollectionLegacyMutation.merge(raw, normalized, """[{"id":"a"},{"id":"a"}]""") }.isFailure)
        val next = """[{"id":"b","title":"B","folders":[]}]"""
        assertEquals(json(next), json(CollectionLegacyMutation.merge(raw, normalized, next, explicitRemoval = "a")))
    }

    @Test fun ordinaryKnownFieldAndSourceChangesStillWork() {
        val old = """[{"id":"a","title":"A","folders":[{"id":"f","title":"F","sources":[{"provider":"addon","addonId":"a"}]}]}]"""
        val next = """[{"id":"a","title":"A","folders":[{"id":"f","title":"F","sources":[{"provider":"addon","addonId":"b"}]}]}]"""
        assertEquals(json(next), json(CollectionLegacyMutation.merge(old, old, next)))
    }
}
