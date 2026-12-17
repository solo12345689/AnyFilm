package com.example.data.network

import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicHomeSection
import com.example.data.model.MusicLyrics
import com.example.data.model.MusicMoodCategory
import com.example.data.model.MusicPlaylist
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object YtMusicNetworkClient {
    private const val WEB_REMIX_VERSION = "1.20261208.11.00"
    private const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedVisitorData: String? = null

    private fun ensureVisitorData(): String {
        cachedVisitorData?.let { return it }
        return try {
            val req = Request.Builder()
                .url("https://music.youtube.com/")
                .header("User-Agent", WEB_UA)
                .header("Cookie", "SOCS=CAI; CONSENT=YES+1")
                .build()
            client.newCall(req).execute().use { resp ->
                val html = resp.body?.string() ?: ""
                val match = Regex(""""VISITOR_DATA":"([^"]+)"""").find(html)
                val vd = match?.groupValues?.getOrNull(1) ?: ""
                if (vd.isNotBlank()) cachedVisitorData = vd
                vd
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun webRemixContext(visitorData: String): JSONObject {
        val clientObj = JSONObject()
            .put("hl", "en")
            .put("gl", "IN")
            .put("clientName", "WEB_REMIX")
            .put("clientVersion", WEB_REMIX_VERSION)
        if (visitorData.isNotBlank()) clientObj.put("visitorData", visitorData)
        return JSONObject().put("client", clientObj)
    }

    private fun postWebRemix(endpoint: String, payload: JSONObject): JSONObject? {
        val vd = ensureVisitorData()
        payload.put("context", webRemixContext(vd))
        val req = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .header("User-Agent", WEB_UA)
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", WEB_REMIX_VERSION)
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string() ?: return null
            JSONObject(body)
        }
    }

    private fun extractRunsText(obj: JSONObject?): String {
        if (obj == null) return ""
        val runs = obj.optJSONArray("runs") ?: return obj.optString("simpleText", "")
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            sb.append(runs.optJSONObject(i)?.optString("text", "") ?: "")
        }
        return sb.toString()
    }

    private fun extractBestThumb(thumbObj: JSONObject?): String {
        val arr = thumbObj?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")
            ?.optJSONArray("thumbnails")
            ?: thumbObj?.optJSONArray("thumbnails")
            ?: return ""
        if (arr.length() == 0) return ""
        return arr.optJSONObject(arr.length() - 1)?.optString("url", "") ?: ""
    }

    private fun parseDurationSec(text: String): Long {
        val parts = text.trim().split(":").mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0L
        }
    }

    private fun parseResponsiveListItem(renderer: JSONObject): MusicBrowseItem? {
        val videoId = renderer.optJSONObject("playlistItemData")?.optString("videoId", "")
            ?.takeIf { it.isNotBlank() }
            ?: renderer.optJSONObject("overlay")
                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("musicPlayButtonRenderer")
                ?.optJSONObject("playNavigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId", "")
                ?.takeIf { it.isNotBlank() }

        val flexCols = renderer.optJSONArray("flexColumns") ?: JSONArray()
        val title = flexCols.optJSONObject(0)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.let(::extractRunsText)
            ?.takeIf { it.isNotBlank() } ?: return null

        val subtitle = flexCols.optJSONObject(1)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.let(::extractRunsText) ?: ""

        val thumb = extractBestThumb(renderer.optJSONObject("thumbnail"))

        if (!videoId.isNullOrBlank()) {
            val parts = subtitle.split("•").map { it.trim() }.filter { it.isNotBlank() }
            val durationPart = parts.lastOrNull { it.contains(":") }
            val artist = parts.firstOrNull { !it.equals("Song", true) && !it.equals("Video", true) && it != durationPart }
                ?: subtitle.ifBlank { "Music" }
            val album = parts.getOrNull(1)?.takeIf { it != durationPart && it != artist } ?: ""
            return MusicBrowseItem.TrackItem(
                MusicTrack(
                    id = videoId,
                    source = MusicSource.YTMUSIC,
                    title = title,
                    artist = artist,
                    album = album,
                    artworkUrl = thumb,
                    durationSec = durationPart?.let(::parseDurationSec) ?: 0L
                )
            )
        }

        val browseId = renderer.optJSONObject("navigationEndpoint")
            ?.optJSONObject("browseEndpoint")
            ?.optString("browseId", "")
            ?.takeIf { it.isNotBlank() } ?: return null

        return MusicBrowseItem.PlaylistItem(
            MusicPlaylist(
                id = browseId,
                source = MusicSource.YTMUSIC,
                title = title,
                subtitle = subtitle,
                artworkUrl = thumb,
                isAlbum = browseId.startsWith("MPREb_")
            )
        )
    }

    private fun parseTwoRowItem(renderer: JSONObject): MusicBrowseItem? {
        val title = extractRunsText(renderer.optJSONObject("title")).takeIf { it.isNotBlank() } ?: return null
        val subtitle = extractRunsText(renderer.optJSONObject("subtitle"))
        val thumb = extractBestThumb(renderer.optJSONObject("thumbnailRenderer"))
        val nav = renderer.optJSONObject("navigationEndpoint") ?: return null

        val watchVideoId = nav.optJSONObject("watchEndpoint")?.optString("videoId", "")?.takeIf { it.isNotBlank() }
        if (watchVideoId != null) {
            return MusicBrowseItem.TrackItem(
                MusicTrack(
                    id = watchVideoId,
                    source = MusicSource.YTMUSIC,
                    title = title,
                    artist = subtitle.substringBefore("•").trim().ifBlank { "Music" },
                    artworkUrl = thumb
                )
            )
        }

        val browseId = nav.optJSONObject("browseEndpoint")?.optString("browseId", "")?.takeIf { it.isNotBlank() }
            ?: return null
        return MusicBrowseItem.PlaylistItem(
            MusicPlaylist(
                id = browseId,
                source = MusicSource.YTMUSIC,
                title = title,
                subtitle = subtitle,
                artworkUrl = thumb,
                isAlbum = browseId.startsWith("MPREb_")
            )
        )
    }

    private fun parseShelfList(contents: JSONArray?, out: MutableList<MusicHomeSection>) {
        if (contents == null) return
        for (i in 0 until contents.length()) {
            val entry = contents.optJSONObject(i) ?: continue
            val carousel = entry.optJSONObject("musicCarouselShelfRenderer") ?: continue
            val title = carousel.optJSONObject("header")
                ?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
                ?.optJSONObject("title")
                ?.let(::extractRunsText)
                ?.takeIf { it.isNotBlank() } ?: continue

            val itemsArr = carousel.optJSONArray("contents") ?: continue
            val items = mutableListOf<MusicBrowseItem>()
            for (j in 0 until itemsArr.length()) {
                val itemObj = itemsArr.optJSONObject(j) ?: continue
                val parsed = itemObj.optJSONObject("musicTwoRowItemRenderer")?.let(::parseTwoRowItem)
                    ?: itemObj.optJSONObject("musicResponsiveListItemRenderer")?.let(::parseResponsiveListItem)
                if (parsed != null) items.add(parsed)
            }
            if (items.isNotEmpty() && out.none { it.title == title }) {
                out.add(MusicHomeSection(title = title, items = items))
            }
        }
    }

    suspend fun getHomeSections(): List<MusicHomeSection> = withContext(Dispatchers.IO) {
        val sections = mutableListOf<MusicHomeSection>()
        try {
            val root = postWebRemix("browse", JSONObject().put("browseId", "FEmusic_home"))
            val sectionList = root?.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")

            parseShelfList(sectionList?.optJSONArray("contents"), sections)

            // Follow up to 3 continuations for rich home content
            var nextCont = sectionList?.optJSONArray("continuations")
                ?.optJSONObject(0)
                ?.optJSONObject("nextContinuationData")
                ?.optString("continuation", "")
                ?.takeIf { it.isNotBlank() }

            var steps = 0
            while (nextCont != null && steps < 3) {
                steps++
                val contRoot = postWebRemix("browse", JSONObject().put("continuation", nextCont)) ?: break
                val contSec = contRoot.optJSONObject("continuationContents")
                    ?.optJSONObject("sectionListContinuation")
                parseShelfList(contSec?.optJSONArray("contents"), sections)
                nextCont = contSec?.optJSONArray("continuations")
                    ?.optJSONObject(0)
                    ?.optJSONObject("nextContinuationData")
                    ?.optString("continuation", "")
                    ?.takeIf { it.isNotBlank() }
            }

            // Also append Charts shelves
            val chartsRoot = postWebRemix("browse", JSONObject().put("browseId", "FEmusic_charts"))
            val chartsContents = chartsRoot?.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
            parseShelfList(chartsContents, sections)
        } catch (_: Exception) {
        }
        sections
    }

    suspend fun getMoodsAndGenres(): List<Pair<String, List<MusicMoodCategory>>> = withContext(Dispatchers.IO) {
        val result = mutableListOf<Pair<String, List<MusicMoodCategory>>>()
        try {
            val root = postWebRemix("browse", JSONObject().put("browseId", "FEmusic_moods_and_genres"))
                ?: return@withContext emptyList()
            val contents = root.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents") ?: return@withContext emptyList()

            for (i in 0 until contents.length()) {
                val grid = contents.optJSONObject(i)?.optJSONObject("gridRenderer") ?: continue
                val groupTitle = grid.optJSONObject("header")
                    ?.optJSONObject("gridHeaderRenderer")
                    ?.optJSONObject("title")
                    ?.let(::extractRunsText)
                    ?.takeIf { it.isNotBlank() } ?: "Browse"
                val items = grid.optJSONArray("items") ?: continue
                val cats = mutableListOf<MusicMoodCategory>()
                for (j in 0 until items.length()) {
                    val btn = items.optJSONObject(j)?.optJSONObject("musicNavigationButtonRenderer") ?: continue
                    val title = extractRunsText(btn.optJSONObject("buttonText")).takeIf { it.isNotBlank() } ?: continue
                    val colorArgb = btn.optJSONObject("solid")?.optLong("leftStripeColor", 0xFF455A64L) ?: 0xFF455A64L
                    val endpoint = btn.optJSONObject("clickCommand")?.optJSONObject("browseEndpoint") ?: continue
                    val browseId = endpoint.optString("browseId", "").takeIf { it.isNotBlank() } ?: continue
                    val params = endpoint.optString("params", "")
                    cats.add(MusicMoodCategory(title = title, colorArgb = colorArgb, browseId = browseId, params = params))
                }
                if (cats.isNotEmpty()) result.add(groupTitle to cats)
            }
        } catch (_: Exception) {
        }
        result
    }

    suspend fun getCategorySections(browseId: String, params: String): List<MusicHomeSection> = withContext(Dispatchers.IO) {
        val sections = mutableListOf<MusicHomeSection>()
        try {
            val body = JSONObject().put("browseId", browseId)
            if (params.isNotBlank()) body.put("params", params)
            val root = postWebRemix("browse", body) ?: return@withContext emptyList()
            val contents = root.optJSONObject("contents")
                ?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
            parseShelfList(contents, sections)
        } catch (_: Exception) {
        }
        sections
    }

    suspend fun search(query: String): Pair<List<MusicTrack>, List<MusicPlaylist>> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<MusicTrack>()
        val playlists = mutableListOf<MusicPlaylist>()
        try {
            // Search Songs with exact InnerTube Songs filter param
            val songBody = JSONObject()
                .put("query", query)
                .put("params", "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D")
            val songRoot = postWebRemix("search", songBody)
            val songSections = songRoot?.optJSONObject("contents")
                ?.optJSONObject("tabbedSearchResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")

            if (songSections != null) {
                for (i in 0 until songSections.length()) {
                    val shelf = songSections.optJSONObject(i)?.optJSONObject("musicShelfRenderer") ?: continue
                    val items = shelf.optJSONArray("contents") ?: continue
                    for (j in 0 until items.length()) {
                        val renderer = items.optJSONObject(j)?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                        val parsed = parseResponsiveListItem(renderer)
                        if (parsed is MusicBrowseItem.TrackItem) tracks.add(parsed.track)
                    }
                }
            }

            // Search Playlists
            val plBody = JSONObject()
                .put("query", query)
                .put("params", "EgWKAQIoAWoKEAkQBRAKEAMQBA%3D%3D")
            val plRoot = postWebRemix("search", plBody)
            val plSections = plRoot?.optJSONObject("contents")
                ?.optJSONObject("tabbedSearchResultsRenderer")
                ?.optJSONArray("tabs")
                ?.optJSONObject(0)
                ?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")

            if (plSections != null) {
                for (i in 0 until plSections.length()) {
                    val shelf = plSections.optJSONObject(i)?.optJSONObject("musicShelfRenderer") ?: continue
                    val items = shelf.optJSONArray("contents") ?: continue
                    for (j in 0 until items.length()) {
                        val renderer = items.optJSONObject(j)?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                        val parsed = parseResponsiveListItem(renderer)
                        if (parsed is MusicBrowseItem.PlaylistItem) playlists.add(parsed.playlist)
                    }
                }
            }
        } catch (_: Exception) {
        }
        tracks to playlists
    }

    suspend fun getPlaylistDetails(browseId: String): MusicPlaylist? = withContext(Dispatchers.IO) {
        try {
            val normalizedId = if (browseId.startsWith("PL") || browseId.startsWith("RDCLAK")) "VL$browseId" else browseId
            val root = postWebRemix("browse", JSONObject().put("browseId", normalizedId)) ?: return@withContext null

            val headerObj = root.optJSONObject("header")?.optJSONObject("musicDetailHeaderRenderer")
                ?: root.optJSONObject("header")?.optJSONObject("musicResponsiveHeaderRenderer")
                ?: root.optJSONObject("header")?.optJSONObject("musicImmersiveHeaderRenderer")
                ?: root.optJSONObject("contents")
                    ?.optJSONObject("twoColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")
                    ?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents")
                    ?.optJSONObject(0)
                    ?.optJSONObject("musicResponsiveHeaderRenderer")

            val title = extractRunsText(headerObj?.optJSONObject("title")).ifBlank { "Playlist" }
            val subtitle = extractRunsText(headerObj?.optJSONObject("subtitle"))
            val artwork = extractBestThumb(headerObj?.optJSONObject("thumbnail"))

            val tracks = mutableListOf<MusicTrack>()
            val secContents = root.optJSONObject("contents")
                ?.optJSONObject("twoColumnBrowseResultsRenderer")
                ?.optJSONObject("secondaryContents")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
                ?: root.optJSONObject("contents")
                    ?.optJSONObject("singleColumnBrowseResultsRenderer")
                    ?.optJSONArray("tabs")
                    ?.optJSONObject(0)
                    ?.optJSONObject("tabRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("sectionListRenderer")
                    ?.optJSONArray("contents")

            // If this is an artist channel (UC...), check for the full "Songs" playlist bottomEndpoint
            var artistAllSongsBrowseId: String? = null
            if (normalizedId.startsWith("UC") && secContents != null) {
                for (i in 0 until secContents.length()) {
                    val shelf = secContents.optJSONObject(i)?.optJSONObject("musicShelfRenderer") ?: continue
                    val fullId = shelf.optJSONObject("bottomEndpoint")
                        ?.optJSONObject("browseEndpoint")
                        ?.optString("browseId", "")
                        ?.takeIf { it.isNotBlank() }
                    if (fullId != null) {
                        artistAllSongsBrowseId = fullId
                        break
                    }
                }
            }

            if (artistAllSongsBrowseId != null) {
                val fullPlaylist = getPlaylistDetails(artistAllSongsBrowseId)
                if (fullPlaylist != null && fullPlaylist.tracks.isNotEmpty()) {
                    return@withContext fullPlaylist.copy(
                        id = normalizedId,
                        title = title,
                        subtitle = "${fullPlaylist.tracks.size} songs",
                        artworkUrl = artwork.ifBlank { fullPlaylist.artworkUrl }
                    )
                }
            }

            if (secContents != null) {
                for (i in 0 until secContents.length()) {
                    val entry = secContents.optJSONObject(i) ?: continue
                    val shelf = entry.optJSONObject("musicPlaylistShelfRenderer")
                        ?: entry.optJSONObject("musicShelfRenderer")
                        ?: continue
                    val items = shelf.optJSONArray("contents") ?: continue
                    for (j in 0 until items.length()) {
                        val renderer = items.optJSONObject(j)?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                        val parsed = parseResponsiveListItem(renderer)
                        if (parsed is MusicBrowseItem.TrackItem) {
                            tracks.add(
                                parsed.track.copy(
                                    artworkUrl = parsed.track.artworkUrl.ifBlank { artwork }
                                )
                            )
                        }
                    }
                }
            }

            MusicPlaylist(
                id = normalizedId,
                source = MusicSource.YTMUSIC,
                title = title,
                subtitle = subtitle.ifBlank { "${tracks.size} songs" },
                artworkUrl = artwork.ifBlank { tracks.firstOrNull()?.artworkUrl ?: "" },
                isAlbum = normalizedId.startsWith("MPREb_"),
                trackCount = tracks.size,
                tracks = tracks
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getUpNextAndLyricsId(videoId: String): Pair<List<MusicTrack>, String?> = withContext(Dispatchers.IO) {
        val upNext = mutableListOf<MusicTrack>()
        var lyricsBrowseId: String? = null
        try {
            val root = postWebRemix(
                "next",
                JSONObject()
                    .put("videoId", videoId)
                    .put("playlistId", "RDAMVM$videoId")
                    .put("isAudioOnly", true)
            ) ?: return@withContext upNext to null

            val tabs = root.optJSONObject("contents")
                ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
                ?.optJSONObject("tabbedRenderer")
                ?.optJSONObject("watchNextTabbedResultsRenderer")
                ?.optJSONArray("tabs")

            if (tabs != null) {
                for (t in 0 until tabs.length()) {
                    val tab = tabs.optJSONObject(t)?.optJSONObject("tabRenderer") ?: continue
                    val tabBrowseId = tab.optJSONObject("endpoint")?.optJSONObject("browseEndpoint")?.optString("browseId", "")
                    if (!tabBrowseId.isNullOrBlank() && tabBrowseId.startsWith("MPLYt")) {
                        lyricsBrowseId = tabBrowseId
                    }
                    val queueItems = tab.optJSONObject("content")
                        ?.optJSONObject("musicQueueRenderer")
                        ?.optJSONObject("content")
                        ?.optJSONObject("playlistPanelRenderer")
                        ?.optJSONArray("contents") ?: continue
                    for (q in 0 until queueItems.length()) {
                        val pv = queueItems.optJSONObject(q)?.optJSONObject("playlistPanelVideoRenderer") ?: continue
                        val vid = pv.optString("videoId", "").takeIf { it.isNotBlank() } ?: continue
                        if (vid == videoId) continue
                        val title = extractRunsText(pv.optJSONObject("title")).ifBlank { continue }
                        val artist = extractRunsText(pv.optJSONObject("longBylineText"))
                            .substringBefore("•").trim().ifBlank { "Music" }
                        val dur = parseDurationSec(extractRunsText(pv.optJSONObject("lengthText")))
                        val thumb = extractBestThumb(pv.optJSONObject("thumbnail"))
                        upNext.add(
                            MusicTrack(
                                id = vid,
                                source = MusicSource.YTMUSIC,
                                title = title,
                                artist = artist,
                                artworkUrl = thumb,
                                durationSec = dur
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
        upNext to lyricsBrowseId
    }

    suspend fun getLyrics(lyricsBrowseId: String): MusicLyrics? = withContext(Dispatchers.IO) {
        try {
            val root = postWebRemix("browse", JSONObject().put("browseId", lyricsBrowseId)) ?: return@withContext null
            val text = root.optJSONObject("contents")
                ?.optJSONObject("sectionListRenderer")
                ?.optJSONArray("contents")
                ?.optJSONObject(0)
                ?.optJSONObject("musicDescriptionShelfRenderer")
                ?.optJSONObject("description")
                ?.let(::extractRunsText)
                ?.takeIf { it.isNotBlank() } ?: return@withContext null
            MusicLyrics(plainText = text, sourceLabel = "Music")
        } catch (_: Exception) {
            null
        }
    }

    private data class PlayerClientSpec(
        val clientName: String,
        val clientVersion: String,
        val clientHeaderId: String,
        val userAgent: String,
        val extraFields: Map<String, String> = emptyMap()
    )

    private val playerClients = listOf(
        PlayerClientSpec(
            clientName = "VISIONOS",
            clientVersion = "0.1",
            clientHeaderId = "101",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15",
            extraFields = mapOf(
                "osName" to "VISION_OS",
                "osVersion" to "1.3",
                "deviceMake" to "Apple",
                "deviceModel" to "RealityDevice14,1",
                "platform" to "MOBILE"
            )
        ),
        PlayerClientSpec(
            clientName = "ANDROID_VR",
            clientVersion = "1.60.19",
            clientHeaderId = "28",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
        ),
        PlayerClientSpec(
            clientName = "IOS",
            clientVersion = "20.10.4",
            clientHeaderId = "5",
            userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)"
        )
    )

    suspend fun resolveStreamUrl(videoId: String): String? = withContext(Dispatchers.IO) {
        val vd = ensureVisitorData()
        for (spec in playerClients) {
            try {
                val clientObj = JSONObject()
                    .put("hl", "en")
                    .put("gl", "IN")
                    .put("clientName", spec.clientName)
                    .put("clientVersion", spec.clientVersion)
                if (vd.isNotBlank()) clientObj.put("visitorData", vd)
                spec.extraFields.forEach { (k, v) -> clientObj.put(k, v) }

                val body = JSONObject()
                    .put("videoId", videoId)
                    .put("contentCheckOk", true)
                    .put("racyCheckOk", true)
                    .put("context", JSONObject().put("client", clientObj))

                val req = Request.Builder()
                    .url("https://music.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .post(body.toString().toRequestBody(JSON_MEDIA))
                    .header("User-Agent", spec.userAgent)
                    .header("X-YouTube-Client-Name", spec.clientHeaderId)
                    .header("X-YouTube-Client-Version", spec.clientVersion)
                    .header("Origin", "https://music.youtube.com")
                    .header("Referer", "https://music.youtube.com/")
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val json = JSONObject(resp.body?.string() ?: return@use)
                    if (json.optJSONObject("playabilityStatus")?.optString("status") != "OK") return@use
                    val formats = json.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats") ?: return@use

                    var bestMp4Url: String? = null
                    var bestMp4Bitrate = -1
                    var bestAnyUrl: String? = null
                    var bestAnyBitrate = -1

                    for (i in 0 until formats.length()) {
                        val f = formats.optJSONObject(i) ?: continue
                        val mime = f.optString("mimeType", "")
                        if (!mime.startsWith("audio/")) continue
                        val url = f.optString("url", "").takeIf { it.isNotBlank() } ?: continue
                        val bitrate = f.optInt("bitrate", 0)
                        if (mime.contains("audio/mp4") && bitrate > bestMp4Bitrate) {
                            bestMp4Bitrate = bitrate
                            bestMp4Url = url
                        }
                        if (bitrate > bestAnyBitrate) {
                            bestAnyBitrate = bitrate
                            bestAnyUrl = url
                        }
                    }
                    val chosen = bestMp4Url ?: bestAnyUrl
                    if (chosen != null) return@withContext chosen
                }
            } catch (_: Exception) {
            }
        }
        null
    }
}
