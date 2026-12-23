package com.nuvio.tv.core.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionPushPayloadTest {
    @Test fun uninitializedSnapshotCannotOverwriteRemote() {
        for (value in listOf(null, "", "  ")) {
            assertTrue(runCatching { collectionPushPayload(value) }.exceptionOrNull() is IllegalStateException)
        }
    }

    @Test fun explicitEmptySnapshotRemainsRepresentable() {
        assertEquals("[]", collectionPushPayload("[]").toString())
    }

    @Test fun nonArraySnapshotsCannotReachRemote() {
        for (value in listOf("{}", "null", "true", "\"text\"")) {
            assertTrue(runCatching { collectionPushPayload(value) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun initializedLegacySnapshotIsNotRewritten() {
        val input = """[{"id":"c","title":"C","folders":[]}]"""
        assertEquals(input, collectionPushPayload(input).toString())
    }
}
