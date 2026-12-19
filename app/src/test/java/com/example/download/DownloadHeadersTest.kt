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
}
