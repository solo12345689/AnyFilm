package com.example.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayableStreamSelectorTest {

    @Test
    fun `highest quality skips provider placeholder URLs`() {
        val streams = listOf(
            StreamItem("2160p", "https://macdn.aoneroom.com/other/2026/09/04/b164fbfb4347792950bdfbfb563d39d9.mp4"),
            StreamItem("1080p", "https://macdn.aoneroom.com/other/2026/09/05/movie-1080.mp4"),
            StreamItem("720p", "https://macdn.aoneroom.com/other/2026/09/05/movie-720.mp4")
        )

        assertEquals("1080p", PlayableStreamSelector.highestQuality(streams)?.quality)
    }

    @Test
    fun `requested quality falls back to a playable variant`() {
        val streams = listOf(
            StreamItem("1080p", "https://macdn.aoneroom.com/other/2026/09/04/b164fbfb4347792950bdfbfb563d39d9.mp4"),
            StreamItem("720p", "https://macdn.aoneroom.com/other/2026/09/05/movie-720.mp4")
        )

        assertEquals("720p", PlayableStreamSelector.select(streams, "1080p")?.quality)
    }

    @Test
    fun `empty and non HTTP URLs are not playable`() {
        assertFalse(PlayableStreamSelector.isPlayableUrl(""))
        assertFalse(PlayableStreamSelector.isPlayableUrl("not-a-url"))
        assertFalse(PlayableStreamSelector.isPlayableUrl("hls_text:subtitle"))
        assertNull(PlayableStreamSelector.select(emptyList(), "1080p"))
    }

    @Test
    fun `auto prefers an explicit adaptive stream but rejects placeholders`() {
        val streams = listOf(
            StreamItem("Auto", "https://macdn.aoneroom.com/other/2026/09/04/b164fbfb4347792950bdfbfb563d39d9.mp4"),
            StreamItem("720p", "https://macdn.aoneroom.com/other/2026/09/05/movie-720.m3u8"),
            StreamItem("480p", "https://macdn.aoneroom.com/other/2026/09/05/movie-480.mp4")
        )

        assertEquals("720p", PlayableStreamSelector.select(streams, "Auto")?.quality)
        assertTrue(PlayableStreamSelector.isPlayableUrl("https://macdn.aoneroom.com/other/2026/09/05/movie-720.m3u8"))
    }

    @Test
    fun `real macdn CDN URLs are not rejected by hostname alone`() {
        assertTrue(
            PlayableStreamSelector.isPlayableUrl(
                "https://macdn.aoneroom.com/other/2026/09/05/movie-stream.m3u8"
            )
        )
        assertFalse(
            PlayableStreamSelector.isPlayableUrl(
                "https://macdn.aoneroom.com/other/2026/09/04/b164fbfb4347792950bdfbfb563d39d9.mp4"
            )
        )
    }
}
