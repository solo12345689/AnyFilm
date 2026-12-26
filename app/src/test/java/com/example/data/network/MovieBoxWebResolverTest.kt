package com.example.data.network

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieBoxWebResolverTest {

    private val placeholder = "https://macdn.aoneroom.com/other/2026/09/04/b164fbfb4347792950bdfbfb563d39d9.mp4"

    private fun play(streams: String, extra: String = ""): JSONObject = JSONObject(
        """
        {
          "code": 0,
          "message": "ok",
          "data": {
            "hasResource": true,
            "limited": false,
            "vipLocked": false,
            "streams": [$streams]
            $extra
          }
        }
        """.trimIndent()
    )

    @Test
    fun fullStreamsWinOverPlaceholderPreview() {
        val json = play(
            """
            {"format":"MP4","id":"1","url":"$placeholder","resolutions":"480,720,1080","size":"824720","duration":23,"codecName":"hevc","vipLocked":false},
            {"format":"MP4","id":"222","url":"https://bcdn.example/480.mp4","resolutions":"480","size":"159393972","duration":2376,"codecName":"h264","vipLocked":false},
            {"format":"MP4","id":"333","url":"https://bcdn.example/1080.mp4","resolutions":"1080","size":"967294189","duration":2376,"codecName":"h264","vipLocked":false}
            """
        )
        val result = MovieBoxWebContract.parsePlay(json)
        assertFalse(result.restricted)
        assertEquals(listOf("1080p", "480p"), result.streams.map { it.quality })
        assertEquals("333", result.streams.first().id)
        assertEquals("https://bcdn.example/1080.mp4", result.streams.first().url)
        assertTrue(result.streams.none { MovieBoxWebContract.isPlaceholderUrl(it.url) })
    }

    @Test
    fun previewOnlyReturnsNoFullSource() {
        val json = play(
            """{"format":"MP4","id":"1","url":"$placeholder","resolutions":"1080,720,480","size":"824720","duration":23,"codecName":"hevc","vipLocked":false}"""
        )
        val result = MovieBoxWebContract.parsePlay(json)
        assertTrue(result.streams.isEmpty())
        assertFalse(result.restricted)
    }

    @Test
    fun fullLengthStreamOnMacdnHostIsNotRejectedByHostnameAlone() {
        val url = "https://macdn.aoneroom.com/media/full-length-feature-film-1080.mp4"
        val json = play(
            """{"format":"MP4","id":"444","url":"$url","resolutions":"1080","duration":7200,"codecName":"h264","vipLocked":false}"""
        )

        val result = MovieBoxWebContract.parsePlay(json)

        assertEquals(listOf(url), result.streams.map { it.url })
        assertFalse(MovieBoxWebContract.isPlaceholderUrl(url))
    }

    @Test
    fun knownPlaceholderSignaturesAreRejectedButCdnHostnameIsNot() {
        assertTrue(
            MovieBoxWebContract.isPlaceholderUrl(
                "https://macdn.aoneroom.com/other/2026/09/04/b164fbfb4347792950bdfbfb563d39d9.mp4"
            )
        )
        assertTrue(MovieBoxWebContract.isPlaceholderUrl("https://cdn.example/video/notice.mp4"))
        assertFalse(
            MovieBoxWebContract.isPlaceholderUrl(
                "https://macdn.aoneroom.com/media/full-length-feature-film-1080.mp4"
            )
        )
    }

    @Test
    fun restrictedAndLockedFlagsReturnNoSource() {
        val limited = JSONObject("""{"code":0,"data":{"hasResource":true,"limited":true,"vipLocked":false,"streams":[]}}""")
        assertTrue(MovieBoxWebContract.parsePlay(limited).restricted)
        assertTrue(MovieBoxWebContract.parsePlay(limited).streams.isEmpty())

        val locked = JSONObject(
            """{"code":0,"data":{"hasResource":true,"streams":[{"url":"https://bcdn.example/a.mp4","vipLocked":true,"resolutions":"1080"}]}}"""
        )
        assertTrue(MovieBoxWebContract.parsePlay(locked).streams.isEmpty())
    }

    @Test
    fun malformedAndUnsupportedResponsesReturnEmpty() {
        assertTrue(MovieBoxWebContract.parsePlay(JSONObject("{}")).streams.isEmpty())
        assertTrue(MovieBoxWebContract.parsePlay(JSONObject("""{"code":0,"data":{"streams":"broken"}}""")).streams.isEmpty())
        assertTrue(
            MovieBoxWebContract.parsePlay(JSONObject("""{"code":0,"data":{"hasResource":false,"streams":[]}}"""))
                .streams.isEmpty()
        )
        val unsupported = play(
            """
            {"url":"http://insecure.example/a.mp4","resolutions":"1080"},
            {"url":"file:///bad.mp4","resolutions":"1080"},
            {"url":"https://bcdn.example/drm.mp4","resolutions":"1080","drm":{"scheme":"widevine"}},
            {"url":"https://bcdn.example/av1.mp4","resolutions":"1080","codecName":"av1"},
            {"url":"https://bcdn.example/good.mp4","resolutions":"720","codecName":"h264"}
            """
        ).let { MovieBoxWebContract.parsePlay(it) }
        assertEquals(listOf("https://bcdn.example/good.mp4"), unsupported.streams.map { it.url })
    }

    @Test
    fun episodeMismatchStreamsAreRejected() {
        val json = play(
            """
            {"url":"https://bcdn.example/s1e1.mp4","resolutions":"1080","se":1,"ep":1},
            {"url":"https://bcdn.example/s1e2.mp4","resolutions":"1080","se":1,"ep":2}
            """
        )
        val result = MovieBoxWebContract.parsePlay(json, season = 1, episode = 2)
        assertEquals(listOf("https://bcdn.example/s1e2.mp4"), result.streams.map { it.url })
    }

    @Test
    fun playAndCaptionPathsCarryExactSelection() {
        val playPath = MovieBoxWebContract.buildPlayPath("123", 2, 5, "demo-show-AbC_9")
        assertTrue(playPath.startsWith("/wefeed-h5api-bff/subject/play?"))
        assertTrue(playPath.contains("subjectId=123"))
        assertTrue(playPath.contains("&se=2&ep=5&"))
        assertTrue(playPath.contains("detailPath=demo-show-AbC_9"))
        assertTrue(playPath.contains("streamSignType=1"))
        assertFalse(playPath.contains("host="))

        val captionPath = MovieBoxWebContract.buildCaptionPath("123", "987654")
        assertEquals("/wefeed-h5api-bff/subject/caption?subjectId=123&id=987654", captionPath)
    }

    @Test
    fun captionsAreParsedFilteredAndDeduped() {
        val json = JSONObject(
            """
            {"code":0,"data":{"captions":[
              {"lan":"ar","lanName":"Arabic","url":"https://cacdn.example/ar.srt"},
              {"lan":"en","lanName":"English","url":"https://cacdn.example/en.srt"},
              {"lan":"en","lanName":"English","url":"https://cacdn.example/en.srt"},
              {"lan":"xx","lanName":"Broken","url":"http://insecure.example/no.srt"},
              {"lan":"yy","url":"file:///no.srt"}
            ]}}
            """
        )
        val captions = MovieBoxWebContract.parseCaptions(json)
        assertEquals(listOf("ar", "en"), captions.map { it.lan })
        assertEquals("English", captions[1].lanName)
    }

    @Test
    fun detailPathUsesOnlySafeProviderPathSegment() {
        assertEquals(
            "call-me-bae-hindi-Ig3hyhM07l4",
            MovieBoxWebContract.detailPathFromDetailUrl("https://movie-box.co/detail/call-me-bae-hindi-Ig3hyhM07l4")
        )
        assertEquals("bare-path_1", MovieBoxWebContract.detailPathFromDetailUrl("bare-path_1"))
        assertNull(MovieBoxWebContract.detailPathFromDetailUrl("https://movie-box.co/detail/../escape"))
        assertNull(MovieBoxWebContract.detailPathFromDetailUrl("https://movie-box.co/detail/bad path"))
        assertNull(MovieBoxWebContract.detailPathFromDetailUrl(null))
    }

    @Test
    fun webSearchFindsDetailPathWhenMobileDetailUrlIsMissing() {
        val response = JSONObject(
            """{"code":0,"data":{"items":[
              {"subjectId":"111","title":"Spider-Man: Brand New Day","detailPath":"spider-man-brand-new-day-Aea8ARY1bb7"},
              {"subjectId":"222","title":"Spider-Man: Brand New Day[Hindi]","detailPath":"spider-man-brand-new-day-hindi-OV0l2RIYTr8"}
            ]}}"""
        )
        assertEquals(
            "spider-man-brand-new-day-hindi-OV0l2RIYTr8",
            MovieBoxWebContract.detailPathForSubject(response, "222")
        )
        assertEquals(
            "spider-man-brand-new-day-Aea8ARY1bb7",
            MovieBoxWebContract.detailPathForSubject(response, "111")
        )
        assertNull(MovieBoxWebContract.detailPathForSubject(response, "999"))
        assertNull(MovieBoxWebContract.detailPathForSubject(JSONObject("{\"code\":0}"), "111"))
    }

    @Test
    fun searchKeywordsUseExactTitleThenTagStrippedTitle() {
        assertEquals(
            listOf("Spider-Man: Brand New Day[Hindi]", "Spider-Man: Brand New Day"),
            MovieBoxWebContract.searchKeywords("Spider-Man: Brand New Day[Hindi]")
        )
        assertEquals(
            listOf("Spider-Man: Brand New Day"),
            MovieBoxWebContract.searchKeywords("Spider-Man: Brand New Day")
        )
        assertTrue(MovieBoxWebContract.searchKeywords("   ").isEmpty())
        val body = JSONObject(MovieBoxWebContract.buildSearchBody("Spider-Man: Brand New Day"))
        assertEquals("Spider-Man: Brand New Day", body.getString("keyword"))
        assertEquals(24, body.getInt("perPage"))
    }

    @Test
    fun mediaCookieCarriesTheRequiredRefererAndWebTokenIsStable() {
        assertTrue(MovieBoxWebContract.MEDIA_COOKIE.contains("Referer=https://movieboxhd.net/"))
        assertTrue(MovieBoxWebContract.MEDIA_COOKIE.contains("Origin=https://movieboxhd.net"))
        val token = MovieBoxWebContract.webClientToken(1_700_000_000_000L)
        assertTrue(token.startsWith("1700000000,"))
        assertEquals(token, MovieBoxWebContract.webClientToken(1_700_000_000_999L))
    }
}
