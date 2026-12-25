package com.example.data.castle

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class CastleAudioTest {
    private val tracks = JSONArray("""[
        {"languageId":1018,"languageName":"Hindi","abbreviate":"hin","index":0},
        {"languageId":1039,"languageName":"Malayalam","abbreviate":"mal","index":1}
    ]""")
    private val malayalam = requireNotNull(CastleAudio.resolve(tracks, "1039"))

    @Test fun downloadAndPlaybackResolveTheSameEpisodeLanguage() {
        assertEquals("1039", malayalam.id)
        assertEquals("ml", malayalam.language)
        assertEquals(malayalam, CastleAudio.resolve(tracks, "Malayalam"))
        assertEquals(malayalam, CastleAudio.resolve(tracks, "MAL"))
        assertEquals("1039", CastleAudio.resolve(null, "Malayalam")?.id)
    }

    @Test fun sameVideoCanRouteDifferentEmbeddedAudio() {
        val pmt = listOf("hin", "mal")
        assertEquals(0, CastleAudio.resolve(tracks, "1018")?.choose(pmt))
        assertEquals(1, malayalam.choose(pmt))
        assertEquals(0, malayalam.choose(listOf("ml-IN", "hi")))
    }

    @Test fun noDefaultWhenRequestedLanguageIsMissing() {
        assertNull(CastleAudio.resolve(tracks, "Tamil"))
        assertNull(CastleAudio.resolve(null, "invalid"))
        assertNull(malayalam.choose(listOf("hin")))
        assertNull(malayalam.choose(listOf(null)))
        assertNull(malayalam.choose(listOf("ta", "hi")))
        assertNull(malayalam.choose(emptyList()))
    }

    @Test fun untaggedTracksUseCompleteMapWithoutRenumberingUnsupportedPids() {
        assertEquals(1, malayalam.choose(listOf(null, "und")) { it == 1 })
        assertNull(malayalam.choose(listOf("hi", "ml")) { it == 0 })
        assertNull(malayalam.choose(listOf(null, null, null)))
        tracks.getJSONObject(0).put("index", 1)
        tracks.getJSONObject(1).put("index", 2)
        assertEquals(1, CastleAudio.resolve(tracks, "1039")?.choose(listOf(null, null)))
        tracks.getJSONObject(1).put("index", 1)
        assertNull(CastleAudio.resolve(tracks, "1039")?.choose(listOf(null, null)))
    }

    @Test fun individualAndSeparateSourcesRejectConflictingAudio() {
        tracks.getJSONObject(1).put("existIndividualVideo", true)
        val individual = requireNotNull(CastleAudio.resolve(tracks, "1039"))
        assertEquals(0, individual.choose(listOf(null)))
        assertNull(individual.choose(listOf("hi")))
        tracks.getJSONObject(1).put("audioUrl", "https://example.test/ml.m3u8")
        val external = requireNotNull(CastleAudio.resolve(tracks, "1039"))
        assertEquals("https://example.test/ml.m3u8", external.audioUrl)
        assertNull(external.choose(listOf("Hindi")))
        tracks.getJSONObject(1).put("audioUrl", "file:///bad")
        assertNull(CastleAudio.resolve(tracks, "1039")?.audioUrl)
    }
}
