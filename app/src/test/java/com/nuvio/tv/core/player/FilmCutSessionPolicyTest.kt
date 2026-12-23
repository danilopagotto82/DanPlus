package com.nuvio.tv.core.player

import org.junit.Assert.*
import org.junit.Test

class FilmCutSessionPolicyTest {
    @Test fun chooserRemainsDisabledInLabAndProductionUntilReapproved() {
        assertFalse(FILM_CUT_LAB_ENABLED)
        assertFalse(FILM_CUT_PRODUCTION_HOMOLOGATED)
        assertFalse(FILM_CUT_CHOOSER_ENABLED)
    }

    private val owner = FilmCutSessionOwner(1, 7, "tt1234567", "tt1234567", "request-1")
    private val timeline = FilmCutTimelineEvidence("tt1234567", "tt1234567", FilmCut.EXTENDED,
        infoHash = "a".repeat(40), fileIdx = 0, videoSize = 1000, durationMs = 7200000)

    @Test fun staleOwnerNeverMatches() {
        assertTrue(owner.isCurrent(owner.copy()))
        assertFalse(owner.isCurrent(owner.copy(profileId = 2)))
        assertFalse(owner.isCurrent(owner.copy(profileRevision = 8)))
        assertFalse(owner.isCurrent(owner.copy(videoId = "other")))
        assertFalse(owner.isCurrent(owner.copy(contentId = "other")))
        assertFalse(owner.isCurrent(owner.copy(requestId = "request-2")))
        assertFalse(owner.copy(requestId = "").isCurrent(owner.copy(requestId = "")))
    }

    @Test fun choiceRequiresOwnerLanguageAndExactCut() {
        val selection = FilmCutSessionSelection(owner, FilmCut.EXTENDED, "SUBTITLED")
        val extended = FilmCutEvidence(setOf(FilmCut.EXTENDED), false, false)
        assertTrue(selection.accepts(owner, "SUBTITLED", extended))
        assertFalse(selection.accepts(owner, "DUBBED", extended))
        assertFalse(selection.accepts(owner.copy(requestId = "stale"), "SUBTITLED", extended))
        assertFalse(selection.accepts(owner, "SUBTITLED", extended.copy(cuts = emptySet())))
        assertFalse(selection.accepts(owner, "SUBTITLED", extended.copy(ambiguous = true)))
    }

    @Test fun dubbedTracksDoNotMistakeExplicitEuropeanPortugueseForBrazilian() {
        fun accepts(vararg tags: String) = filmCutTracksMatch(PlaybackLanguageChoice.DUBBED,
            "en", tags.toSet(), emptySet())
        assertTrue(accepts("pt-BR"))
        assertTrue(accepts("pt_BR"))
        assertTrue(accepts("por"))
        assertFalse(accepts("pt-PT"))
        assertFalse(accepts("pt_PT", "en"))
        assertFalse(accepts("pt-AO"))
        assertTrue(accepts("pt-PT", "pt-BR"))
    }

    @Test fun fallbackCannotChangeKnownCutOrReuseUnprovenTimeline() {
        val extended = FilmCutEvidence(setOf(FilmCut.EXTENDED), false, false)
        val theatrical = extended.copy(cuts = setOf(FilmCut.THEATRICAL))
        val unknown = extended.copy(cuts = emptySet())
        assertTrue(FilmCutFallbackPolicy.permits(extended, extended))
        assertFalse(FilmCutFallbackPolicy.permits(extended, theatrical))
        assertFalse(FilmCutFallbackPolicy.permits(extended, unknown))
        assertFalse(FilmCutFallbackPolicy.permits(unknown, extended))
        assertFalse(FilmCutFallbackPolicy.permits(extended, extended.copy(ambiguous = true)))
        assertFalse(FilmCutFallbackPolicy.permits(extended, extended) { false })
        assertTrue(FilmCutFallbackPolicy.permits(extended, extended) { timeline.compatibleWith(timeline) })
        assertTrue(FilmCutFallbackPolicy.permits(unknown, unknown))
    }

    @Test fun editionAndFileBothNeedToMatch() {
        assertTrue(timeline.compatibleWith(timeline.copy(infoHash = "A".repeat(40))))
        assertFalse(timeline.compatibleWith(timeline.copy(cut = FilmCut.THEATRICAL)))
        assertFalse(timeline.compatibleWith(timeline.copy(videoId = "other")))
        assertFalse(timeline.compatibleWith(timeline.copy(fileIdx = 1)))
        assertFalse(timeline.compatibleWith(timeline.copy(infoHash = "b".repeat(40))))
        assertFalse(timeline.compatibleWith(timeline.copy(durationMs = 7200001)))
        assertFalse(timeline.compatibleWith(timeline.copy(videoSize = 2000)))
    }

    @Test fun durationAndCutAloneCannotAuthorizeResumeOrSubtitleReuse() {
        val unknown = timeline.copy(infoHash = null, fileIdx = null)
        assertFalse(unknown.compatibleWith(unknown))
        val incomplete = timeline.copy(fileIdx = null)
        assertFalse(incomplete.compatibleWith(incomplete))
        val file = unknown.copy(videoHash = "a".repeat(16))
        assertTrue(file.compatibleWith(file.copy()))
        assertFalse(file.compatibleWith(file.copy(videoSize = null)))
        assertFalse(file.copy(videoHash = "invalid").compatibleWith(file.copy(videoHash = "invalid")))
    }
}
