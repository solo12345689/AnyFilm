package com.example.download

import com.example.data.network.MovieBoxWebContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadHeadersTest {

    @Test
    fun mediaCookieCarriesRefererOriginAndMovieBoxUa() {
        val headers = DownloadHeaders.build(
            cookies = MovieBoxWebContract.MEDIA_COOKIE,
            defaultUserAgent = DownloadHeaders.defaultUserAgent("https://bcdn.example/1080.mp4")
        )
        assertEquals("https://movieboxhd.net/", headers["Referer"])
        assertEquals("https://movieboxhd.net", headers["Origin"])
        assertEquals(DownloadHeaders.MOVIEBOX_UA, headers["User-Agent"])
        assertFalse(headers.containsKey("Cookie"))
    }

    @Test
    fun ordinaryCookiesStayInCookieHeaderAndExplicitPairsOverrideDefaults() {
        val headers = DownloadHeaders.build(
            cookies = "session=abc; User-Agent=Custom/1.0; Referer=https://ref.example/; Origin=https://origin.example; theme=dark",
            defaultUserAgent = DownloadHeaders.MOVIEBOX_UA
        )
        assertEquals("Custom/1.0", headers["User-Agent"])
        assertEquals("https://ref.example/", headers["Referer"])
        assertEquals("https://origin.example", headers["Origin"])
        assertEquals("session=abc; theme=dark", headers["Cookie"])
    }

    @Test
    fun anifamHostsUseOkHttpUserAgent() {
        assertTrue(DownloadHeaders.isAniFamUrl("https://anifam.example/m3u8"))
        assertEquals(DownloadHeaders.ANIFAM_UA, DownloadHeaders.defaultUserAgent("https://megaplay.buzz/x.m3u8"))
        assertEquals(DownloadHeaders.MOVIEBOX_UA, DownloadHeaders.defaultUserAgent("https://bcdn.example/a.mp4"))
    }

    @Test
    fun playbackAndDownloadsShareTheAnyFilmAniFamHostHeaders() {
        val megaPlay = DownloadHeaders.buildForStream(
            url = "https://shiora.example/movie/index.m3u8",
            cookies = "",
            isAniFam = true
        )
        assertEquals(DownloadHeaders.ANIFAM_UA, megaPlay["User-Agent"])
        assertEquals("https://megaplay.buzz/", megaPlay["Referer"])
        assertEquals("https://megaplay.buzz", megaPlay["Origin"])

        val zoko = DownloadHeaders.buildForStream(
            url = "https://zokoanime.video/movie/index.m3u8",
            cookies = "",
            isAniFam = true
        )
        assertEquals("https://zokoanime.video/", zoko["Referer"])
    }

    @Test
    fun providerSuppliedMediaHeadersOverrideAnyFilmDefaults() {
        val headers = DownloadHeaders.buildForStream(
            url = "https://shiora.example/movie/index.m3u8",
            cookies = "Referer=https://provider.example/; Origin=https://provider.example; session=abc",
            isAniFam = true
        )
        assertEquals("https://provider.example/", headers["Referer"])
        assertEquals("https://provider.example", headers["Origin"])
        assertEquals("session=abc", headers["Cookie"])
    }

    @Test
    fun castleSourcesUseTheirOriginalUserAgent() {
        val headers = DownloadHeaders.buildForStream(
            url = "https://fcxmb.com/movie/index.m3u8",
            cookies = "",
            isCastle = true
        )
        assertEquals(DownloadHeaders.CASTLE_UA, headers["User-Agent"])
    }

    @Test
    fun providerUserAgentKeepsEmbeddedSemicolons() {
        val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
        val headers = DownloadHeaders.buildForStream(
            url = "https://shiora.example/movie/index.m3u8",
            cookies = "User-Agent=$userAgent; Referer=https://megaplay.buzz/; Origin=https://megaplay.buzz",
            isAniFam = true
        )
        assertEquals(userAgent, headers["User-Agent"])
        assertEquals("https://megaplay.buzz/", headers["Referer"])
        assertEquals("https://megaplay.buzz", headers["Origin"])
        assertFalse(headers.containsKey("Cookie"))
    }

    @Test
    fun existingProviderStreamsAreRoutedByTheirActualMediaType() {
        assertTrue(DownloadHeaders.isHlsStream("https://moviebox.example/title/index.m3u8"))
        assertTrue(DownloadHeaders.isHlsStream("https://fcxmb.com/title/video", isCastle = true))
        assertTrue(DownloadHeaders.isHlsStream("https://megaplay.buzz/title/video", isAniFam = true))
        assertFalse(DownloadHeaders.isHlsStream("https://megaplay.buzz/title/video.mp4", isAniFam = true))
        assertFalse(DownloadHeaders.isHlsStream("https://fcxmb.com/title/video.mp4", isCastle = true))
        assertFalse(DownloadHeaders.isHlsStream("https://moviebox.example/title/video.mp4?token=abc"))
    }
}
