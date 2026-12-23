package com.nuvio.tv.data.trailer

import org.junit.Assert.*
import org.junit.Test

class OfficialTrailerEmbedTest {
    @Test fun officialDocumentKeepsControlsAndAppOrigin() {
        val document = requireNotNull(OfficialTrailerEmbed.document("abcdefghijk", "com.danplus.shield", true))
        assertTrue(document.contains("https://www.youtube.com/iframe_api"))
        assertTrue(document.contains("autoplay:1"))
        assertTrue(document.contains("playsinline:1"))
        assertTrue(document.contains("controls:1"))
        assertTrue(document.contains("rel:0"))
        assertTrue(document.contains("hl:'pt-BR'"))
        assertTrue(document.contains("enablejsapi:1"))
        assertTrue(document.contains("origin:'https://com.danplus.shield'"))
        assertTrue(document.contains("event.target.mute();"))
        assertTrue(document.contains("onAutoplayBlocked"))
        assertNull(OfficialTrailerEmbed.document("bad?x=1", "com.danplus.shield", false))
        assertNull(OfficialTrailerEmbed.document("abcdefghijk", "bad/package", false))
    }

    @Test fun autoplayRequiresMoreThanHalfAndMinimumDimensions() {
        assertTrue(OfficialTrailerEmbed.visible(800, 400, 800, 201, 200))
        assertFalse(OfficialTrailerEmbed.visible(800, 400, 800, 200, 200))
        assertFalse(OfficialTrailerEmbed.visible(800, 400, 800, 199, 200))
        assertFalse(OfficialTrailerEmbed.visible(199, 400, 199, 400, 200))
    }
}
