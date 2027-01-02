package com.nuvio.tv.core.danexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePlayPayloadParserTest {
    @Test
    fun `valid movie payload parses cleanly with autoPlay default`() {
        val cmd = RemotePlayPayloadParser.parse(
            """{"mediaId":"tt2395427","mediaType":"movie","title":"Vingadores: Era de Ultron"}"""
        )
        assertNotNull(cmd)
        assertEquals("tt2395427", cmd!!.mediaId)
        assertEquals("movie", cmd.mediaType)
        assertEquals("Vingadores: Era de Ultron", cmd.title)
        assertTrue(cmd.autoPlay)
        assertNull(cmd.season)
        assertNull(cmd.episode)
    }

    @Test
    fun `valid series payload keeps season and episode and respects autoPlay false`() {
        val cmd = RemotePlayPayloadParser.parse(
            """{"mediaId":"tmdb:62560","mediaType":"tv","title":"Mr. Robot","season":1,"episode":5,"autoPlay":false}"""
        )
        assertNotNull(cmd)
        assertEquals("tmdb:62560", cmd!!.mediaId)
        assertEquals("series", cmd.mediaType)
        assertEquals(1, cmd.season)
        assertEquals(5, cmd.episode)
        assertFalse(cmd.autoPlay)
    }

    @Test
    fun `invalid ids types and oversized payloads are rejected`() {
        assertNull(RemotePlayPayloadParser.parse("""{"mediaId":"javascript:alert(1)","mediaType":"movie"}"""))
        assertNull(RemotePlayPayloadParser.parse("""{"mediaId":"tt1234567","mediaType":"podcast"}"""))
        assertNull(RemotePlayPayloadParser.parse("""{"mediaId":"","mediaType":"movie"}"""))
        assertNull(RemotePlayPayloadParser.parse("x".repeat(2050)))
    }
}
