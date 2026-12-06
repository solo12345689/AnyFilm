package com.example.data.network

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.data.model.CategorySection
import com.example.data.model.Episode
import com.example.data.model.EpisodeInfo
import com.example.data.model.MovieSubject
import com.example.data.model.PlayInfo
import com.example.data.model.ResourceDetector
import com.example.data.model.SeasonInfo
import com.example.data.model.StreamItem
import com.example.data.model.SubtitleItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object MxPlayerNetworkClient {

    private const val TAG = "MxPlayerNetworkClient"
    private const val BASE_URL = "https://api.mxplayer.in/v1/web"
    private const val SEO_URL = "https://seo.mxplayer.in/v1/api/seo"
    private const val HOME_TAB_ID = "87c3ddc974dcf12294e9412bec44b097"
    private const val CLOUDFRONT_BASE = "https://d3sgzbosmwirao.cloudfront.net"
    private const val IMAGE_BASE = "https://d3sgzbosmwirao.cloudfront.net"

    private val userId: String = UUID.randomUUID().toString()

    private val client = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private data class CachedItemMeta(
        val rawId: String,
        val type: String, // "movie", "tvshow", "episode", "video"
        val title: String,
        val poster: String,
        val backdrop: String?,
        val description: String?,
        val year: String?,
        val rating: String?,
        val genres: List<String>,
        val webUrl: String?,
        val firstVideoId: String?,
        val firstVideoType: String?,
        val hlsUrl: String?,
        val dashUrl: String?
    )

    private val itemMetaCache = ConcurrentHashMap<String, CachedItemMeta>()
    // showRawId -> (seasonNumber -> seasonId)
    private val showSeasonIdMap = ConcurrentHashMap<String, MutableMap<Int, String>>()
    // "showRawId_S{season}_E{ep}" -> Pair(hlsUrl, dashUrl)
    private val episodeStreamCache = ConcurrentHashMap<String, Pair<String?, String?>>()
    // "showRawId_S{season}_E{ep}" -> Pair(epRawId, epType)
    private val episodeIdCache = ConcurrentHashMap<String, Pair<String, String>>()
    // showRawId -> List<ResourceDetector>
    private val audioDetectorsCache = ConcurrentHashMap<String, List<ResourceDetector>>()
    private val bgScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var diskPrefs: SharedPreferences? = null

    private val _episodeUpdates = MutableSharedFlow<Triple<String, Int, List<Episode>>>(extraBufferCapacity = 16)
    val episodeUpdates: SharedFlow<Triple<String, Int, List<Episode>>> = _episodeUpdates.asSharedFlow()

    private val _ratingUpdates = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 16)
    val ratingUpdates: SharedFlow<Pair<String, String>> = _ratingUpdates.asSharedFlow()

    fun init(context: Context) {
        if (diskPrefs == null) {
            diskPrefs = context.applicationContext.getSharedPreferences("mxplayer_ep_cache", Context.MODE_PRIVATE)
        }
    }

    // "showRawId_S{season}" -> List<Episode>
    private val episodesCache = ConcurrentHashMap<String, List<Episode>>()

    fun getAudioDetectors(subjectId: String): List<ResourceDetector> {
        return audioDetectorsCache[parseRawId(subjectId)] ?: emptyList()
    }

    private fun mapLangCodeToName(code: String): String {
        return when (code.lowercase().substringBefore("-")) {
            "hi" -> "Hindi"
            "en" -> "English"
            "ta" -> "Tamil"
            "te" -> "Telugu"
            "bn" -> "Bengali"
            "ml" -> "Malayalam"
            "kn" -> "Kannada"
            "mr" -> "Marathi"
            "pa" -> "Punjabi"
            "gu" -> "Gujarati"
            "ja" -> "Japanese"
            "ko" -> "Korean"
            "zh" -> "Chinese"
            else -> code.uppercase()
        }
    }

    private fun parseHlsMediaTracks(rawId: String, hlsUrl: String?): List<SubtitleItem> {
        if (hlsUrl.isNullOrBlank()) return emptyList()
        return try {
            val req = Request.Builder()
                .url(hlsUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .header("Referer", "https://www.mxplayer.in/")
                .build()
            val body = client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            } ?: return emptyList()

            val audioList = mutableListOf<ResourceDetector>()
            val seenAudio = HashSet<String>()
            val subList = mutableListOf<SubtitleItem>()
            val seenSub = HashSet<String>()

            val langRegex = Regex("""LANGUAGE="([^"]+)"""")
            val nameRegex = Regex("""NAME="([^"]+)"""")

            body.lineSequence().forEach { line ->
                if (line.startsWith("#EXT-X-MEDIA:")) {
                    val langCode = langRegex.find(line)?.groupValues?.get(1)?.trim() ?: ""
                    val rawName = nameRegex.find(line)?.groupValues?.get(1)?.trim() ?: ""
                    val displayName = if (langCode.isNotBlank()) mapLangCodeToName(langCode) else rawName
                    if (line.contains("TYPE=AUDIO") && displayName.isNotBlank() && seenAudio.add(displayName)) {
                        audioList.add(
                            ResourceDetector(
                                resourceId = "mx_audio_${langCode.ifBlank { displayName.lowercase() }}",
                                name = displayName
                            )
                        )
                    } else if (line.contains("TYPE=SUBTITLES") && displayName.isNotBlank() && seenSub.add(displayName)) {
                        subList.add(
                            SubtitleItem(
                                language = displayName,
                                url = "hls_text:${langCode.ifBlank { "en" }}",
                                format = "hls"
                            )
                        )
                    }
                }
            }
            if (audioList.isNotEmpty()) {
                audioDetectorsCache[rawId] = audioList
            }
            subList
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseRawId(subjectId: String): String {
        return subjectId.removePrefix("mxplayer_")
    }

    private fun getJson(url: String): JSONObject? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36")
            .header("Accept", "application/json, text/plain, */*")
            .header("Referer", "https://www.mxplayer.in/")
            .header("Origin", "https://www.mxplayer.in")
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                JSONObject(body)
            }
        } catch (e: Exception) {
            Log.w(TAG, "GET $url failed: ${e.message}")
            null
        }
    }

    private fun postJson(url: String): JSONObject? {
        val body = "{}".toRequestBody("application/json".toMediaType())
        val req = Request.Builder()
            .url(url)
            .post(body)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36")
            .header("Accept", "application/json, text/plain, */*")
            .header("Content-Type", "application/json")
            .header("Referer", "https://www.mxplayer.in/")
            .header("Origin", "https://www.mxplayer.in")
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val resBody = resp.body?.string() ?: return null
                JSONObject(resBody)
            }
        } catch (e: Exception) {
            Log.w(TAG, "POST $url failed: ${e.message}")
            null
        }
    }

    private fun buildWebApiUrl(path: String, extraParams: Map<String, String> = emptyMap()): String {
        val params = linkedMapOf(
            "device-density" to "2",
            "platform" to "com.mxplay.desktop",
            "content-languages" to "hi,en",
            "kids-mode-enabled" to "false",
            "userid" to userId
        )
        params.putAll(extraParams)
        val qs = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        return "$BASE_URL$path?$qs"
    }

    private fun resolveImageUrl(path: String?): String {
        if (path.isNullOrBlank()) return ""
        val trimmed = path.trim()
        if (trimmed.startsWith("http")) {
            return trimmed
                .replace("https://isa-1.mxplay.com", IMAGE_BASE)
                .replace("https://isa-2.mxplay.com", IMAGE_BASE)
                .replace("https://qqcdn.mxplay.com", IMAGE_BASE)
        }
        return "$IMAGE_BASE/${trimmed.trimStart('/')}"
    }

    private fun extractPosterAndBackdrop(item: JSONObject): Pair<String, String?> {
        val imageInfo = item.optJSONArray("imageInfo")
        var portrait = ""
        var landscape: String? = null
        if (imageInfo != null) {
            for (i in 0 until imageInfo.length()) {
                val img = imageInfo.optJSONObject(i) ?: continue
                val type = img.optString("type").lowercase()
                val url = resolveImageUrl(img.optString("url"))
                if (url.isBlank()) continue
                if (type == "portrait" || type == "portrait_large" || type.contains("portrait") || url.contains("/2x3/")) {
                    if (portrait.isBlank() || type == "portrait_large") portrait = url
                } else if (type == "landscape" || type == "bigpic" || type.contains("landscape") || url.contains("/16x9/")) {
                    if (landscape == null || type == "bigpic") landscape = url
                }
            }
            if (portrait.isBlank()) {
                for (i in 0 until imageInfo.length()) {
                    val img = imageInfo.optJSONObject(i) ?: continue
                    val url = resolveImageUrl(img.optString("url"))
                    if (url.isNotBlank()) {
                        portrait = url
                        break
                    }
                }
            }
        }
        if (portrait.isBlank()) {
            portrait = resolveImageUrl(item.optString("image"))
                .ifBlank { landscape ?: "" }
        }
        return Pair(portrait, landscape)
    }

    private fun parseStreamUrls(streamObj: JSONObject?): Pair<String?, String?> {
        if (streamObj == null) return Pair(null, null)
        val hlsObj = streamObj.optJSONObject("hls")
        val dashObj = streamObj.optJSONObject("dash")
        val thirdParty = streamObj.optJSONObject("thirdParty")
        val altBalaji = streamObj.optJSONObject("altBalaji")
        val mxplay = streamObj.optJSONObject("mxplay")

        var hls = listOfNotNull(
            hlsObj?.optString("high"),
            hlsObj?.optString("base"),
            hlsObj?.optString("main"),
            thirdParty?.optString("hlsUrl"),
            altBalaji?.optString("hlsUrl"),
            mxplay?.optJSONObject("hls")?.optString("high")
        ).firstOrNull { it.isNotBlank() && it != "null" }

        if (hls != null && !hls.startsWith("http")) {
            hls = "$CLOUDFRONT_BASE/${hls.trimStart('/')}"
        }

        var dash = listOfNotNull(
            dashObj?.optString("high"),
            dashObj?.optString("base"),
            dashObj?.optString("main"),
            thirdParty?.optString("dashUrl"),
            altBalaji?.optString("dashUrl"),
            mxplay?.optJSONObject("dash")?.optString("high")
        ).firstOrNull { it.isNotBlank() && it != "null" }

        if (dash != null && !dash.startsWith("http")) {
            dash = "$CLOUDFRONT_BASE/${dash.trimStart('/')}"
        }

        return Pair(hls, dash)
    }

    private fun parseAndCacheItem(item: JSONObject): MovieSubject? {
        val rawId = item.optString("id")
        val title = item.optString("title").ifBlank { item.optString("name") }
        if (rawId.isBlank() || title.isBlank()) return null

        val type = item.optString("type").lowercase().ifBlank { "movie" }
        val webUrl = item.optString("webUrl").takeIf { it.isNotBlank() && it != "null" }
        val firstVideo = item.optJSONObject("firstVideo")
        val isTv = type in listOf("tvshow", "show", "series", "season") ||
            webUrl?.contains("/show/", ignoreCase = true) == true ||
            webUrl?.contains("/tvshow/", ignoreCase = true) == true ||
            item.optInt("childCount", 0) > 0 ||
            firstVideo != null
        val (poster, backdrop) = extractPosterAndBackdrop(item)
        if (poster.isBlank()) return null

        val description = item.optString("description").takeIf { it.isNotBlank() && it != "null" }
        val releaseDate = item.optString("releaseDate")
        val year = if (releaseDate.length >= 4) releaseDate.substring(0, 4) else null
        val rating: String? = null

        val genresArr = item.optJSONArray("genres")
        val genres = mutableListOf<String>()
        if (genresArr != null) {
            for (i in 0 until genresArr.length()) {
                val g = genresArr.optString(i)
                if (g.isNotBlank()) genres.add(g)
            }
        }

        val firstVideoId = firstVideo?.optString("id")?.takeIf { it.isNotBlank() && it != "null" }
        val firstVideoType = firstVideo?.optString("type")?.takeIf { it.isNotBlank() && it != "null" }
        val (hlsUrl, dashUrl) = parseStreamUrls(item.optJSONObject("stream"))

        itemMetaCache[rawId] = CachedItemMeta(
            rawId = rawId,
            type = type,
            title = title,
            poster = poster,
            backdrop = backdrop,
            description = description ?: "",
            year = year,
            rating = rating,
            genres = genres,
            webUrl = webUrl,
            firstVideoId = firstVideoId,
            firstVideoType = firstVideoType,
            hlsUrl = hlsUrl,
            dashUrl = dashUrl
        )

        return MovieSubject(
            id = "mxplayer_$rawId",
            name = title,
            poster = poster,
            description = description ?: "",
            rating = rating,
            year = year,
            genres = genres,
            isTvShow = isTv,
            backdrop = backdrop
        )
    }

    suspend fun getHomeSections(): List<CategorySection> = withContext(Dispatchers.IO) {
        val sections = mutableListOf<CategorySection>()
        var nextParam = ""
        var pageSize = 4

        for (page in 0 until 3) {
            val query = mutableMapOf("pageSize" to pageSize.toString())
            if (nextParam.isNotBlank()) {
                nextParam.split("&").forEach { pair ->
                    val idx = pair.indexOf('=')
                    if (idx > 0) {
                        val k = java.net.URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                        val v = java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                        query[k] = v
                    }
                }
            }

            val root = getJson(buildWebApiUrl("/home/tab/$HOME_TAB_ID", query)) ?: break
            val payload = root.optJSONObject("data") ?: root
            val secArr = payload.optJSONArray("sections") ?: break

            for (i in 0 until secArr.length()) {
                val sec = secArr.optJSONObject(i) ?: continue
                val secName = sec.optString("name").ifBlank { continue }
                val itemsArr = sec.optJSONArray("items") ?: continue
                val items = mutableListOf<MovieSubject>()
                for (j in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.optJSONObject(j) ?: continue
                    parseAndCacheItem(itemObj)?.let { items.add(it) }
                }
                if (items.isNotEmpty()) {
                    val style = if (sections.isEmpty()) "BANNER" else "SUBJECTS_MOVIE"
                    sections.add(CategorySection(title = secName, type = style, items = items))
                }
            }

            val nextToken = payload.optString("next")
            if (nextToken.isBlank() || nextToken == "null") break
            nextParam = nextToken
            pageSize = 6
        }
        sections
    }

    suspend fun search(query: String): List<MovieSubject> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val url = buildWebApiUrl("/search/resultv2", mapOf("query" to query))
        val root = postJson(url) ?: return@withContext emptyList()
        val payload = root.optJSONObject("data") ?: root

        val results = mutableListOf<MovieSubject>()
        val seenIds = HashSet<String>()

        fun collectItems(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                parseAndCacheItem(obj)?.let { sub ->
                    if (seenIds.add(sub.id)) results.add(sub)
                }
            }
        }

        collectItems(payload.optJSONArray("items"))
        val secArr = payload.optJSONArray("sections")
        if (secArr != null) {
            for (i in 0 until secArr.length()) {
                val sec = secArr.optJSONObject(i) ?: continue
                collectItems(sec.optJSONArray("items"))
            }
        }
        results
    }

    suspend fun getRecommendations(subjectId: String): List<MovieSubject> = withContext(Dispatchers.IO) {
        val rawId = parseRawId(subjectId)
        val meta = itemMetaCache[rawId]
        val relType = if (meta?.type == "movie" || meta?.type == "video") "movie" else "tv_show"
        val url = buildWebApiUrl(
            "/detail/tab/tvshowrelated_shows",
            mapOf("type" to relType, "id" to rawId, "filterId" to rawId)
        )
        val root = getJson(url) ?: return@withContext emptyList()
        val payload = root.optJSONObject("data") ?: root
        val itemsArr = payload.optJSONArray("items") ?: return@withContext emptyList()
        val list = mutableListOf<MovieSubject>()
        for (i in 0 until itemsArr.length()) {
            val obj = itemsArr.optJSONObject(i) ?: continue
            parseAndCacheItem(obj)?.let {
                if (it.id != "mxplayer_$rawId") list.add(it)
            }
        }
        list
    }

    suspend fun getDetail(subjectId: String): MovieSubject? = withContext(Dispatchers.IO) {
        val rawId = parseRawId(subjectId)
        val cached = itemMetaCache[rawId]
        val isTv = cached?.type == "tvshow" || cached?.type == "series" || cached?.type == "season"

        if (isTv && cached != null) {
            return@withContext coroutineScope {
                bgScope.launch {
                    try {
                        val r = TmdbOttService.fetchStarRating(cached.title, isTv = true)
                        if (!r.isNullOrBlank()) {
                            _ratingUpdates.tryEmit(Pair("mxplayer_$rawId", r))
                        }
                    } catch (_: Exception) {}
                }
                val seasons = resolveSeasonsForShow(rawId, cached.webUrl)
                val firstSeasonEpisodes = if (seasons.isNotEmpty()) {
                    getEpisodes(subjectId, seasons.first().season)
                } else emptyList()

                val seasonInfoList = if (seasons.isNotEmpty()) {
                    seasons.map { s ->
                        if (s.season == seasons.first().season) {
                            s.copy(
                                episodeList = firstSeasonEpisodes.map { ep ->
                                    EpisodeInfo(
                                        episode = ep.episodeNumber,
                                        title = ep.title,
                                        duration = ep.duration,
                                        stillPath = ep.stillPath
                                    )
                                }
                            )
                        } else s
                    }
                } else {
                    listOf(
                        SeasonInfo(season = 1, episodeList = firstSeasonEpisodes.map { ep ->
                            EpisodeInfo(
                                episode = ep.episodeNumber,
                                title = ep.title,
                                duration = ep.duration,
                                stillPath = ep.stillPath
                            )
                        })
                    )
                }

                if (seasons.size > 1) {
                    bgScope.launch {
                        try {
                            getEpisodes(subjectId, seasons[1].season)
                        } catch (_: Exception) {}
                    }
                }

                MovieSubject(
                    id = "mxplayer_$rawId",
                    name = cached.title,
                    poster = cached.poster,
                    description = cached.description ?: "",
                    rating = null,
                    year = cached.year,
                    genres = cached.genres,
                    isTvShow = true,
                    totalSeasons = seasonInfoList.size.coerceAtLeast(1),
                    seasonList = seasonInfoList,
                    backdrop = cached.backdrop
                )
            }
        }

        val detailType = cached?.type ?: "movie"
        val detailJson = getJson(buildWebApiUrl("/detail/video", mapOf("type" to detailType, "id" to rawId)))
            ?: getJson(buildWebApiUrl("/detail/video", mapOf("type" to "tvshow", "id" to rawId)))
        val dataObj = detailJson?.optJSONObject("data") ?: detailJson
        if (dataObj != null && dataObj.has("id")) {
            val parsed = parseAndCacheItem(dataObj)
            if (parsed != null) {
                val tmdbRating = TmdbOttService.fetchStarRating(parsed.name, isTv = parsed.isTvShow)
                return@withContext parsed.copy(rating = tmdbRating)
            }
        }

        cached?.let {
            val tmdbRating = TmdbOttService.fetchStarRating(it.title, isTv = isTv)
            MovieSubject(
                id = "mxplayer_$rawId",
                name = it.title,
                poster = it.poster,
                description = it.description ?: "",
                rating = tmdbRating,
                year = it.year,
                genres = it.genres,
                isTvShow = isTv,
                backdrop = it.backdrop
            )
        }
    }

    private fun buildSeoUrl(urlPath: String): String {
        val cleanPath = if (urlPath.startsWith("http")) {
            try {
                java.net.URI(urlPath).path ?: urlPath
            } catch (_: Exception) {
                urlPath
            }
        } else urlPath
        val params = linkedMapOf(
            "url" to cleanPath,
            "device-density" to "2",
            "userid" to userId,
            "platform" to "com.mxplay.desktop",
            "content-languages" to "hi,en",
            "kids-mode-enabled" to "false"
        )
        val qs = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        return "$SEO_URL/get-url-details?$qs"
    }

    private fun saveSeasonsToDisk(showRawId: String, seasons: List<SeasonInfo>, seasonMap: Map<Int, String>) {
        val prefs = diskPrefs ?: return
        try {
            val arr = JSONArray()
            for (s in seasons) {
                val obj = JSONObject()
                obj.put("s", s.season)
                obj.put("id", seasonMap[s.season] ?: "")
                arr.put(obj)
            }
            prefs.edit().putString("seasons_$showRawId", arr.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun loadSeasonsFromDisk(showRawId: String, seasonMap: MutableMap<Int, String>): List<SeasonInfo> {
        val raw = diskPrefs?.getString("seasons_$showRawId", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<SeasonInfo>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val sNum = obj.optInt("s", 0)
                val sId = obj.optString("id")
                if (sNum > 0 && sId.isNotBlank()) {
                    seasonMap[sNum] = sId
                    list.add(SeasonInfo(season = sNum))
                }
            }
            list.sortedBy { it.season }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveEpisodesToDisk(rawId: String, season: Int, episodes: List<Episode>) {
        val prefs = diskPrefs ?: return
        try {
            val arr = JSONArray()
            for (ep in episodes) {
                val key = "${rawId}_S${season}_E${ep.episodeNumber}"
                val streamPair = episodeStreamCache[key]
                val idPair = episodeIdCache[key]
                val obj = JSONObject()
                obj.put("eid", ep.episodeId)
                obj.put("t", ep.title)
                obj.put("n", ep.episodeNumber)
                obj.put("s", ep.seasonNumber)
                obj.put("d", ep.duration)
                obj.put("img", ep.stillPath)
                if (streamPair?.first != null) obj.put("hls", streamPair.first)
                if (streamPair?.second != null) obj.put("dash", streamPair.second)
                if (idPair != null) {
                    obj.put("rid", idPair.first)
                    obj.put("rtype", idPair.second)
                }
                arr.put(obj)
            }
            prefs.edit().putString("eps_${rawId}_S${season}", arr.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun loadEpisodesFromDisk(rawId: String, season: Int): List<Episode> {
        val raw = diskPrefs?.getString("eps_${rawId}_S${season}", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<Episode>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val epNo = obj.optInt("n", i + 1)
                val key = "${rawId}_S${season}_E${epNo}"
                val hls = obj.optString("hls").takeIf { it.isNotBlank() }
                val dash = obj.optString("dash").takeIf { it.isNotBlank() }
                if (hls != null || dash != null) {
                    episodeStreamCache[key] = Pair(hls, dash)
                }
                val rid = obj.optString("rid").takeIf { it.isNotBlank() }
                val rtype = obj.optString("rtype").takeIf { it.isNotBlank() }
                if (rid != null) {
                    episodeIdCache[key] = Pair(rid, rtype ?: "episode")
                }
                list.add(
                    Episode(
                        episodeId = obj.optString("eid"),
                        title = obj.optString("t"),
                        episodeNumber = epNo,
                        seasonNumber = obj.optInt("s", season),
                        duration = obj.optString("d", "40 min"),
                        stillPath = obj.optString("img", "")
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun resolveSeasonsForShow(showRawId: String, webUrl: String?): List<SeasonInfo> {
        val seasonMap = showSeasonIdMap.getOrPut(showRawId) { ConcurrentHashMap() }
        val result = mutableListOf<SeasonInfo>()

        // 0. If the item itself has type == "season" (e.g. Taarak Mehta Binge on Home), its ID IS the season ID
        if (itemMetaCache[showRawId]?.type == "season") {
            seasonMap[1] = showRawId
            return listOf(SeasonInfo(season = 1))
        }

        // 0b. Instant disk cache hit (~2ms)
        val cachedSeasons = loadSeasonsFromDisk(showRawId, seasonMap)
        if (cachedSeasons.isNotEmpty()) {
            return cachedSeasons
        }

        // 1. Primary: official tvshowseasons tab API (works for all shows including My Hero Academia)
        val seasonsRoot = getJson(buildWebApiUrl("/detail/tab/tvshowseasons", mapOf("type" to "tvshow", "id" to showRawId)))
        val seasonsPayload = seasonsRoot?.optJSONObject("data") ?: seasonsRoot
        val seasonItems = seasonsPayload?.optJSONArray("items")
        if (seasonItems != null && seasonItems.length() > 0) {
            for (i in 0 until seasonItems.length()) {
                val sObj = seasonItems.optJSONObject(i) ?: continue
                val sId = sObj.optString("id")
                val sTitle = sObj.optString("title")
                val parsedNum = Regex("(\\d+)").find(sTitle)?.groupValues?.get(1)?.toIntOrNull()
                val sNum = sObj.optInt("seasonNo", sObj.optInt("season_no", parsedNum ?: (i + 1)))
                    .let { if (it <= 0) i + 1 else it }
                if (sId.isNotBlank()) {
                    seasonMap[sNum] = sId
                    result.add(SeasonInfo(season = sNum))
                }
            }
            if (result.isNotEmpty()) {
                val sorted = result.sortedBy { it.season }
                saveSeasonsToDisk(showRawId, sorted, seasonMap)
                return sorted
            }
        }

        // 2. Fallback: SEO get-url-details resolver
        if (!webUrl.isNullOrBlank()) {
            val seoJson = getJson(buildSeoUrl(webUrl))
            var data = seoJson?.optJSONObject("data")
            var deps = data?.optJSONObject("dependencies")

            val seasonsArr = deps?.optJSONArray("seasons")
            if (seasonsArr != null && seasonsArr.length() > 0) {
                for (i in 0 until seasonsArr.length()) {
                    val sObj = seasonsArr.optJSONObject(i) ?: continue
                    val sId = sObj.optString("id")
                    val sNum = sObj.optInt("season_no", i + 1).let { if (it <= 0) i + 1 else it }
                    if (sId.isNotBlank()) {
                        seasonMap[sNum] = sId
                        result.add(SeasonInfo(season = sNum))
                    }
                }
                if (result.isNotEmpty()) return result.sortedBy { it.season }
            }

            var singleSeason = deps?.optJSONObject("season")
            if (singleSeason == null) {
                val redirect = data?.optString("redirect")
                if (!redirect.isNullOrBlank() && redirect.contains("/seasons/")) {
                    val seo2 = getJson(buildSeoUrl(redirect))
                    data = seo2?.optJSONObject("data")
                    deps = data?.optJSONObject("dependencies")
                    val seasonsArr2 = deps?.optJSONArray("seasons")
                    if (seasonsArr2 != null && seasonsArr2.length() > 0) {
                        for (i in 0 until seasonsArr2.length()) {
                            val sObj = seasonsArr2.optJSONObject(i) ?: continue
                            val sId = sObj.optString("id")
                            val sNum = sObj.optInt("season_no", i + 1).let { if (it <= 0) i + 1 else it }
                            if (sId.isNotBlank()) {
                                seasonMap[sNum] = sId
                                result.add(SeasonInfo(season = sNum))
                            }
                        }
                        if (result.isNotEmpty()) return result.sortedBy { it.season }
                    }
                    singleSeason = deps?.optJSONObject("season")
                }
            }

            if (singleSeason != null) {
                val sId = singleSeason.optString("id")
                val sNum = singleSeason.optInt("season_no", 1).let { if (it <= 0) 1 else it }
                if (sId.isNotBlank()) {
                    seasonMap[sNum] = sId
                    return listOf(SeasonInfo(season = sNum))
                }
            }
        }
        return emptyList()
    }

    suspend fun getEpisodes(subjectId: String, season: Int): List<Episode> = withContext(Dispatchers.IO) {
        val rawId = parseRawId(subjectId)
        val cacheKey = "${rawId}_S${season}"
        episodesCache[cacheKey]?.let { if (it.isNotEmpty()) return@withContext it }

        val diskHit = loadEpisodesFromDisk(rawId, season)
        if (diskHit.isNotEmpty()) {
            episodesCache[cacheKey] = diskHit
            return@withContext diskHit
        }

        val meta = itemMetaCache[rawId]
        var seasonId = showSeasonIdMap[rawId]?.get(season)
            ?: if (meta?.type == "season" && season == 1) rawId else null

        if (seasonId == null && meta?.webUrl != null) {
            resolveSeasonsForShow(rawId, meta.webUrl)
            seasonId = showSeasonIdMap[rawId]?.get(season)
        }

        if (seasonId == null) {
            // Fallback to cached firstVideo if SEO season resolution didn't return a season ID
            val fvId = meta?.firstVideoId
            if (fvId != null && season == 1) {
                episodeIdCache["${rawId}_S1_E1"] = Pair(fvId, meta.firstVideoType ?: "episode")
                return@withContext listOf(
                    Episode(
                        episodeId = "mxplayer_${rawId}_S1_E1",
                        title = "Episode 1",
                        episodeNumber = 1,
                        seasonNumber = 1,
                        duration = "40 min",
                        stillPath = meta.backdrop ?: meta.poster
                    )
                )
            }
            return@withContext emptyList()
        }

        val episodes = mutableListOf<Episode>()
        var nextParam = fetchEpisodePage(
            rawId = rawId,
            season = season,
            seasonId = seasonId,
            nextParam = "",
            meta = meta,
            outList = episodes
        )

        if (episodes.isNotEmpty()) {
            episodesCache[cacheKey] = episodes.toList()
            if (nextParam.isBlank()) {
                saveEpisodesToDisk(rawId, season, episodes)
            } else {
                // Return Page 1 immediately, load remaining pages in background and emit update
                val startNext = nextParam
                bgScope.launch {
                    val allList = episodes.toMutableList()
                    var cursor = startNext
                    for (page in 1 until 5) {
                        if (cursor.isBlank()) break
                        cursor = fetchEpisodePage(
                            rawId = rawId,
                            season = season,
                            seasonId = seasonId,
                            nextParam = cursor,
                            meta = meta,
                            outList = allList
                        )
                    }
                    episodesCache[cacheKey] = allList
                    saveEpisodesToDisk(rawId, season, allList)
                    _episodeUpdates.tryEmit(Triple("mxplayer_$rawId", season, allList))
                }
            }
        }
        episodes
    }

    private fun fetchEpisodePage(
        rawId: String,
        season: Int,
        seasonId: String,
        nextParam: String,
        meta: CachedItemMeta?,
        outList: MutableList<Episode>
    ): String {
        val query = mutableMapOf(
            "type" to "season",
            "id" to seasonId,
            "sortOrder" to "0"
        )
        if (nextParam.isNotBlank()) {
            nextParam.split("&").forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    query[java.net.URLDecoder.decode(pair.substring(0, idx), "UTF-8")] =
                        java.net.URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                }
            }
        }

        val root = getJson(buildWebApiUrl("/detail/tab/tvshowepisodes", query)) ?: return ""
        val payload = root.optJSONObject("data") ?: root
        val itemsArr = payload.optJSONArray("items") ?: return ""

        for (i in 0 until itemsArr.length()) {
            val ep = itemsArr.optJSONObject(i) ?: continue
            val epRawId = ep.optString("id")
            val epTitle = ep.optString("title").ifBlank { "Episode ${outList.size + 1}" }
            val epNo = ep.optInt("episodeNo", ep.optInt("episode_number", outList.size + 1))
                .let { if (it <= 0) outList.size + 1 else it }
            val durSec = ep.optInt("duration", 0)
            val durStr = if (durSec > 0) "${(durSec / 60).coerceAtLeast(1)} min" else "40 min"
            val (_, landscape) = extractPosterAndBackdrop(ep)
            val (hls, dash) = parseStreamUrls(ep.optJSONObject("stream"))

            val key = "${rawId}_S${season}_E${epNo}"
            if (epRawId.isNotBlank()) {
                episodeIdCache[key] = Pair(epRawId, ep.optString("type").ifBlank { "episode" })
            }
            if (hls != null || dash != null) {
                episodeStreamCache[key] = Pair(hls, dash)
            }

            outList.add(
                Episode(
                    episodeId = "mxplayer_${rawId}_S${season}_E${epNo}",
                    title = epTitle,
                    episodeNumber = epNo,
                    seasonNumber = season,
                    duration = durStr,
                    stillPath = landscape ?: meta?.backdrop ?: meta?.poster ?: ""
                )
            )
        }

        val nextToken = payload.optString("next")
        return if (nextToken.isBlank() || nextToken == "null") "" else nextToken
    }

    suspend fun getPlayInfo(
        subjectId: String,
        episode: Int,
        season: Int
    ): PlayInfo = withContext(Dispatchers.IO) {
        val rawId = parseRawId(subjectId)
        val meta = itemMetaCache[rawId]
        val isTv = meta?.type == "tvshow" || meta?.type == "series" || episode > 0

        var hlsUrl: String? = null
        var dashUrl: String? = null

        if (isTv && episode > 0) {
            val key = "${rawId}_S${season}_E${episode}"
            var cachedPair = episodeStreamCache[key]
            if (cachedPair == null) {
                getEpisodes(subjectId, season)
                cachedPair = episodeStreamCache[key]
            }
            hlsUrl = cachedPair?.first
            dashUrl = cachedPair?.second

            if (hlsUrl == null && dashUrl == null) {
                val epPair = episodeIdCache[key]
                if (epPair != null) {
                    val detailJson = getJson(buildWebApiUrl("/detail/video", mapOf("type" to epPair.second, "id" to epPair.first)))
                    val dataObj = detailJson?.optJSONObject("data") ?: detailJson
                    val parsed = parseStreamUrls(dataObj?.optJSONObject("stream"))
                    hlsUrl = parsed.first
                    dashUrl = parsed.second
                }
            }
        } else {
            hlsUrl = meta?.hlsUrl
            dashUrl = meta?.dashUrl
            if (hlsUrl == null && dashUrl == null) {
                val detailType = meta?.type ?: "movie"
                val detailJson = getJson(buildWebApiUrl("/detail/video", mapOf("type" to detailType, "id" to rawId)))
                    ?: getJson(buildWebApiUrl("/detail/video", mapOf("type" to "video", "id" to rawId)))
                val dataObj = detailJson?.optJSONObject("data") ?: detailJson
                val parsed = parseStreamUrls(dataObj?.optJSONObject("stream"))
                hlsUrl = parsed.first
                dashUrl = parsed.second
            }
        }

        val streams = mutableListOf<StreamItem>()
        if (!hlsUrl.isNullOrBlank()) {
            streams.add(
                StreamItem(
                    quality = "Auto (HLS)",
                    url = hlsUrl
                )
            )
        }
        if (!dashUrl.isNullOrBlank()) {
            streams.add(
                StreamItem(
                    quality = "Auto (DASH)",
                    url = dashUrl
                )
            )
        }

        val subtitles = parseHlsMediaTracks(rawId, hlsUrl)

        PlayInfo(
            streamList = streams,
            subTitleList = subtitles
        )
    }
}
