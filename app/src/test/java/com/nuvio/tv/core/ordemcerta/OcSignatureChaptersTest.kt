package com.nuvio.tv.core.ordemcerta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcSignatureChaptersTest {

    private fun sampleCard(
        id: String,
        title: String,
        year: String? = "2000",
        division: String? = null,
        divisionOrder: Int? = null,
        navigable: Boolean = true,
        upcoming: Boolean = false
    ) = OcCardModel(
        id = id,
        title = title,
        year = year,
        division = division,
        divisionOrder = divisionOrder,
        navigation = if (navigable) OcNavigation("movie", "tt0120903", null, null) else null,
        releaseStatus = if (upcoming) "upcoming" else "released"
    )

    @Test
    fun groupsByExplicitDivisionPreservingEditorialOrder() {
        val cards = listOf(
            sampleCard("e1", "X-Men", "2000", division = "Trilogia Original", divisionOrder = 1),
            sampleCard("e2", "X-Men 2", "2003", division = "Trilogia Original", divisionOrder = 1),
            sampleCard("e3", "Primeira Classe", "2011", division = "Nova Geração", divisionOrder = 2),
            sampleCard("e4", "Dias de um Futuro Esquecido", "2014", division = "Nova Geração", divisionOrder = 2)
        )
        val chapters = ocGroupJourneyChapters(cards, watchedEntries = setOf("e1"))

        assertEquals(2, chapters.size)
        assertEquals("CAPÍTULO 01", chapters[0].chapterCode)
        assertEquals("Trilogia Original", chapters[0].title)
        assertEquals("2000 – 2003", chapters[0].yearRange)
        assertEquals(1, chapters[0].watchedCount)
        assertEquals("e2", chapters[0].nextEntry?.id)

        assertEquals("CAPÍTULO 02", chapters[1].chapterCode)
        assertEquals("Nova Geração", chapters[1].title)
        assertEquals("2011 – 2014", chapters[1].yearRange)
        assertEquals(0, chapters[1].watchedCount)
        assertEquals("e3", chapters[1].nextEntry?.id)
    }

    @Test
    fun fallbackGroupingSplitsLongJourneyAndSkipsUnnavigableOrUpcomingNext() {
        val cards = listOf(
            sampleCard("e1", "Filme 1", "1999", navigable = false),
            sampleCard("e2", "Filme 2", "2001", upcoming = true),
            sampleCard("e3", "Filme 3", "2003"),
            sampleCard("e4", "Filme 4", "2005"),
            sampleCard("e5", "Filme 5", "2010"),
            sampleCard("e6", "Filme 6", "2015"),
            sampleCard("e7", "Filme 7", "2020"),
            sampleCard("e8", "Filme 8", "2024")
        )
        val chapters = ocGroupJourneyChapters(cards, watchedEntries = emptySet())

        assertEquals(2, chapters.size)
        assertEquals("Origem da Saga", chapters[0].title)
        assertEquals("e3", chapters[0].nextEntry?.id)
        assertEquals("Ato Final", chapters[1].title)
        assertEquals("2010 – 2024", chapters[1].yearRange)
    }

    @Test
    fun compactJourneyWithoutDivisionsStaysSingleChapter() {
        val cards = listOf(
            sampleCard("e1", "Parte 1", "2021"),
            sampleCard("e2", "Parte 2", "2024")
        )
        val chapters = ocGroupJourneyChapters(cards, watchedEntries = setOf("e1", "e2"))
        assertEquals(1, chapters.size)
        assertEquals("Jornada Completa", chapters[0].title)
        assertEquals(2, chapters[0].watchedCount)
        assertNull(chapters[0].nextEntry)
    }

    @Test
    fun introducingCharactersDeduplicatesByFirstAppearanceAndTracksMetStatus() {
        val e1 = sampleCard("e1", "X-Men", "2000")
        val e2 = sampleCard("e2", "X-Men 2", "2003")
        val credits = mapOf(
            "e1" to listOf(
                OcRawCastCredit("Hugh Jackman", "Logan / Wolverine", "https://img/w.jpg", tmdbPersonId = 6968),
                OcRawCastCredit("Patrick Stewart", "Professor Charles Xavier", "https://img/x.jpg", tmdbPersonId = 2387)
            ),
            "e2" to listOf(
                OcRawCastCredit("Hugh Jackman", "Wolverine", "https://img/w.jpg", tmdbPersonId = 6968),
                OcRawCastCredit("Alan Cumming", "Kurt Wagner / Nightcrawler", "https://img/n.jpg", tmdbPersonId = 10697)
            )
        )

        val (chars, stats) = ocBuildIntroducingCharacters(
            chapterEntries = listOf(e1, e2),
            creditsByEntryId = credits,
            watchedEntries = setOf("e1")
        )

        assertEquals(3, chars.size)
        assertEquals(OcCharacterStats(met = 2, total = 3), stats)
        assertEquals("Logan", chars[0].displayName)
        assertEquals("X-Men", chars[0].debutTitle)
        assertTrue(chars[0].met)
        assertEquals("Professor Charles Xavier", chars[1].displayName)
        assertTrue(chars[1].met)
        assertEquals("Kurt Wagner", chars[2].displayName)
        assertEquals("X-Men 2", chars[2].debutTitle)
        assertFalse(chars[2].met)
    }

    @Test
    fun editorialPaletteCoversAllKnownCategoriesAndUnknownFallback() {
        val heroPalette = ocEditorialPaletteFor("marvel")
        assertEquals("HERÓIS", heroPalette.categoryLabel)
        val spacePalette = ocEditorialPaletteFor("dune")
        assertEquals("SCI-FI", spacePalette.categoryLabel)
        val unknownPalette = ocEditorialPaletteFor("custom-saga-unknown-id")
        assertNotNull(unknownPalette)
        assertTrue(unknownPalette.categoryLabel.isNotBlank())
    }
}
