package com.nuvio.tv.core.tmdb

import com.nuvio.tv.domain.model.ContentType
import org.junit.Assert.*
import org.junit.Test

class ArtworkCandidatePolicyTest {
    @Test fun separatesMovieAndSeriesAndRejectsUnsupportedIdentity() {
        val movie = ArtworkTitleIdentity.create("42", ContentType.MOVIE)
        val tv = ArtworkTitleIdentity.create("42", ContentType.SERIES)
        assertNotEquals(movie, tv)
        assertEquals(tv, ArtworkTitleIdentity.create("42", ContentType.TV))
        assertNull(ArtworkTitleIdentity.create("42", ContentType.CHANNEL))
        assertNull(ArtworkTitleIdentity.create("tt42", ContentType.MOVIE))
        assertNull(ArtworkTitleIdentity.create("0", ContentType.MOVIE))
    }
    @Test fun brazilianTagIsNotInferredFromGenericPortuguese() {
        val rows = listOf(ArtworkRawImage("/pt.png", "pt", null), ArtworkRawImage("/br.png", "pt", "BR"),
            ArtworkRawImage("/portugal.png", "pt", "PT"), ArtworkRawImage("/original.png", "en", null))
        val selected = ArtworkCandidatePolicy.select(ArtworkKind.LOGO, rows, "pt-BR", "en")
        assertEquals(listOf("pt-br", "en", "pt", "pt-pt"), selected.map { it.language })
    }
    @Test fun pathValidationAndDedupKeepOnlyTmdbRelativeImages() {
        val rows = listOf(ArtworkRawImage("/good.jpg", null, null), ArtworkRawImage("/good.jpg", "pt", "BR"),
            ArtworkRawImage("https://evil.example/img.jpg", null, null), ArtworkRawImage("/../bad.jpg", null, null),
            ArtworkRawImage("/test.svg", null, null), ArtworkRawImage("/bad.jpg?x=1", null, null))
        val selected = ArtworkCandidatePolicy.select(ArtworkKind.POSTER, rows, "pt-BR", null)
        assertEquals(1, selected.size)
        assertEquals("pt-br", selected.single().language)
        assertEquals("https://image.tmdb.org/t/p/w500/good.jpg", selected.single().previewUrl)
    }
    @Test fun limitsPerKindAndKeepsStableOrder() {
        val rows = (1..100).map { ArtworkRawImage("/image$it.jpg", null, null) }
        val selected = ArtworkCandidatePolicy.select(ArtworkKind.BACKDROP, rows, "pt-BR", null)
        assertEquals(60, selected.size)
        assertEquals("/image1.jpg", selected.first().path)
        assertEquals("/image60.jpg", selected.last().path)
        assertEquals("https://image.tmdb.org/t/p/w780/image1.jpg", selected.first().previewUrl)
    }
    @Test fun languageRequestIsBoundedAndDeduplicated() {
        assertEquals("pt-br,pt,en,null", ArtworkCandidatePolicy.requestLanguages("pt_BR", "pt"))
        assertEquals("en,null", ArtworkCandidatePolicy.requestLanguages("bad,all", null))
    }
    @Test fun noArtworkIsAValidEmptyResult() {
        assertTrue(ArtworkCandidatePolicy.select(ArtworkKind.LOGO, emptyList(), "pt-BR", null).isEmpty())
    }
}
