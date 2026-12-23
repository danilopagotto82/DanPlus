package com.nuvio.tv.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class TmdbDefaultLanguageTest {
    @Test fun unconfiguredProfilesUseBrazilianPortuguese() {
        assertEquals("pt-br", TmdbSettings().language)
        assertEquals("pt-br", tmdbLanguageOrDefault(null))
        assertEquals("pt-br", tmdbLanguageOrDefault("  "))
    }

    @Test fun explicitLanguageSelectionIsPreserved() {
        assertEquals("en", tmdbLanguageOrDefault("en"))
        assertEquals("pt", tmdbLanguageOrDefault("pt"))
        assertEquals("fr", tmdbLanguageOrDefault("fr"))
    }
}
