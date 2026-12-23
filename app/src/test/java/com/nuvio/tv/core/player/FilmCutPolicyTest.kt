package com.nuvio.tv.core.player

import org.junit.Assert.*
import org.junit.Test

class FilmCutPolicyTest {
    private fun evidence(edition: String? = null, extended: Boolean? = null, theatrical: Boolean? = null,
                         remastered: Boolean? = null, unrated: Boolean? = null, file: String? = null,
                         title: String? = "Example Film") =
        FilmCutPolicy.evidence(edition, extended, theatrical, remastered, unrated, file, title)

    @Test fun unknownDoesNotMeanTheatrical() {
        assertFalse(evidence(file = "Example.Film.2160p.mkv").matches(FilmCut.THEATRICAL))
        assertTrue(evidence(theatrical = true).matches(FilmCut.THEATRICAL))
    }
    @Test fun remasterDoesNotIdentifyACut() {
        val art = evidence(edition = "Remastered", remastered = true)
        assertTrue(art.remastered)
        assertTrue(art.cuts.isEmpty())
        assertFalse(art.matches(FilmCut.THEATRICAL))
    }
    @Test fun explicitAndFilenameEvidence() {
        assertTrue(evidence(edition = "Director’s Cut").matches(FilmCut.DIRECTORS))
        assertTrue(evidence(file = "Example.Film.EXTENDED.1080p.mkv").matches(FilmCut.EXTENDED))
        assertTrue(evidence(edition = "Versão estendida").matches(FilmCut.EXTENDED))
    }
    @Test fun titleWordsAndUnrelatedFilenamesDoNotIdentifyCuts() {
        assertTrue(evidence(file = "Final.Cut.2004.1080p.mkv", title = "Final Cut").cuts.isEmpty())
        assertTrue(evidence(file = "Another.Movie.Directors.Cut.mkv").cuts.isEmpty())
        assertTrue(evidence(file = "Example.Film.Director.Commentary.mkv").cuts.isEmpty())
    }
    @Test fun contradictoryOrNegatedLabelsAreNotSelectable() {
        assertTrue(evidence(edition = "Extended", theatrical = true).ambiguous)
        assertFalse(evidence(extended = false, file = "Example.Film.Extended.mkv").matches(FilmCut.EXTENDED))
        assertFalse(evidence(edition = "Not extended").matches(FilmCut.EXTENDED))
    }
    @Test fun selectedCutBeforeCacheAndQuality() {
        data class Candidate(val label: String, val cached: Boolean, val quality: Int)
        val rows = listOf(Candidate("Theatrical", true, 2160), Candidate("Extended", false, 2160),
            Candidate("Extended", true, 1080), Candidate("Extended", true, 720))
        val eligible = FilmCutPolicy.eligible(rows, FilmCut.EXTENDED) { evidence(edition = it.label) }
        val ranked = FilmCutPolicy.preferConfirmedCache(eligible.sortedByDescending { it.quality }) { it.cached }
        assertEquals(listOf(1080, 720, 2160), ranked.map { it.quality })
        assertTrue(FilmCutPolicy.eligible(rows, FilmCut.FINAL_CUT) { evidence(edition = it.label) }.isEmpty())
        assertSame(rows, FilmCutPolicy.eligible(rows, null) { evidence(edition = it.label) })
    }
}
