package com.nuvio.tv.data.local

import com.google.gson.JsonParser
import com.nuvio.tv.domain.model.CollectionCardFormat
import com.nuvio.tv.domain.model.FolderViewMode
import org.junit.Assert.*
import org.junit.Test

class CollectionDisplayBatchTest {
    private val input = """[{"id":"a","title":"A","viewMode":"ROWS","contentCardFormat":"LANDSCAPE","signatureDynamicHero":true,"signatureDescription":"Editorial","signatureLogoUrl":"https://example.com/logo.png","folders":[{"id":"f","future":7}],"unknown":true},{"id":"b","title":"B","viewMode":"SHOWCASE"},{"id":"c","title":"C","viewMode":"TABBED_GRID"}]"""
    private fun parse(json: String) = JsonParser.parseString(json).asJsonArray

    @Test fun changesOnlySelectedLayout() {
        val result = CollectionDisplayBatch.apply(input, setOf("a", "b"), FolderViewMode.PREVIEW_GRID, null)
        assertEquals(2, result.changedCount)
        val expected = parse(input)
        for (i in 0..1) expected[i].asJsonObject.addProperty("viewMode", "PREVIEW_GRID")
        assertEquals(expected, parse(result.json))
    }

    @Test fun resetFormatIsDifferentFromKeep() {
        val keep = CollectionDisplayBatch.apply(input, setOf("a"), null, null)
        assertEquals(input, keep.json)
        val reset = CollectionDisplayBatch.apply(input, setOf("a"), null, CollectionCardFormat.INHERIT)
        val expected = parse(input)
        expected[0].asJsonObject.remove("contentCardFormat")
        assertEquals(expected, parse(reset.json))
        assertEquals(1, reset.changedCount)
    }

    @Test fun bothFieldsCanChangeWithoutChangingOrderOrUnknownFields() {
        val result = CollectionDisplayBatch.apply(input, setOf("a", "c", "missing"), FolderViewMode.FOLLOW_LAYOUT, CollectionCardFormat.NATIVE)
        val expected = parse(input)
        for (i in listOf(0, 2)) {
            expected[i].asJsonObject.addProperty("viewMode", "FOLLOW_LAYOUT")
            expected[i].asJsonObject.addProperty("contentCardFormat", "NATIVE")
        }
        assertEquals(expected, parse(result.json))
        assertEquals(2, result.changedCount)
    }

    @Test fun forcedPortraitChangesOnlySelectedFormat() {
        val result = CollectionDisplayBatch.apply(input, setOf("b"), null, CollectionCardFormat.PORTRAIT)
        val expected = parse(input)
        expected[1].asJsonObject.addProperty("contentCardFormat", "PORTRAIT")
        assertEquals(expected, parse(result.json))
        assertEquals(1, result.changedCount)
    }

    @Test fun signatureChangesOnlySelectedLayout() {
        val result = CollectionDisplayBatch.apply(input, setOf("a"), FolderViewMode.SIGNATURE, null)
        val expected = parse(input)
        expected[0].asJsonObject.addProperty("viewMode", "SIGNATURE")
        assertEquals(expected, parse(result.json))
        assertEquals(1, result.changedCount)
    }

    @Test fun missingAndUnchangedSelectionsDoNotRewrite() {
        assertEquals(input, CollectionDisplayBatch.apply(input, emptySet(), FolderViewMode.ROWS, null).json)
        assertEquals(input, CollectionDisplayBatch.apply(input, setOf("missing"), FolderViewMode.ROWS, null).json)
        assertEquals(0, CollectionDisplayBatch.apply(input, setOf("a"), FolderViewMode.ROWS, CollectionCardFormat.LANDSCAPE).changedCount)
    }

    @Test fun malformedInputFailsRatherThanErasingCollections() {
        try {
            CollectionDisplayBatch.apply("{}", setOf("a"), FolderViewMode.ROWS, null)
            fail("Expected malformed root to fail")
        } catch (_: IllegalStateException) { }
    }
}
