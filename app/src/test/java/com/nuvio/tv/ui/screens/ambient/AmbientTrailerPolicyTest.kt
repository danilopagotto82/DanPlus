package com.nuvio.tv.ui.screens.ambient

import org.junit.Assert.*
import org.junit.Test

class AmbientTrailerPolicyTest {
    @Test fun defaultsAreSilentAndOptIn() {
        val settings = com.nuvio.tv.domain.model.AmbientModeSettings()
        assertFalse(settings.trailersEnabled)
        assertEquals(0f, AmbientTrailerPolicy.volume(settings.trailerVolumePercent), 0f)
    }
    @Test fun acceptsTypedExplicitIds() {
        assertEquals("tmdb:42", AmbientTrailerPolicy.identifiedId("tmdb:42", null, "movie"))
        assertEquals("tt123", AmbientTrailerPolicy.identifiedId("tt123", null, "series"))
    }
    @Test fun unknownNumericAndNonTitleAreNotGuessed() {
        assertNull(AmbientTrailerPolicy.identifiedId("42", null, "movie"))
        assertNull(AmbientTrailerPolicy.identifiedId("tmdb:42", null, "channel"))
        assertNull(AmbientTrailerPolicy.identifiedId("tmdb:0", null, "movie"))
    }
    @Test fun imdbFallbackMustBeAnExplicitTitleId() {
        assertEquals("tt123", AmbientTrailerPolicy.identifiedId("addon:42", "tt123", "tv"))
        assertNull(AmbientTrailerPolicy.identifiedId("addon:42", "tt123:1:2", "tv"))
    }
    @Test fun volumeClampsMalformedRestoredValues() {
        assertEquals(0f, AmbientTrailerPolicy.volume(-10), 0f)
        assertEquals(0.25f, AmbientTrailerPolicy.volume(25), 0f)
        assertEquals(1f, AmbientTrailerPolicy.volume(200), 0f)
    }
    @Test fun conflictingExplicitImdbEvidenceDoesNotSelectAnotherTitle() {
        assertNull(AmbientTrailerPolicy.identifiedId("tt123", "tt456", "movie"))
        assertEquals("tt123", AmbientTrailerPolicy.identifiedId("tt123", "tt123", "movie"))
        assertEquals("tmdb:42", AmbientTrailerPolicy.identifiedId("tmdb:42", "tt123", "movie"))
    }

    @Test fun disabledOrChangedCatalogNeverAcceptsLateResult() {
        val keys = listOf("a","b")
        assertTrue(AmbientTrailerPolicy.acceptsCatalogResult(true,keys,keys.toList()))
        assertFalse(AmbientTrailerPolicy.acceptsCatalogResult(false,keys,keys))
        assertFalse(AmbientTrailerPolicy.acceptsCatalogResult(true,keys,listOf("b","a")))
        assertFalse(AmbientTrailerPolicy.acceptsCatalogResult(true,keys,listOf("c")))
    }
}
