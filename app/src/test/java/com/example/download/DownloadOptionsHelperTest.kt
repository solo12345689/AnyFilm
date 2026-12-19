package com.example.download

import com.example.data.model.StreamItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadOptionsHelperTest {

    @Test
    fun `qualityRank sorts standard labels descending`() {
        val sorted = listOf("360p", "1080p", "4K", "720p", "480p", "Auto")
            .sortedByDescending { DownloadOptionsHelper.qualityRank(it) }
        assertEquals(listOf("4K", "1080p", "720p", "480p", "360p", "Auto"), sorted)
    }

    @Test
    fun `selectStream handles exact, lower fallback, and highest fallback`() {
        val streams = listOf(
            StreamItem("1080p", "https://example.com/1080.mp4"),
            StreamItem("480p", "https://example.com/480.mp4"),
            StreamItem("360p", "https://example.com/360.mp4")
        )
        assertEquals("480p", DownloadOptionsHelper.selectStream(streams, "480p", QualityFallback.EXACT)?.quality)
        assertEquals("480p", DownloadOptionsHelper.selectStream(streams, "720p", QualityFallback.LOWER)?.quality)
        assertEquals("1080p", DownloadOptionsHelper.selectStream(streams, "720p", QualityFallback.HIGHEST)?.quality)
    }

    @Test
    fun `matchesSubtitleLanguage is case-insensitive and trimmed`() {
        assertTrue(DownloadOptionsHelper.matchesSubtitleLanguage(" english ", setOf("English", "Hindi")))
        assertFalse(DownloadOptionsHelper.matchesSubtitleLanguage("Spanish", setOf("English", "Hindi")))
    }

    @Test
    fun `parseDurationMinutes handles MovieBox formats`() {
        assertEquals(145, DownloadOptionsHelper.parseDurationMinutes("145 min"))
        assertEquals(92, DownloadOptionsHelper.parseDurationMinutes("92"))
        assertEquals(null, DownloadOptionsHelper.parseDurationMinutes("Not available"))
    }
}
