package com.nuvio.tv.data.local

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class CollectionRawManagementTest {
    private val raw = """[{"id":"a","title":"A","future":7,"folders":[{"id":"f","manualTitles":[{"future":true}]}]},{"id":"b","title":"B","folders":[]}]"""
    private fun parse(raw: String?) = JsonParser.parseString(requireNotNull(raw)).asJsonArray

    @Test fun moveUsesExactNeighborAndPreservesObjects() {
        val result = parse(CollectionRawManagement.move(raw, "a", "b", 1))
        assertEquals(parse(raw)[0], result[1])
        assertEquals(parse(raw)[1], result[0])
        assertTrue(runCatching { CollectionRawManagement.move(raw, "a", "missing", 1) }.isFailure)
        assertTrue(runCatching { CollectionRawManagement.move(raw, "a", "b", -1) }.isFailure)
    }

    @Test fun explicitDeleteOnlyRemovesNamedIdentity() {
        val result = parse(CollectionRawManagement.remove(raw, "b"))
        assertEquals(1, result.size())
        assertEquals(parse(raw)[0], result[0])
        assertTrue(runCatching { CollectionRawManagement.remove(raw, "missing") }.isFailure)
    }

    @Test fun importKeepsUnknownAndRejectsDivergentIds() {
        val incoming = """[{"id":"c","title":"C","future":9,"folders":[]}]"""
        val result = parse(CollectionRawManagement.importNew(raw, incoming))
        assertEquals(parse(raw)[0], result[0])
        assertEquals(parse(incoming)[0], result[2])
        assertEquals(parse(raw), parse(CollectionRawManagement.importNew(raw, raw)))
        assertTrue(runCatching { CollectionRawManagement.importNew(raw, raw.replace("A","Changed")) }.isFailure)
    }

    @Test fun duplicateCollectionOrFolderNeverAccepted() {
        for (bad in listOf("""[{"id":"a"},{"id":"a"}]""", """[{"id":"a","folders":[{"id":"f"},{"id":"f"}]}]""")) {
            assertTrue(runCatching { CollectionRawManagement.importNew(raw, bad) }.isFailure)
        }
    }
    @Test fun themeSlotRequiresExactRawIdentityAndSingleTypedSource() {
        val link = """[{"id":"c","folders":[{"id":"f","sources":[{"provider":"scout_theme","scoutThemeId":"theme_time"}],"future":42}]}]"""
        fun current(value: String?, collection: String = "c", folder: String = "f") =
            CollectionRawManagement.themeReferenceCurrent(value,collection,folder,"theme_time")
        assertTrue(current(link))
        assertFalse(current(null))
        assertFalse(current(link,"other"))
        assertFalse(current(link,folder="other"))
        assertFalse(current(link.replace("theme_time","theme_future")))
        assertFalse(current(link.replace("scout_theme","other")))
        assertFalse(current("""[{"id":"c","folders":[{"id":"f","sources":[{"provider":"scout_theme","scoutThemeId":42}]}]}]"""))
        assertFalse(current("""[{"id":"c","folders":[{"id":"f","sources":[{"provider":"scout_theme","scoutThemeId":"theme_time"},{"provider":"unknown"}]}]}]"""))
        assertFalse(current("""[{"id":"c","folders":[{"id":"f"},{"id":"f"}]}]"""))
        assertFalse(current("broken"))
    }
}
