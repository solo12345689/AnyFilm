package com.example.data.network

import android.content.Context
import android.util.Log
import com.example.data.model.Episode
import com.example.data.model.EpisodeInfo
import com.example.data.model.MovieSubject
import com.example.data.model.PlayInfo
import com.example.data.model.ResourceDetector
import com.example.data.model.SeasonInfo
import com.example.data.model.StreamItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Client for PikaShow's `manoda.co` catalogs (`series`, `bollywood`, `hollywood`),
 * featuring an 8-hour disk + memory cache, background movie prefetching for search,
 * client-side search across all cached sections, and Layer A/B stream resolution.
 */
object PikaShowNetworkClient {

    private const val TAG = "PikaShowNetworkClient"
    private const val BASE_URL = "https://manoda.co"
    private const val API_KEY = "picashow-api-secret-key"
    private const val BUILD_VER = "2611111"
    private const val CACHE_TTL_MS = 8L * 60 * 60 * 1000 // 8 hours

    private val WEBVIEW_UA =
        "Mozilla/5.0 (Linux; Android 13; sdk_gphone_x86_64 Build/TE1A.220922.010; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/103.0.5060.71 Mobile Safari/537.36"
    private val SAFARI_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 13_5_1 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/13.1.1 Mobile/15E148 Safari/604.1"
    private val EXOPLAYER_UA = "null/2611111 (Linux;Android 13) ExoPlayerLib/2.18.1"

    private val gaid: String = UUID.randomUUID().toString()
    private val uuid: String = UUID.randomUUID().toString()
    private val bgScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile
    private var cacheDir: File? = null

    @Volatile
    private var hasReportedInit: Boolean = false

    private val sectionCache = ConcurrentHashMap<String, Pair<Long, List<MovieSubject>>>()
    private val rawItemMap = ConcurrentHashMap<String, Pair<Boolean, JSONObject>>() // id -> (isTvShow, json)

    private val client = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun init(context: Context) {
        if (cacheDir == null) {
            cacheDir = context.applicationContext.cacheDir
            prefetchSearchCatalogsInBackground()
        }
    }

    private fun hmacSha256Hex(canonical: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(API_KEY.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun buildV1Headers(method: String, path: String): Map<String, String> {
        val ts = (System.currentTimeMillis() / 1000L).toString()
        val canonical = "${method.uppercase()}\n$path\n$ts\n"
        val sig = hmacSha256Hex(canonical)
        val ua = "Pikashow/$BUILD_VER (Android 13; sdk_gphone_x86_64; Channel/pikashow; gaid/$gaid); Uuid/$uuid"
        return mapOf(
            "User-Agent" to ua,
            "X-API-Key" to API_KEY,
            "X-Timestamp" to ts,
            "X-Signature" to sig,
            "Connection" to "Keep-Alive"
        )
    }

    private fun ensureReportInit() {
        if (hasReportedInit) return
        try {
            val path = "/v1/api/report"
            val url = "$BASE_URL$path?event=init&uuid=$uuid&gaid=$gaid&version=$BUILD_VER&channel=pikashow"
            val reqBuilder = Request.Builder().url(url)
            buildV1Headers("GET", path).forEach { (k, v) -> reqBuilder.header(k, v) }
            client.newCall(reqBuilder.build()).execute().use {
                hasReportedInit = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Report init failed: ${e.message}")
        }
    }

    suspend fun getSeriesCatalog(forceRefresh: Boolean = false): List<MovieSubject> {
        return getSectionCatalog("series", isTvShow = true, forceRefresh = forceRefresh)
    }

    suspend fun getBollywoodCatalog(forceRefresh: Boolean = false): List<MovieSubject> {
        return getSectionCatalog("bollywood", isTvShow = false, forceRefresh = forceRefresh)
    }

    suspend fun getHollywoodCatalog(forceRefresh: Boolean = false): List<MovieSubject> {
        return getSectionCatalog("hollywood", isTvShow = false, forceRefresh = forceRefresh)
    }

    fun prefetchSearchCatalogsInBackground() {
        bgScope.launch {
            try {
                getSectionCatalog("series", isTvShow = true)
            } catch (_: Exception) {}
            try {
                getSectionCatalog("bollywood", isTvShow = false)
            } catch (_: Exception) {}
            try {
                getSectionCatalog("hollywood", isTvShow = false)
            } catch (_: Exception) {}
        }
    }

    private suspend fun getSectionCatalog(
        section: String,
        isTvShow: Boolean,
        forceRefresh: Boolean = false
    ): List<MovieSubject> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val memCached = sectionCache[section]
        if (!forceRefresh && memCached != null && memCached.second.isNotEmpty() && (now - memCached.first) < CACHE_TTL_MS) {
            return@withContext memCached.second
        }

        val diskFile = cacheDir?.let { File(it, "pikashow_${section}_cache.json") }
        if (!forceRefresh && diskFile != null && diskFile.exists()) {
            val age = now - diskFile.lastModified()
            if (age in 0 until CACHE_TTL_MS && diskFile.length() > 100) {
                try {
                    val raw = diskFile.readText(Charsets.UTF_8)
                    val parsed = parseCatalog(section, isTvShow, raw)
                    if (parsed.isNotEmpty()) {
                        sectionCache[section] = diskFile.lastModified() to parsed
                        return@withContext parsed
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Disk cache read error for $section: ${e.message}")
                }
            }
        }

        try {
            ensureReportInit()
            val path = "/v1/api/videos"
            val url = "$BASE_URL$path?type=$section&channel=pikashow"
            val reqBuilder = Request.Builder().url(url)
            buildV1Headers("GET", path).forEach { (k, v) -> reqBuilder.header(k, v) }
            val body = client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
            if (!body.isNullOrBlank()) {
                val parsed = parseCatalog(section, isTvShow, body)
                if (parsed.isNotEmpty()) {
                    sectionCache[section] = System.currentTimeMillis() to parsed
                    try {
                        diskFile?.writeText(body, Charsets.UTF_8)
                    } catch (_: Exception) {}
                    return@withContext parsed
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch PikaShow $section catalog: ${e.message}")
        }

        if (diskFile != null && diskFile.exists()) {
            try {
                val parsed = parseCatalog(section, isTvShow, diskFile.readText(Charsets.UTF_8))
                if (parsed.isNotEmpty()) {
                    sectionCache[section] = diskFile.lastModified() to parsed
                    return@withContext parsed
                }
            } catch (_: Exception) {}
        }

        memCached?.second ?: emptyList()
    }

    private fun parseCatalog(section: String, isTvShow: Boolean, rawJson: String): List<MovieSubject> {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("series") ?: root.optJSONArray("records") ?: return emptyList()
        val list = ArrayList<MovieSubject>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val title = obj.optString("t").trim()
            if (title.isEmpty()) continue
            val so = obj.opt("so")?.toString()?.takeIf { it.isNotBlank() && it != "null" } ?: i.toString()
            val id = if (section == "series") "pikashow_$so" else "pikashow_${section}_$so"
            val year = obj.opt("y")?.toString()?.takeIf { it.isNotBlank() && it != "0" && it != "null" }
            val genreList = obj.optString("g").split(",", "/").map { it.trim() }.filter { it.isNotEmpty() }
            val rawPoster = obj.optString("c").trim()
            val poster = com.example.util.ImageOptimizer.getOptimalUrl(rawPoster, 500)
            val desc = obj.optString("tg").trim()

            val detailArr = obj.optJSONArray("detail")
            val totalSeasons = if (isTvShow && detailArr != null && detailArr.length() > 0) detailArr.length() else 1

            rawItemMap[id] = isTvShow to obj
            list.add(
                MovieSubject(
                    id = id,
                    name = title,
                    poster = poster,
                    isTvShow = isTvShow,
                    totalSeasons = totalSeasons,
                    year = year,
                    genres = genreList,
                    description = desc
                )
            )
        }
        return list
    }

    suspend fun searchSeries(query: String): List<MovieSubject> = withContext(Dispatchers.IO) {
        val q = query.trim().lowercase()
        if (q.isBlank()) return@withContext emptyList()

        val allItems = coroutineScope {
            val dSeries = async { getSectionCatalog("series", isTvShow = true) }
            val dBolly = async { getSectionCatalog("bollywood", isTvShow = false) }
            val dHolly = async { getSectionCatalog("hollywood", isTvShow = false) }
            awaitAll(dSeries, dBolly, dHolly).flatten()
        }

        allItems
            .filter {
                it.name.lowercase().contains(q) ||
                    it.genres.any { g -> g.lowercase().contains(q) }
            }
            .distinctBy { it.id }
    }

    private suspend fun ensureLoadedForId(subjectId: String) {
        if (rawItemMap.containsKey(subjectId)) return
        when {
            subjectId.startsWith("pikashow_bollywood_") -> getSectionCatalog("bollywood", isTvShow = false)
            subjectId.startsWith("pikashow_hollywood_") -> getSectionCatalog("hollywood", isTvShow = false)
            else -> getSectionCatalog("series", isTvShow = true)
        }
    }

    suspend fun getDetail(subjectId: String): MovieSubject? = withContext(Dispatchers.IO) {
        ensureLoadedForId(subjectId)
        val entry = rawItemMap[subjectId] ?: return@withContext null
        val (isTvShow, obj) = entry
        val title = obj.optString("t").trim()
        val year = obj.opt("y")?.toString()?.takeIf { it.isNotBlank() && it != "0" && it != "null" }
        val genreList = obj.optString("g").split(",", "/").map { it.trim() }.filter { it.isNotEmpty() }
        val poster = obj.optString("c").trim()
        val desc = obj.optString("tg").trim()

        val seasons = mutableListOf<SeasonInfo>()
        if (isTvShow) {
            val detailArr = obj.optJSONArray("detail")
            if (detailArr != null) {
                for (i in 0 until detailArr.length()) {
                    val sObj = detailArr.optJSONObject(i) ?: continue
                    val sNum = sObj.opt("season")?.toString()?.filter { it.isDigit() }?.toIntOrNull() ?: (i + 1)
                    val epsArr = sObj.optJSONArray("episodes")
                    val epInfos = mutableListOf<EpisodeInfo>()
                    if (epsArr != null && epsArr.length() > 0) {
                        for (j in 0 until epsArr.length()) {
                            val eObj = epsArr.optJSONObject(j) ?: continue
                            val eNum = eObj.opt("e")?.toString()?.filter { it.isDigit() }?.toIntOrNull() ?: (j + 1)
                            epInfos.add(
                                EpisodeInfo(
                                    episode = eNum,
                                    title = "Episode $eNum",
                                    stillPath = poster
                                )
                            )
                        }
                    } else {
                        val epCount = sObj.optInt("episodes_count", 0).coerceAtLeast(0)
                        for (eNum in 1..epCount) {
                            epInfos.add(
                                EpisodeInfo(
                                    episode = eNum,
                                    title = "Episode $eNum",
                                    stillPath = poster
                                )
                            )
                        }
                    }
                    seasons.add(SeasonInfo(season = sNum, episodeList = epInfos))
                }
            }
        }

        val detectors = extractServerDetectors(obj, isTvShow)

        MovieSubject(
            id = subjectId,
            name = title,
            poster = poster,
            description = desc,
            year = year,
            genres = genreList,
            isTvShow = isTvShow,
            totalSeasons = seasons.size.coerceAtLeast(1),
            seasonList = seasons,
            resourceDetectors = detectors
        )
    }

    private fun extractServerDetectors(obj: JSONObject, isTvShow: Boolean): List<ResourceDetector> {
        val sampleNode: JSONObject? = if (!isTvShow) {
            obj
        } else {
            val detailArr = obj.optJSONArray("detail")
            val firstEp = detailArr?.optJSONObject(0)?.optJSONArray("episodes")?.optJSONObject(0)
            firstEp ?: obj
        }
        val rawLinks = extractRawLinks(sampleNode, isTvShow)
        return rawLinks.mapIndexed { idx, (label, _) ->
            ResourceDetector(
                resourceId = "pikashow_srv_$idx",
                name = label.ifBlank { "Server ${idx + 1}" }
            )
        }
    }

    private fun extractRawLinks(targetNode: JSONObject?, isTvShow: Boolean): List<Pair<String, String>> {
        if (targetNode == null) return emptyList()
        val rawLinks = mutableListOf<Pair<String, String>>()
        val seenUrls = mutableSetOf<String>()
        val clientUrls = targetNode.optJSONArray("clientUrls")
        if (clientUrls != null) {
            for (k in 0 until clientUrls.length()) {
                val linkObj = clientUrls.optJSONObject(k) ?: continue
                val label = linkObj.optString("label", "Server ${k + 1}")
                val u = linkObj.optString("url")
                if (u.isNotBlank() && seenUrls.add(u)) rawLinks.add(label to u)
            }
        }
        val encU = targetNode.optString("encU").ifBlank { targetNode.optString("encUrl") }
        if (encU.isNotBlank()) {
            for ((label, u) in decodeLayerA(encU)) {
                if (u.isNotBlank() && seenUrls.add(u)) {
                    val uniqueLabel = if (rawLinks.any { it.first.equals(label, ignoreCase = true) }) {
                        "Server${rawLinks.size + 1}"
                    } else label
                    rawLinks.add(uniqueLabel to u)
                }
            }
        }
        if (rawLinks.isEmpty() && !isTvShow) {
            val detailArr = targetNode.optJSONArray("detail")
            if (detailArr != null) {
                for (i in 0 until detailArr.length()) {
                    val u = detailArr.optJSONObject(i)?.optString("url") ?: ""
                    if (u.isNotBlank()) rawLinks.add("Server ${i + 1}" to u)
                }
            }
        }
        return rawLinks
    }

    suspend fun getEpisodes(subjectId: String, season: Int): List<Episode> = withContext(Dispatchers.IO) {
        val detail = getDetail(subjectId) ?: return@withContext emptyList()
        if (!detail.isTvShow) return@withContext emptyList()
        val seasonInfo = detail.seasonList.find { it.season == season } ?: detail.seasonList.firstOrNull()
        seasonInfo?.episodeList?.map { ep ->
            Episode(
                episodeId = "${subjectId}_S${season}_E${ep.episode}",
                title = ep.title,
                episodeNumber = ep.episode,
                seasonNumber = season,
                stillPath = detail.poster
            )
        } ?: emptyList()
    }

    suspend fun getPlayInfo(
        subjectId: String,
        season: Int,
        episode: Int,
        resourceId: String? = null
    ): PlayInfo = withContext(Dispatchers.IO) {
        ensureLoadedForId(subjectId)
        val entry = rawItemMap[subjectId] ?: return@withContext PlayInfo()
        val (isTvShow, obj) = entry

        val targetNode: JSONObject? = if (!isTvShow) {
            obj
        } else {
            val detailArr = obj.optJSONArray("detail") ?: return@withContext PlayInfo()
            var found: JSONObject? = null
            for (i in 0 until detailArr.length()) {
                val sObj = detailArr.optJSONObject(i) ?: continue
                val sNum = sObj.opt("season")?.toString()?.filter { it.isDigit() }?.toIntOrNull() ?: (i + 1)
                if (sNum == season || detailArr.length() == 1) {
                    val epsArr = sObj.optJSONArray("episodes") ?: continue
                    for (j in 0 until epsArr.length()) {
                        val eObj = epsArr.optJSONObject(j) ?: continue
                        val eNum = eObj.opt("e")?.toString()?.filter { it.isDigit() }?.toIntOrNull() ?: (j + 1)
                        if (eNum == episode) {
                            found = eObj
                            break
                        }
                    }
                }
                if (found != null) break
            }
            found ?: obj
        }

        if (targetNode == null) return@withContext PlayInfo()

        val rawLinks = extractRawLinks(targetNode, isTvShow)
        val requestedIdx = resourceId?.removePrefix("pikashow_srv_")?.toIntOrNull()
        val orderedLinks = if (requestedIdx != null && requestedIdx in rawLinks.indices) {
            listOf(rawLinks[requestedIdx])
        } else {
            rawLinks
        }

        val streams = mutableListOf<StreamItem>()
        for ((label, rawUrl) in orderedLinks) {
            val resolvedList = try {
                resolveStreamUrls(rawUrl, season.toString(), episode.toString(), label)
            } catch (_: Exception) {
                emptyList()
            }
            if (resolvedList.isNotEmpty()) {
                streams.addAll(resolvedList)
                // Return immediately once the primary server resolves so slow backup servers (e.g. streamtape) don't block startup
                if (requestedIdx == null) break
            }
        }

        PlayInfo(
            streamList = streams,
            subTitleList = emptyList()
        )
    }

    private fun decodeLayerA(encrypted: String): List<Pair<String, String>> {
        val xorKey = intArrayOf(12425, 12327)
        val sb = StringBuilder(encrypted.length)
        for (i in encrypted.indices) {
            sb.append((encrypted[i].code xor xorKey[i % 2]).toChar())
        }
        var decoded = sb.toString()
        val idx = decoded.indexOf("/v/")
        if (idx >= 0) {
            decoded = decoded.replaceRange(idx, idx + 3, "/e/")
        }
        val parts = decoded.split("$").map { it.trim().replace("\n", "") }.filter { it.isNotEmpty() }
        val result = mutableListOf<Pair<String, String>>()
        var server1Found = false
        var serverIdx = 2
        for (u in parts) {
            if (!server1Found && u.contains("pikachu.app&?sinku")) {
                result.add("Server1" to u)
                server1Found = true
            } else {
                result.add("Server$serverIdx" to u)
                serverIdx++
            }
        }
        return if (result.size > 1) result.filterNot { it.second.contains("/watch/") } else result
    }

    private fun rewriteEmbedHost(url: String, targetHost: String = "https://quske451vub.com"): String {
        return url
            .replace("https://fuckhimfuckyou.com", targetHost, ignoreCase = true)
            .replace("http://fuckhimfuckyou.com", targetHost, ignoreCase = true)
            .replace("https://awsindstream.com", targetHost, ignoreCase = true)
            .replace("http://awsindstream.com", targetHost, ignoreCase = true)
            .replace("https://quske451vub.com", targetHost, ignoreCase = true)
            .replace("https://hetka452fer.com", targetHost, ignoreCase = true)
    }

    private fun postPlaylistToken(
        origin: String,
        embedUrl: String,
        csrfKey: String,
        tokenOrUrl: String
    ): String? {
        val candidates = if (tokenOrUrl.startsWith("http")) {
            listOf(tokenOrUrl)
        } else {
            val clean = tokenOrUrl.trimStart('/')
            when {
                clean.startsWith("playlist/") && clean.endsWith(".txt") -> listOf("$origin/$clean")
                clean.startsWith("playlist/") -> listOf("$origin/$clean", "$origin/$clean.txt")
                clean.endsWith(".txt") -> listOf("$origin/playlist/$clean")
                else -> listOf("$origin/playlist/$clean.txt", "$origin/playlist/$clean")
            }
        }
        for (url in candidates) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .post("".toRequestBody(null))
                    .header("User-Agent", WEBVIEW_UA)
                    .header("Origin", origin)
                    .header("Referer", embedUrl)
                    .header("X-CSRF-TOKEN", csrfKey)
                    .build()
                val text = client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string()?.trim() else null
                }
                if (!text.isNullOrBlank()) return text
            } catch (_: Exception) {}
        }
        return null
    }

    private fun resolveStreamtapeUrl(rawUrl: String): List<StreamItem> {
        val candidates = listOf(
            rawUrl.replace("streamtape.com", "streamtape.site", ignoreCase = true),
            rawUrl
        ).distinct()
        val tokenRegex = Regex("""document\.getElementById\(['"](?:robotlink|norobotlink)['"]\)\.innerHTML\s*=\s*['"]([^'"]+)['"]\s*\+\s*\(['"]([^'"]+)['"]\)(?:\.substring\((\d+)\))?""")
        for (pageUrl in candidates) {
            try {
                val req = Request.Builder()
                    .url(pageUrl)
                    .header("User-Agent", WEBVIEW_UA)
                    .build()
                val html = client.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
                    ?: continue
                val m = tokenRegex.find(html) ?: continue
                val part1 = m.groupValues[1]
                val part2 = m.groupValues[2]
                val subIdx = m.groupValues.getOrNull(3)?.toIntOrNull() ?: 0
                val trimmed2 = if (subIdx in 0..part2.length) part2.substring(subIdx) else part2
                var videoUrl = (part1 + trimmed2).trim()
                if (videoUrl.startsWith("//")) videoUrl = "https:$videoUrl"
                else if (videoUrl.startsWith("/")) videoUrl = "https://streamtape.site$videoUrl"
                if (videoUrl.startsWith("http")) {
                    return listOf(StreamItem(quality = "Auto (Streamtape)", url = "$videoUrl&stream=1", cookie = "User-Agent=$WEBVIEW_UA"))
                }
            } catch (_: Exception) {}
        }
        return emptyList()
    }

    private fun resolveStreamUrls(rawUrl: String, season: String, episode: String, serverLabel: String): List<StreamItem> {
        if (rawUrl.contains("youtube.com") || rawUrl.contains("youtu.be")) {
            return emptyList()
        }

        if (rawUrl.contains("streamtape.", ignoreCase = true)) {
            return resolveStreamtapeUrl(rawUrl)
        }

        if (rawUrl.contains("pikachu.app&?sinku") || rawUrl.contains("/play/")) {
            val cleaned = rawUrl
                .replace("d=pikachu.app", "d=allmovielandapp.app")
                .replace("&?sinku", "")
                .replace("?sinku", "")
            val candidateUrls = listOf(
                rewriteEmbedHost(cleaned, "https://quske451vub.com"),
                rewriteEmbedHost(cleaned, "https://hetka452fer.com"),
                cleaned
            ).distinct()

            for (embedUrl in candidateUrls) {
                try {
                    val parsed = URI(embedUrl)
                    val origin = "${parsed.scheme}://${parsed.host}"
                    val req = Request.Builder()
                        .url(embedUrl)
                        .header("User-Agent", WEBVIEW_UA)
                        .header("Referer", "$origin/")
                        .build()
                    val html = client.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
                        ?: continue

                    val cfg = extractPlayerConfig(html) ?: continue
                    val csrfKey = cfg.optString("key")
                    val fileToken = cfg.optString("file")
                    if (fileToken.isBlank()) continue

                    val bodyText = postPlaylistToken(origin, embedUrl, csrfKey, fileToken) ?: continue

                    val cookieStr = "Referer=$origin/; Origin=$origin; User-Agent=$SAFARI_UA"
                    if (bodyText.contains(".m3u8") && !bodyText.startsWith("[")) {
                        return listOf(StreamItem(quality = "Auto ($serverLabel)", url = bodyText.trim('"'), cookie = cookieStr))
                    }

                    if (bodyText.startsWith("[")) {
                        val arr = JSONArray(bodyText)
                        val trackFiles = findEpisodeTracks(arr, season, episode)
                        if (trackFiles.isEmpty()) continue
                        val out = kotlinx.coroutines.runBlocking {
                            coroutineScope {
                                trackFiles.map { (trackTitle, tokenOrUrl) ->
                                    async(Dispatchers.IO) {
                                        val finalM3u8 = if (tokenOrUrl.startsWith("http") && !tokenOrUrl.contains("/playlist/")) {
                                            tokenOrUrl
                                        } else {
                                            postPlaylistToken(origin, embedUrl, csrfKey, tokenOrUrl)?.trim('"')
                                        }
                                        if (!finalM3u8.isNullOrBlank() && (finalM3u8.contains(".m3u8") || finalM3u8.startsWith("http"))) {
                                            val qLabel = if (trackFiles.size > 1) "$trackTitle • $serverLabel" else "Auto ($serverLabel)"
                                            StreamItem(quality = qLabel, url = finalM3u8, cookie = cookieStr)
                                        } else null
                                    }
                                }.awaitAll().filterNotNull()
                            }
                        }
                        if (out.isNotEmpty()) return out
                    }
                } catch (_: Exception) {
                    continue
                }
            }
            return emptyList()
        }

        // Do not pass unresolvable HTML embed pages directly to ExoPlayer
        if (rawUrl.contains("/e/") && !rawUrl.contains(".m3u8") && !rawUrl.contains(".mp4")) {
            return emptyList()
        }

        val parsed = try { URI(rawUrl) } catch (_: Exception) { null }
        val origin = if (parsed != null && parsed.scheme != null && parsed.host != null) {
            "${parsed.scheme}://${parsed.host}"
        } else ""
        val cookieStr = if (origin.isNotEmpty()) {
            "Referer=$origin/; Origin=$origin; User-Agent=$EXOPLAYER_UA"
        } else ""
        return listOf(StreamItem(quality = "Auto ($serverLabel)", url = rawUrl, cookie = cookieStr))
    }

    private fun extractPlayerConfig(html: String): JSONObject? {
        val patterns = listOf(
            Regex("""let\s+p3\s*=\s*(\{.*?\});""", RegexOption.DOT_MATCHES_ALL),
            Regex("""var\s+p3\s*=\s*(\{.*?\});""", RegexOption.DOT_MATCHES_ALL),
            Regex("""pcData\s*=\s*(\{.*?\});""", RegexOption.DOT_MATCHES_ALL),
            Regex("""new\s+HDVBPlayer\s*\(\s*(\{.*?\})\s*\)""", RegexOption.DOT_MATCHES_ALL)
        )
        for (pat in patterns) {
            val match = pat.find(html)?.groupValues?.getOrNull(1) ?: continue
            try {
                return JSONObject(match)
            } catch (_: Exception) {}
        }
        return null
    }

    private fun collectTracksRecursive(arr: JSONArray, out: MutableList<Pair<String, String>>) {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val f = obj.optString("file")
            if (f.isNotBlank()) {
                out.add((obj.optString("title").ifBlank { "Track ${out.size + 1}" }) to f)
            }
            val sub = obj.optJSONArray("folder")
            if (sub != null) {
                collectTracksRecursive(sub, out)
            }
        }
    }

    private fun findEpisodeTracks(arr: JSONArray, season: String, episode: String): List<Pair<String, String>> {
        val hasFolders = (0 until arr.length()).any { arr.optJSONObject(it)?.optJSONArray("folder") != null }
        if (!hasFolders) {
            val tracks = mutableListOf<Pair<String, String>>()
            collectTracksRecursive(arr, tracks)
            return tracks
        }

        val seasonNodes = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) {
            val node = arr.optJSONObject(i) ?: continue
            val idMatch = season == "0" || node.optString("id") == season || node.optString("title").contains("season $season", ignoreCase = true)
            if (idMatch) seasonNodes.add(node)
        }
        if (seasonNodes.isEmpty()) {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { seasonNodes.add(it) }
            }
        }

        val epNodes = JSONArray()
        val fallbackEpNodes = JSONArray()
        for (sNode in seasonNodes) {
            val folder = sNode.optJSONArray("folder") ?: continue
            for (j in 0 until folder.length()) {
                val epNode = folder.optJSONObject(j) ?: continue
                fallbackEpNodes.put(epNode)
                val epMatch = episode == "0" ||
                    epNode.optString("episode") == episode ||
                    epNode.optString("id").endsWith("-$episode") ||
                    epNode.optString("title").contains("$episode episode", ignoreCase = true)
                if (epMatch) {
                    epNodes.put(epNode)
                }
            }
        }

        val tracks = mutableListOf<Pair<String, String>>()
        collectTracksRecursive(if (epNodes.length() > 0) epNodes else fallbackEpNodes, tracks)
        return tracks
    }
}
