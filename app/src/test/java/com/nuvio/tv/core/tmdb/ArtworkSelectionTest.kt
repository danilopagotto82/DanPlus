package com.nuvio.tv.core.tmdb

import com.nuvio.tv.domain.model.ContentType
import org.junit.Assert.*
import org.junit.Test

class ArtworkSelectionTest {
    @Test fun combinedPreviewUsesEachChoiceIndependently() {
        val original = "https://original.invalid/image.jpg"
        val draft = ArtworkSelection().withPath(ArtworkKind.POSTER, "/poster.jpg")
            .withPath(ArtworkKind.LOGO, "/logo.png")
        assertEquals("https://image.tmdb.org/t/p/w500/poster.jpg", draft.preview(ArtworkKind.POSTER, original))
        assertEquals("https://image.tmdb.org/t/p/w500/logo.png", draft.preview(ArtworkKind.LOGO, original))
        assertEquals(original, draft.preview(ArtworkKind.BACKDROP, original))
    }
    @Test fun fullBackdropUsesDeviceSizeAndSafeFallback() {
        val art = ArtworkSelection(backdrop = "/back.jpg")
        assertEquals("https://image.tmdb.org/t/p/original/back.jpg", art.fullBackdrop(null, "original"))
        assertEquals("https://image.tmdb.org/t/p/w1280/back.jpg", art.fullBackdrop(null, "invalid"))
        assertEquals("original", ArtworkSelection().fullBackdrop("original", "w1280"))
    }
    @Test fun resetOneKeepsOtherChoicesAndResetAllUsesOriginal() {
        val both = ArtworkSelection("/poster.jpg", "/back.jpg", "/logo.png")
        val reset = both.withPath(ArtworkKind.POSTER, null)
        assertEquals(ArtworkSelection(null, "/back.jpg", "/logo.png"), reset)
        for (kind in ArtworkKind.entries) assertEquals("original", ArtworkSelection().preview(kind, "original"))
    }
    @Test fun restoredUntrustedPathsAreIgnored() {
        val raw = ArtworkSelection("https://other.invalid/a.jpg", "/valid.jpg", "/../bad.png")
        assertEquals(ArtworkSelection(null, "/valid.jpg", null), raw.sanitized())
        assertNull(raw.preview(ArtworkKind.POSTER, null))
    }
    @Test fun identityAndKindHaveSeparateKeys() {
        val movie = requireNotNull(ArtworkTitleIdentity.create("42", ContentType.MOVIE))
        val tv = requireNotNull(ArtworkTitleIdentity.create("42", ContentType.SERIES))
        val keys = listOf(movie, tv).flatMap { id -> ArtworkKind.entries.map { ArtworkSelection.key(id, it) } }
        assertEquals(6, keys.toSet().size)
        assertEquals("movie_42_poster", ArtworkSelection.key(movie, ArtworkKind.POSTER))
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsInvalidChoice() {
        ArtworkSelection().withPath(ArtworkKind.LOGO, "/bad.svg")
    }
    @Test fun collectionSignatureArtworkDoesNotGetOverwrittenByPersonalTitleArt() {
        val personal=ArtworkSelection(backdrop="/back.jpg",logo="/logo.png")
        assertEquals("theme",personal.collectionBackdrop("theme","original"))
        assertEquals(personal.preview(ArtworkKind.BACKDROP,"original"),personal.collectionBackdrop(null,"original"))
        assertEquals("original",ArtworkSelection().collectionBackdrop(null,"original"))
        assertEquals("original",ArtworkSelection(backdrop="/../invalid.jpg").collectionBackdrop(null,"original"))
        assertEquals("theme",personal.withPath(ArtworkKind.BACKDROP,null).collectionBackdrop("theme","original"))
    }
}
