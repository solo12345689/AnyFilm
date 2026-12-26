package com.example.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HlsPlaylistParserTest {

    @Test
    fun `parses quoted initialization map before media segments`() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="720@0"
            #EXTINF:4.0,
            seg-001.m4s
            #EXTINF:4.0,
            seg-002.m4s
            #EXT-X-ENDLIST
        """.trimIndent()

        assertEquals("init.mp4", HlsPlaylistParser.parseInitializationSegment(playlist))
        assertEquals(listOf("seg-001.m4s", "seg-002.m4s"), HlsPlaylistParser.parseSegments(playlist))
    }

    @Test
    fun `parses unquoted initialization map URI`() {
        val playlist = """
            #EXTM3U
            #EXT-X-MAP:URI=init.mp4
            seg-001.m4s
        """.trimIndent()

        assertEquals("init.mp4", HlsPlaylistParser.parseInitializationSegment(playlist))
    }

    @Test
    fun `returns null when playlist has no initialization map`() {
        val playlist = """
            #EXTM3U
            #EXTINF:4.0,
            seg-001.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        assertNull(HlsPlaylistParser.parseInitializationSegment(playlist))
    }
}
