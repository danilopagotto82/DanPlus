package com.nuvio.tv.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamListSortDefaultTest {
    @Test fun newProfileDefaultsToQualityRanking() {
        assertEquals(StreamListSort.BEST_QUALITY_FIRST, PlayerSettings().streamListSort)
    }
    @Test fun missingOrInvalidPreferenceUsesQualityRanking() {
        assertEquals(StreamListSort.BEST_QUALITY_FIRST, StreamListSort.fromStoredValue(null))
        assertEquals(StreamListSort.BEST_QUALITY_FIRST, StreamListSort.fromStoredValue("unknown"))
    }
    @Test fun explicitLegacyChoiceIsPreserved() {
        assertEquals(StreamListSort.SOURCE_ORDER, StreamListSort.fromStoredValue("SOURCE_ORDER"))
        assertEquals(StreamListSort.BEST_QUALITY_FIRST, StreamListSort.fromStoredValue("BEST_QUALITY_FIRST"))
    }
}
