package com.nuvio.tv.data.trailer

import org.junit.Assert.*
import org.junit.Test

class OfficialCatalogCardTest {
    private val item = OfficialTrailerDiscovery.Candidate("abcdefghijk", "Fixture", OfficialTrailerDiscovery.Language.BR_AUDIO_METADATA)
    @Test fun knownCandidateMapsToYouTubeLandscapeReference() {
        val card = officialCatalogTrailer(item, OfficialTrailerDiscovery.Query.TRAILER)
        assertEquals("YouTube", card.source)
        assertEquals("Trailer", card.type)
        assertEquals("pt-BR", card.lang)
        assertEquals(item.id, card.ytId)
        assertEquals("https://img.youtube.com/vi/abcdefghijk/hqdefault.jpg", officialTrailerThumbnail(card.ytId))
    }
    @Test fun extrasUseExistingHorizontalGroups() {
        for ((query, category) in listOf(
            OfficialTrailerDiscovery.Query.BEHIND_SCENES to OfficialExtraCategory.BEHIND_SCENES,
            OfficialTrailerDiscovery.Query.TEASER to OfficialExtraCategory.TEASER,
            OfficialTrailerDiscovery.Query.INTERVIEW to OfficialExtraCategory.INTERVIEW,
            OfficialTrailerDiscovery.Query.MAKING_OF to OfficialExtraCategory.MAKING_OF,
            OfficialTrailerDiscovery.Query.EXTRA to OfficialExtraCategory.OTHER
        )) assertEquals(category, officialExtraCategory(officialCatalogTrailer(item, query)))
    }
    @Test fun extrasClassifyAvailableTitlesAndNeverInventAudioLanguage() {
        val clip = item.copy(title = "Fixture making of", language = OfficialTrailerDiscovery.Language.UNKNOWN)
        val card = officialCatalogTrailer(clip, OfficialTrailerDiscovery.Query.EXTRA)
        assertEquals(OfficialExtraCategory.MAKING_OF, officialExtraCategory(card))
        assertNull(card.lang)
    }
}
