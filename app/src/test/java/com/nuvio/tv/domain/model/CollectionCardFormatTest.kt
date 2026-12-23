package com.nuvio.tv.domain.model

import org.junit.Assert.*
import org.junit.Test

class CollectionCardFormatTest {
    @Test fun inheritedUsesGlobalSetting() {
        assertTrue(CollectionCardFormat.INHERIT.resolveLandscape(true))
        assertFalse(CollectionCardFormat.INHERIT.resolveLandscape(false))
    }

    @Test fun nativeDisablesForcedLandscape() {
        assertFalse(CollectionCardFormat.NATIVE.resolveLandscape(true))
        assertFalse(CollectionCardFormat.NATIVE.resolveLandscape(false))
    }

    @Test fun landscapeOverridesGlobalSetting() {
        assertTrue(CollectionCardFormat.LANDSCAPE.resolveLandscape(false))
        assertTrue(CollectionCardFormat.LANDSCAPE.resolveLandscape(true))
    }

    @Test fun forcedPortraitUsesPortraitForEveryNativeShape() {
        assertFalse(CollectionCardFormat.PORTRAIT.resolveLandscape(true))
        assertFalse(CollectionCardFormat.PORTRAIT.resolveLandscape(false))
        for (shape in PosterShape.entries) {
            assertEquals(PosterShape.POSTER, CollectionCardFormat.PORTRAIT.presentationShape(shape))
        }
    }

    @Test fun otherModesDoNotRewriteNativeShape() {
        for (mode in CollectionCardFormat.entries.filter { it != CollectionCardFormat.PORTRAIT }) {
            for (shape in PosterShape.entries) assertEquals(shape, mode.presentationShape(shape))
        }
    }

    @Test fun legacyAndUnknownValuesAreSafe() {
        assertEquals(CollectionCardFormat.INHERIT, CollectionCardFormat.fromStored(null))
        assertEquals(CollectionCardFormat.INHERIT, CollectionCardFormat.fromStored("FUTURE"))
        for (format in CollectionCardFormat.entries) assertEquals(format, CollectionCardFormat.fromStored(format.name))
    }
}
