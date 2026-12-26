package com.example.download

import com.example.data.network.MovieBoxPlayV2Client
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
    fun playV2MediaCookieAndSemicolonUserAgentPreserveHeadersAndMbToken() {
        val playV2Headers = DownloadHeaders.build(
            cookies = "${MovieBoxPlayV2Client.PLAY_V2_MEDIA_COOKIE};X-MB-Token=Edge-Cache-Cookie=urlprefix=abc:sign=def:t=123",
            defaultUserAgent = DownloadHeaders.MOVIEBOX_UA
        )
        assertEquals("https://officialmoviebox.com/", playV2Headers["Referer"])
        assertEquals("https://officialmoviebox.com", playV2Headers["Origin"])
        assertEquals("Edge-Cache-Cookie=urlprefix=abc:sign=def:t=123", playV2Headers["X-MB-Token"])
        assertEquals(DownloadHeaders.MOVIEBOX_UA, playV2Headers["User-Agent"])
        assertFalse(playV2Headers.containsKey("Cookie"))

        val uaWithSemicolon = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
        val complexHeaders = DownloadHeaders.build(
            cookies = "session=abc; User-Agent=$uaWithSemicolon; Referer=https://officialmoviebox.com/; X-MB-Token=Edge-Cache-Cookie=xyz",
            defaultUserAgent = DownloadHeaders.MOVIEBOX_UA
        )
        assertEquals(uaWithSemicolon, complexHeaders["User-Agent"])
        assertEquals("https://officialmoviebox.com/", complexHeaders["Referer"])
        assertEquals("Edge-Cache-Cookie=xyz", complexHeaders["X-MB-Token"])
        assertEquals("session=abc", complexHeaders["Cookie"])
    }
}
