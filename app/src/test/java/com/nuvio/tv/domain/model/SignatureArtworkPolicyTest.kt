package com.nuvio.tv.domain.model

import org.junit.Assert.*
import org.junit.Test

class SignatureArtworkPolicyTest {
    @Test fun legacyModesAndUnknownStayUnchanged() {
        for (mode in listOf(FolderViewMode.TABBED_GRID, FolderViewMode.ROWS, FolderViewMode.FOLLOW_LAYOUT,
            FolderViewMode.PREVIEW_GRID, FolderViewMode.SHOWCASE)) {
            assertEquals(mode, FolderViewMode.fromString(mode.name))
        }
        assertEquals(FolderViewMode.TABBED_GRID, FolderViewMode.fromString(null))
        assertEquals(FolderViewMode.TABBED_GRID, FolderViewMode.fromString("unknown"))
    }
    @Test fun signatureIsExplicitAndReusesShowcaseRows() {
        assertEquals(FolderViewMode.SIGNATURE, FolderViewMode.fromString("SIGNATURE"))
        assertTrue(FolderViewMode.SIGNATURE.usesShowcase)
        assertFalse(FolderViewMode.SIGNATURE.usesTabs)
        assertFalse(FolderViewMode.ROWS.usesShowcase)
    }
    @Test fun explicitDynamicIgnoresFixedArtAndFixedModeFallsBack() {
        assertNull(SignatureArtworkPolicy.fixedBackdrop(true, "folder", "collection"))
        assertEquals("folder", SignatureArtworkPolicy.fixedBackdrop(false, "folder", "collection"))
        assertEquals("collection", SignatureArtworkPolicy.fixedBackdrop(false, "", "collection"))
        assertNull(SignatureArtworkPolicy.fixedBackdrop(false, null, null))
    }
    @Test fun fixedFolderBeforeCollectionBeforeFocused() {
        assertEquals("folder", SignatureArtworkPolicy.choose("folder", "collection", "focused"))
        assertEquals("collection", SignatureArtworkPolicy.choose(" ", "collection", "focused"))
        assertEquals("focused", SignatureArtworkPolicy.choose(null, null, "focused"))
        assertNull(SignatureArtworkPolicy.choose(null, "", null))
    }
}
