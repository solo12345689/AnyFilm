package com.example.data.network

import android.util.Base64
import android.util.Log
import com.example.data.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object CastleNetworkClient {

    private const val TAG = "CastleNetworkClient"

    private val BASE_URLS = listOf(
        "https://api.hwnou.com",
        "https://api.flucn.com",
        "https://api.fszcxy.com",
        "https://api.castlemov.in"
    )

    private const val CHANNEL = "IndiaA"
    private const val CLIENT_TYPE = "1"
    private const val LANG = "en-US"
    private const val PACKAGE_NAME = "com.external.castle"
    private const val APK_SIGN_KEY = "ED0955EB04E67A1D9F3305B95454FED485261475"
    private val JNI_SUFFIX = "T!BgJB".toByteArray(Charsets.UTF_8)
    private val JNI_SUFFIX_TV = "w4rQ=n".toByteArray(Charsets.UTF_8)

    private val httpClient = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var activeBaseUrl: String? = null

    @Volatile
    private var activeAesKey: ByteArray? = null

    @Volatile
    private var activeTvAesKey: ByteArray? = null

    private val detailCache = java.util.concurrent.ConcurrentHashMap<String, MovieSubject>()

    fun clearCache() {
        detailCache.clear()
    }

    val KNOWN_LANGUAGE_IDS = mapOf(
        "english" to "1003",
        "hindi" to "1018",
        "tamil" to "1033",
        "telugu" to "1037",
        "malayalam" to "1039",
        "kannada" to "1035",
        "marathi" to "1038",
        "punjabi" to "1063",
        "bengali" to "1041",
        "japanese" to "1004",
        "korean" to "1005",
        "chinese" to "1002"
    )

    // ── Key Resolution & AES Decryption ──────────────────────────────────────────

    @Synchronized
    private fun ensureKeysInitialized(): Boolean {
        if (activeBaseUrl != null && activeAesKey != null && activeTvAesKey != null) return true

        for (host in BASE_URLS) {
            try {
                // 1. Mobile Security Key (clientType 1)
                val urlMobile = "$host/v0.1/system/getSecurityKey/1?channel=$CHANNEL&clientType=$CLIENT_TYPE&lang=$LANG"
                val reqMobile = Request.Builder()
                    .url(urlMobile)
                    .header("User-Agent", "okhttp/4.9.0")
                    .build()

                val respMobile = httpClient.newCall(reqMobile).execute()
                if (respMobile.isSuccessful) {
                    val bodyMobile = respMobile.body?.string() ?: continue
                    val jsonMobile = JSONObject(bodyMobile)
                    if (jsonMobile.optInt("code") == 200) {
                        val keyB64Mobile = jsonMobile.getString("data")
                        val rawKeyMobile = Base64.decode(keyB64Mobile, Base64.DEFAULT)
                        val fullMobile = ByteArray(rawKeyMobile.size + JNI_SUFFIX.size)
                        System.arraycopy(rawKeyMobile, 0, fullMobile, 0, rawKeyMobile.size)
                        System.arraycopy(JNI_SUFFIX, 0, fullMobile, rawKeyMobile.size, JNI_SUFFIX.size)

                        val derivedMobile = ByteArray(16)
                        System.arraycopy(fullMobile, 0, derivedMobile, 0, minOf(16, fullMobile.size))

                        activeBaseUrl = host
                        activeAesKey = derivedMobile
                    }
                }

                // 2. TV Security Key (clientType 6)
                try {
                    val urlTv = "$host/v0.1/system/getSecurityKey/6?channel=$CHANNEL&clientType=6&lang=$LANG"
                    val reqTv = Request.Builder()
                        .url(urlTv)
                        .header("User-Agent", "okhttp/4.9.0")
                        .build()

                    val respTv = httpClient.newCall(reqTv).execute()
                    if (respTv.isSuccessful) {
                        val bodyTv = respTv.body?.string()
                        if (bodyTv != null) {
                            val jsonTv = JSONObject(bodyTv)
                            if (jsonTv.optInt("code") == 200) {
                                val keyB64Tv = jsonTv.getString("data")
                                val rawKeyTv = Base64.decode(keyB64Tv, Base64.DEFAULT)
                                val fullTv = ByteArray(rawKeyTv.size + JNI_SUFFIX_TV.size)
                                System.arraycopy(rawKeyTv, 0, fullTv, 0, rawKeyTv.size)
                                System.arraycopy(JNI_SUFFIX_TV, 0, fullTv, rawKeyTv.size, JNI_SUFFIX_TV.size)

                                val derivedTv = ByteArray(16)
                                System.arraycopy(fullTv, 0, derivedTv, 0, minOf(16, fullTv.size))
                                activeTvAesKey = derivedTv
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed TV key on $host: ${e.message}")
                }

                if (activeBaseUrl != null && activeAesKey != null) {
                    Log.i(TAG, "Castle connected to host: $host (tvKey: ${activeTvAesKey != null})")
                    return true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed host $host: ${e.message}")
            }
        }
        return false
    }

    private fun decryptPayload(encryptedB64: String, useTvKey: Boolean = false): JSONObject? {
        val primaryKey = (if (useTvKey) activeTvAesKey else activeAesKey) ?: activeAesKey ?: activeTvAesKey ?: return null
        val fallbackKey = if (primaryKey == activeTvAesKey) activeAesKey else activeTvAesKey

        val trimmed = encryptedB64.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return try { JSONObject(trimmed) } catch (_: Exception) { null }
        }

        try {
            val ct = Base64.decode(trimmed, Base64.DEFAULT)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val keySpec = SecretKeySpec(primaryKey, "AES")
            val ivSpec = IvParameterSpec(primaryKey)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
            val pt = cipher.doFinal(ct)
            return JSONObject(String(pt, Charsets.UTF_8))
        } catch (e: Exception) {
            if (fallbackKey != null) {
                try {
                    val ct = Base64.decode(trimmed, Base64.DEFAULT)
                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    val keySpec = SecretKeySpec(fallbackKey, "AES")
                    val ivSpec = IvParameterSpec(fallbackKey)
                    cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
                    val pt = cipher.doFinal(ct)
                    return JSONObject(String(pt, Charsets.UTF_8))
                } catch (_: Exception) {}
            }
            Log.e(TAG, "Decryption error: ${e.message}")
            return null
        }
    }

    val inMemoryPlaylists = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    private val movieSegmentCountCache = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun getInMemoryPlaylist(url: String?): ByteArray? {
        if (url.isNullOrBlank()) return null
        inMemoryPlaylists[url]?.let { return it }
        val stripped = url.substringBefore("?")
        inMemoryPlaylists[stripped]?.let { return it }
        return inMemoryPlaylists.entries.firstOrNull { (k, _) ->
            val kClean = k.substringBefore("?")
            kClean == stripped || (kClean.contains("/hls_mps/") && stripped.contains("/hls_mps/") &&
                    kClean.takeLast(30) == stripped.takeLast(30))
        }?.value
    }

    fun expandPreviewPlaylistInMemory(previewUrl: String): String? {
        return try {
            val req = Request.Builder()
                .url(previewUrl)
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            val rawContent = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string()
            } ?: return null
            val lines = rawContent.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val segLines = lines.filter { !it.startsWith("#") }
            if (segLines.isEmpty()) return null

            val lastSegUrl = segLines.last()
            val pattern = java.util.regex.Pattern.compile("""(\d+)\.(jpg|ts|mp4|aac)(\?.*)?$""")
            val matcher = pattern.matcher(lastSegUrl)
            if (!matcher.find()) return null

            val lastNum = matcher.group(1).toInt()
            val ext = matcher.group(2)
            val query = matcher.group(3) ?: ""
            val baseUrlPart = lastSegUrl.substring(0, matcher.start(1))

            // Extract movie hash key (e.g. /hls_mps/<hash>/...)
            val movieKey = if (baseUrlPart.contains("/hls_mps/")) {
                baseUrlPart.substringAfter("/hls_mps/").substringBefore("/")
            } else {
                baseUrlPart.substringBeforeLast("/").substringAfterLast("/")
            }

            fun segmentExists(num: Int): Boolean {
                val segUrl = "$baseUrlPart$num.$ext$query"
                return try {
                    val headReq = Request.Builder()
                        .url(segUrl)
                        .head()
                        .header("User-Agent", "okhttp/4.9.0")
                        .build()
                    httpClient.newCall(headReq).execute().use { it.isSuccessful }
                } catch (_: Exception) {
                    false
                }
            }

            var finalSeg = movieSegmentCountCache[movieKey]
            if (finalSeg == null) {
                // If last_num + 1 does not exist, content truly ends here
                if (!segmentExists(lastNum + 1)) return null

                // Fast exponential search for upper bound
                val step = 500
                var low = lastNum
                var high = lastNum + step
                while (segmentExists(high)) {
                    low = high
                    high += step
                }

                // Binary search between low and high
                while (low < high) {
                    val mid = (low + high + 1) / 2
                    if (segmentExists(mid)) {
                        low = mid
                    } else {
                        high = mid - 1
                    }
                }
                finalSeg = low
                movieSegmentCountCache[movieKey] = finalSeg
            }

            // Calculate average segment duration from existing #EXTINF tags
            var sumDur = 0.0
            var countDur = 0
            for (line in lines) {
                if (line.startsWith("#EXTINF:")) {
                    try {
                        val durStr = line.substringAfter(":").substringBefore(",")
                        sumDur += durStr.toDouble()
                        countDur++
                    } catch (_: Exception) {}
                }
            }
            val avgDur = if (countDur > 0) sumDur / countDur else 3.018
            val extinfLine = String.format(Locale.US, "#EXTINF:%.6f,", avgDur)

            val reconstructed = mutableListOf<String>()
            for (line in lines) {
                if (line == "#EXT-X-ENDLIST") continue
                reconstructed.add(line)
            }
            for (n in (lastNum + 1)..finalSeg) {
                reconstructed.add(extinfLine)
                reconstructed.add("$baseUrlPart$n.$ext$query")
            }
            reconstructed.add("#EXT-X-ENDLIST")

            val fullM3u8 = reconstructed.joinToString("\n")
            val bytes = fullM3u8.toByteArray(Charsets.UTF_8)
            inMemoryPlaylists[previewUrl] = bytes
            inMemoryPlaylists[previewUrl.substringBefore("?")] = bytes
            Log.i(TAG, "Successfully expanded preview m3u8 in RAM: ${segLines.size} -> ${finalSeg + 1} segments (${bytes.size} bytes)")
            fullM3u8
        } catch (e: Exception) {
            Log.e(TAG, "Error expanding preview m3u8 in RAM: ${e.message}")
            null
        }
    }

    private fun executeGet(endpoint: String, params: Map<String, String>): JSONObject? {
        if (!ensureKeysInitialized()) return null
        val base = activeBaseUrl ?: return null

        val httpUrlBuilder = "$base/$endpoint".toHttpUrlOrNull()?.newBuilder() ?: return null
        val allParams = params + mapOf(
            "channel" to CHANNEL,
            "clientType" to CLIENT_TYPE,
            "lang" to LANG,
            "packageName" to PACKAGE_NAME
        )
        for ((k, v) in allParams) {
            val encK = java.net.URLEncoder.encode(k, "UTF-8")
            val encV = java.net.URLEncoder.encode(v, "UTF-8")
            httpUrlBuilder.addEncodedQueryParameter(encK, encV)
        }
        val httpUrl = httpUrlBuilder.build()

        return try {
            val req = Request.Builder()
                .url(httpUrl)
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            val resp = httpClient.newCall(req).execute()
            val body = resp.body?.string() ?: return null
            decryptPayload(body)
        } catch (e: Exception) {
            Log.e(TAG, "GET $endpoint failed: ${e.message}")
            null
        }
    }

    private fun executePost(endpoint: String, params: Map<String, String>, bodyJson: JSONObject): JSONObject? {
        if (!ensureKeysInitialized()) return null
        val base = activeBaseUrl ?: return null

        val httpUrlBuilder = "$base/$endpoint".toHttpUrlOrNull()?.newBuilder() ?: return null
        val allParams = params + mapOf(
            "channel" to CHANNEL,
            "clientType" to CLIENT_TYPE,
            "lang" to LANG,
            "packageName" to PACKAGE_NAME
        )
        for ((k, v) in allParams) {
            val encK = java.net.URLEncoder.encode(k, "UTF-8")
            val encV = java.net.URLEncoder.encode(v, "UTF-8")
            httpUrlBuilder.addEncodedQueryParameter(encK, encV)
        }
        val httpUrl = httpUrlBuilder.build()

        return try {
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val body = bodyJson.toString().toRequestBody(mediaType)
            val req = Request.Builder()
                .url(httpUrl)
                .post(body)
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            val resp = httpClient.newCall(req).execute()
            val respBody = resp.body?.string() ?: return null
            decryptPayload(respBody)
        } catch (e: Exception) {
            Log.e(TAG, "POST $endpoint failed: ${e.message}")
            null
        }
    }

    // ── Public Provider Methods ──────────────────────────────────────────────────

    suspend fun getHomeSections(page: Int = 1): List<CategorySection> = withContext(Dispatchers.IO) {
        val params = mapOf(
            "locationId" to "1001",
            "mode" to "1",
            "page" to page.toString(),
            "size" to "30"
        )
        val json = executeGet("film-api/v0.1/category/home", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()

        val sections = mutableListOf<CategorySection>()
        val bannerCandidates = mutableListOf<MovieSubject>()

        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val rowName = row.optString("name", "Trending")
            val contents = row.optJSONArray("contents") ?: JSONArray()
            val items = mutableListOf<MovieSubject>()

            for (j in 0 until contents.length()) {
                val item = contents.optJSONObject(j) ?: continue
                val movie = mapContentItem(item) ?: continue
                items.add(movie)
                if (bannerCandidates.size < 6 && !movie.poster.isNullOrEmpty()) {
                    bannerCandidates.add(movie)
                }
            }

            if (items.isNotEmpty()) {
                sections.add(
                    CategorySection(
                        title = rowName,
                        type = "CASTLE_SECTION",
                        items = items
                    )
                )
            }
        }

        // Add hero banner at index 0
        if (bannerCandidates.isNotEmpty()) {
            sections.add(
                0,
                CategorySection(
                    title = "Banner",
                    type = "BANNER",
                    items = bannerCandidates
                )
            )
        }

        sections
    }

    suspend fun getCategorySections(categoryId: Int, page: Int = 1): List<CategorySection> = withContext(Dispatchers.IO) {
        if (categoryId == 0) {
            return@withContext getHomeSections(page)
        }

        when (categoryId) {
            2 -> { // Movies
                val movieTitles = listOf(
                    "Watch Popular Movies",
                    "Bollywood Movie",
                    "Tollywood Movies",
                    "Hottest International Film",
                    "Marvel Universe",
                    "Fantasy and Adventure",
                    "Horror, Supernatural & Thriller",
                    "Popular Comedy",
                    "Crime, Investigation & Mystery",
                    "Most Romantic Movie&Series"
                )
                val homeSec = getHomeSections(1)
                val filtered = homeSec.filter { sec ->
                    sec.type != "BANNER" && movieTitles.any { title -> sec.title.contains(title, ignoreCase = true) }
                }
                val allMovies = getCategoryList(2, page = 1, size = 60)
                val bannerCandidates = (filtered.firstOrNull()?.items ?: allMovies).take(6)
                val sections = mutableListOf<CategorySection>()
                if (bannerCandidates.isNotEmpty()) {
                    sections.add(CategorySection(title = "Banner", type = "BANNER", items = bannerCandidates))
                }
                if (allMovies.isNotEmpty()) {
                    sections.add(CategorySection(title = "Trending Movies", type = "CASTLE_SECTION", items = allMovies.take(20)))
                }
                sections.addAll(filtered)
                sections
            }
            1 -> { // Series
                val seriesTitles = listOf(
                    "Popular WebSeries",
                    "Hot Erotic Series",
                    "Reality Shows",
                    "Crazy Short Shows",
                    "Most Watching Trending Now"
                )
                val homeSec = getHomeSections(1)
                val filtered = homeSec.filter { sec ->
                    sec.type != "BANNER" && seriesTitles.any { title -> sec.title.contains(title, ignoreCase = true) }
                }
                val allSeries = getCategoryList(1, page = 1, size = 60)
                val bannerCandidates = (filtered.firstOrNull()?.items ?: allSeries).take(6)
                val sections = mutableListOf<CategorySection>()
                if (bannerCandidates.isNotEmpty()) {
                    sections.add(CategorySection(title = "Banner", type = "BANNER", items = bannerCandidates))
                }
                if (allSeries.isNotEmpty()) {
                    sections.add(CategorySection(title = "Popular Web Series", type = "CASTLE_SECTION", items = allSeries.take(20)))
                }
                sections.addAll(filtered)
                sections
            }
            5 -> { // Anime
                val allAnime = getCategoryList(5, page = 1, size = 80)
                val bannerCandidates = allAnime.take(6)
                val sections = mutableListOf<CategorySection>()
                if (bannerCandidates.isNotEmpty()) {
                    sections.add(CategorySection(title = "Banner", type = "BANNER", items = bannerCandidates))
                }
                if (allAnime.isNotEmpty()) {
                    sections.add(CategorySection(title = "Trending Anime", type = "CASTLE_SECTION", items = allAnime.take(15)))
                }
                val topRated = allAnime.sortedByDescending { it.rating?.toDoubleOrNull() ?: 0.0 }.take(15)
                if (topRated.isNotEmpty()) {
                    sections.add(CategorySection(title = "Top Rated Anime", type = "CASTLE_SECTION", items = topRated))
                }
                val actionAnime = allAnime.filter { a -> a.genres.any { it.contains("action", ignoreCase = true) || it.contains("adventure", ignoreCase = true) } }
                if (actionAnime.isNotEmpty()) {
                    sections.add(CategorySection(title = "Action & Adventure Anime", type = "CASTLE_SECTION", items = actionAnime))
                }
                val comedyAnime = allAnime.filter { a -> a.genres.any { it.contains("comedy", ignoreCase = true) } }
                if (comedyAnime.isNotEmpty()) {
                    sections.add(CategorySection(title = "Comedy & Slice of Life", type = "CASTLE_SECTION", items = comedyAnime))
                }
                val fantasyAnime = allAnime.filter { a -> a.genres.any { it.contains("fantasy", ignoreCase = true) || it.contains("science fiction", ignoreCase = true) || it.contains("sci-fi", ignoreCase = true) } }
                if (fantasyAnime.isNotEmpty()) {
                    sections.add(CategorySection(title = "Fantasy & Sci-Fi Anime", type = "CASTLE_SECTION", items = fantasyAnime))
                }
                val romanceAnime = allAnime.filter { a -> a.genres.any { it.contains("romance", ignoreCase = true) || it.contains("drama", ignoreCase = true) } }
                if (romanceAnime.isNotEmpty()) {
                    sections.add(CategorySection(title = "Romance & Drama Anime", type = "CASTLE_SECTION", items = romanceAnime))
                }
                sections
            }
            else -> {
                val items = getCategoryList(categoryId, page = page, size = 40)
                val bannerCandidates = items.take(6)
                val sections = mutableListOf<CategorySection>()
                if (bannerCandidates.isNotEmpty()) {
                    sections.add(CategorySection(title = "Banner", type = "BANNER", items = bannerCandidates))
                }
                sections.add(CategorySection(title = "Featured", type = "CASTLE_SECTION", items = items))
                sections
            }
        }
    }

    suspend fun getCategoryList(typeId: Int, page: Int = 1, size: Int = 30): List<MovieSubject> = withContext(Dispatchers.IO) {
        val params = mutableMapOf(
            "mode" to "0",
            "page" to page.toString(),
            "size" to size.toString()
        )
        if (typeId > 0) {
            params["items[0].level"] = "1"
            params["items[0].value"] = typeId.toString()
        }

        val json = executeGet("film-api/v1.1.0/movie/getMovieBySearchCondition", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()

        val list = mutableListOf<MovieSubject>()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            list.add(movie)
        }
        list
    }


    suspend fun getOttContent(platformId: Int, page: Int = 1, size: Int = 30): List<MovieSubject> = withContext(Dispatchers.IO) {
        val params = mutableMapOf(
            "mode" to "0",
            "page" to page.toString(),
            "size" to size.toString(),
            "items[0].level" to "8",
            "items[0].value" to platformId.toString()
        )
        val json = executeGet("film-api/v1.1.0/movie/getMovieBySearchCondition", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()
        val list = mutableListOf<MovieSubject>()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            list.add(movie)
        }
        list
    }


    suspend fun getOttFilteredContent(platformId: Int, typeId: Int? = null, genreId: Int? = null, page: Int = 1, size: Int = 30): List<MovieSubject> = withContext(Dispatchers.IO) {
        val params = mutableMapOf(
            "mode" to "0",
            "page" to page.toString(),
            "size" to size.toString(),
            "items[0].level" to "8",
            "items[0].value" to platformId.toString()
        )
        var idx = 1
        if (typeId != null) {
            params["items[$idx].level"] = "1"
            params["items[$idx].value"] = typeId.toString()
            idx++
        }
        if (genreId != null) {
            params["items[$idx].level"] = "4"
            params["items[$idx].value"] = genreId.toString()
            idx++
        }
        val json = executeGet("film-api/v1.1.0/movie/getMovieBySearchCondition", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()
        val list = mutableListOf<MovieSubject>()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            list.add(movie)
        }
        list
    }


    suspend fun getRecommendations(movieId: String): List<MovieSubject> = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val params = mapOf(
            "movieId" to cleanId,
            "mode" to "1",
            "rating" to "0"
        )
        val json = executeGet("film-api/v0.1/movie/getRecommend", params) ?: return@withContext emptyList()
        val dataArr = json.optJSONArray("data") ?: return@withContext emptyList()
        val list = mutableListOf<MovieSubject>()
        for (i in 0 until dataArr.length()) {
            val item = dataArr.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            if (movie.id != "castle_$cleanId" && movie.id != cleanId) {
                list.add(movie)
            }
        }
        list
    }

    suspend fun search(query: String, page: Int = 1): List<MovieSubject> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val params = mapOf(
            "keyword" to query,
            "mode" to "1",
            "page" to page.toString(),
            "size" to "30"
        )
        val json = executeGet("film-api/v1.1.0/movie/searchByKeyword", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()

        val list = mutableListOf<MovieSubject>()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            list.add(movie)
        }
        list
    }


    suspend fun getDetail(movieId: String): MovieSubject? = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val cached = detailCache[cleanId] ?: detailCache["castle_$cleanId"]
        if (cached != null) return@withContext cached

        val params = mapOf("movieId" to cleanId)
        val json = executeGet("film-api/v1.9.9/movie", params) ?: return@withContext null
        val dataObj = json.optJSONObject("data") ?: return@withContext null

        val idStr = dataObj.optString("id", cleanId)
        val title = dataObj.optString("title", dataObj.optString("name", "Unknown"))
        val score = dataObj.optDouble("score", 0.0)
        val scoreStr = if (score > 0) String.format(Locale.US, "%.1f", score) else null
        val brief = dataObj.optString("briefIntroduction", dataObj.optString("introduction", ""))
        val movieType = dataObj.optInt("movieType", 2)
        val isTv = movieType in listOf(1, 3, 5)

        val coverV = dataObj.optString("coverVerticalImage", dataObj.optString("coverImage", ""))
        val coverH = dataObj.optString("coverHorizontalImage", coverV)

        val publishTime = dataObj.optLong("publishTime", 0L)
        val yearStr = if (publishTime > 0) {
            try {
                SimpleDateFormat("yyyy", Locale.US).format(Date(publishTime))
            } catch (_: Exception) { null }
        } else null

        // Genres
        val tagsArr = dataObj.optJSONArray("tags")
        val genres = mutableListOf<String>()
        if (tagsArr != null) {
            for (i in 0 until tagsArr.length()) {
                val tagObj = tagsArr.optJSONObject(i)
                val tagName = tagObj?.optString("name")
                if (!tagName.isNullOrBlank()) genres.add(tagName)
            }
        }

        // Cast
        val castList = mutableListOf<CastMember>()
        val actorsArr = dataObj.optJSONArray("actors")
        if (actorsArr != null) {
            for (i in 0 until minOf(8, actorsArr.length())) {
                val act = actorsArr.optJSONObject(i) ?: continue
                val name = act.optString("name")
                val avatar = act.optString("avatar", "")
                if (!name.isNullOrBlank()) castList.add(CastMember(name = name, role = "Actor", avatar = avatar))
            }
        }

        // Seasons & Episodes
        val seasonsArr = dataObj.optJSONArray("seasons")
        val episodesArr = dataObj.optJSONArray("episodes")
        val seasonInfoList = mutableListOf<SeasonInfo>()

        val currentEpList = mutableListOf<EpisodeInfo>()
        if (episodesArr != null && episodesArr.length() > 0) {
            for (i in 0 until episodesArr.length()) {
                val epObj = episodesArr.optJSONObject(i) ?: continue
                val epNum = epObj.optInt("number", i + 1)
                val epTitle = epObj.optString("title", "Episode $epNum")
                val epStill = epObj.optString("coverImage", coverH)
                currentEpList.add(
                    EpisodeInfo(
                        episode = epNum,
                        title = epTitle,
                        stillPath = epStill,
                        duration = "45 min"
                    )
                )
            }
        }

        if (seasonsArr != null && seasonsArr.length() > 0) {
            var matchedCurrentSeason = false
            for (i in 0 until seasonsArr.length()) {
                val sObj = seasonsArr.optJSONObject(i) ?: continue
                val sNum = sObj.optInt("number", i + 1)
                val sMovieId = sObj.optString("movieId")
                val isCurrentSeason = (!matchedCurrentSeason && sMovieId == cleanId) ||
                    (!matchedCurrentSeason && i == 0 && currentEpList.isNotEmpty() &&
                        (0 until seasonsArr.length()).none { idx -> seasonsArr.optJSONObject(idx)?.optString("movieId") == cleanId })
                if (isCurrentSeason && currentEpList.isNotEmpty()) {
                    matchedCurrentSeason = true
                    seasonInfoList.add(SeasonInfo(season = sNum, episodeList = currentEpList))
                } else {
                    // Single placeholder episode per season until selected
                    seasonInfoList.add(
                        SeasonInfo(
                            season = sNum,
                            episodeList = listOf(EpisodeInfo(episode = 1, title = "Episode 1", stillPath = coverH))
                        )
                    )
                }
            }
        } else if (currentEpList.isNotEmpty()) {
            seasonInfoList.add(SeasonInfo(season = 1, episodeList = currentEpList))
        }

        // Available audio / language tracks & ResourceDetectors
        val detectorsList = mutableListOf<ResourceDetector>()
        val dubsList = mutableListOf<String>()

        val firstEpObj = episodesArr?.optJSONObject(0)
        val tracksArr = firstEpObj?.optJSONArray("tracks")
        if (tracksArr != null && tracksArr.length() > 0) {
            for (i in 0 until tracksArr.length()) {
                val tObj = tracksArr.optJSONObject(i) ?: continue
                val lId = tObj.optString("languageId")
                val lName = tObj.optString("languageName")
                if (lId.isNotBlank() && lName.isNotBlank() && detectorsList.none { it.resourceId == lId }) {
                    detectorsList.add(ResourceDetector(resourceId = lId, name = lName))
                    dubsList.add(lName)
                }
            }
        }

        val languagesArr = dataObj.optJSONArray("languages")
        if (languagesArr != null && languagesArr.length() > 0) {
            for (i in 0 until languagesArr.length()) {
                val lName = languagesArr.optString(i)
                if (lName.isNotBlank() && detectorsList.none { it.name.equals(lName, ignoreCase = true) }) {
                    val lId = KNOWN_LANGUAGE_IDS[lName.lowercase()] ?: lName
                    detectorsList.add(ResourceDetector(resourceId = lId, name = lName))
                    dubsList.add(lName)
                }
            }
        }

        if (seasonsArr != null && seasonsArr.length() > 0) {
            for (sIdx in 0 until minOf(seasonsArr.length(), 4)) {
                val sObj = seasonsArr.optJSONObject(sIdx) ?: continue
                val sMovieId = sObj.optString("movieId")
                if (!sMovieId.isNullOrBlank() && sMovieId != cleanId) {
                    try {
                        val sJson = executeGet("film-api/v1.9.9/movie", mapOf("movieId" to sMovieId))
                        val sData = sJson?.optJSONObject("data")
                        val sLangs = sData?.optJSONArray("languages")
                        if (sLangs != null) {
                            for (i in 0 until sLangs.length()) {
                                val lName = sLangs.optString(i)
                                if (lName.isNotBlank() && detectorsList.none { it.name.equals(lName, ignoreCase = true) }) {
                                    val lId = KNOWN_LANGUAGE_IDS[lName.lowercase()] ?: lName
                                    detectorsList.add(ResourceDetector(resourceId = lId, name = lName))
                                    dubsList.add(lName)
                                }
                            }
                        }
                        val sEps = sData?.optJSONArray("episodes")
                        val sTracks = sEps?.optJSONObject(0)?.optJSONArray("tracks")
                        if (sTracks != null) {
                            for (i in 0 until sTracks.length()) {
                                val tObj = sTracks.optJSONObject(i) ?: continue
                                val lId = tObj.optString("languageId")
                                val lName = tObj.optString("languageName")
                                if (lId.isNotBlank() && lName.isNotBlank() && detectorsList.none { it.resourceId == lId }) {
                                    detectorsList.add(ResourceDetector(resourceId = lId, name = lName))
                                    dubsList.add(lName)
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
        }

        val subject = MovieSubject(
            id = "castle_$idStr",
            name = title,
            poster = coverV,
            backdrop = coverH,
            description = brief,
            rating = scoreStr,
            year = yearStr,
            genres = genres,
            isTvShow = isTv,
            totalSeasons = if (seasonInfoList.isNotEmpty()) seasonInfoList.size else 1,
            cast = castList,
            dubs = dubsList,
            seasonList = seasonInfoList,
            resourceDetectors = detectorsList
        )

        detailCache[idStr] = subject
        detailCache["castle_$idStr"] = subject
        subject
    }

    suspend fun getEpisodes(movieId: String, season: Int): List<Episode> = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val params = mapOf("movieId" to cleanId)
        val json = executeGet("film-api/v1.9.9/movie", params) ?: return@withContext emptyList()
        val dataObj = json.optJSONObject("data") ?: return@withContext emptyList()

        var targetMovieId = cleanId
        val seasonsArr = dataObj.optJSONArray("seasons")
        if (seasonsArr != null && seasonsArr.length() > 0) {
            for (i in 0 until seasonsArr.length()) {
                val sObj = seasonsArr.optJSONObject(i) ?: continue
                if (sObj.optInt("number", i + 1) == season) {
                    targetMovieId = sObj.optString("movieId", cleanId)
                    break
                }
            }
        }

        // Fetch detail for that season if different
        val targetDataObj = if (targetMovieId != cleanId) {
            val sJson = executeGet("film-api/v1.9.9/movie", mapOf("movieId" to targetMovieId))
            sJson?.optJSONObject("data") ?: dataObj
        } else dataObj

        val episodesArr = targetDataObj.optJSONArray("episodes") ?: return@withContext emptyList()
        val coverH = targetDataObj.optString("coverHorizontalImage", "")
        val result = mutableListOf<Episode>()

        // Discover and update audio tracks/languages from episodes for the subject
        try {
            val cachedSub = detailCache[cleanId] ?: detailCache["castle_$cleanId"]
            if (cachedSub != null && episodesArr.length() > 0) {
                val ep0 = episodesArr.optJSONObject(0)
                val epTracks = ep0?.optJSONArray("tracks")
                if (epTracks != null && epTracks.length() > 0) {
                    val currentDets = cachedSub.resourceDetectors.toMutableList()
                    var added = false
                    for (tIdx in 0 until epTracks.length()) {
                        val tObj = epTracks.optJSONObject(tIdx) ?: continue
                        val lId = tObj.optString("languageId")
                        val lName = tObj.optString("languageName")
                        if (lId.isNotBlank() && lName.isNotBlank() && currentDets.none { it.resourceId == lId }) {
                            currentDets.add(ResourceDetector(resourceId = lId, name = lName))
                            added = true
                        }
                    }
                    if (added) {
                        val updated = cachedSub.copy(resourceDetectors = currentDets)
                        detailCache[cleanId] = updated
                        detailCache["castle_$cleanId"] = updated
                    }
                }
            }
        } catch (_: Exception) {}

        for (i in 0 until episodesArr.length()) {
            val epObj = episodesArr.optJSONObject(i) ?: continue
            val epNum = epObj.optInt("number", i + 1)
            val epId = epObj.optString("id")
            val epTitle = epObj.optString("title", "Episode $epNum")
            val epStill = epObj.optString("coverImage", coverH)

            result.add(
                Episode(
                    episodeId = "castle_${targetMovieId}_$epId",
                    title = epTitle,
                    episodeNumber = epNum,
                    seasonNumber = season,
                    stillPath = epStill,
                    duration = "45 min"
                )
            )
        }
        result
    }

    suspend fun getPlayInfo(
        movieId: String,
        episodeNumber: Int = 1,
        seasonNumber: Int = 1,
        resourceId: String? = null
    ): PlayInfo = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val detailParams = mapOf("movieId" to cleanId)
        val detailJson = executeGet("film-api/v1.9.9/movie", detailParams)
        val dataObj = detailJson?.optJSONObject("data")

        var targetMovieId = cleanId
        val seasonsArr = dataObj?.optJSONArray("seasons")
        if (seasonsArr != null && seasonsArr.length() > 0) {
            for (i in 0 until seasonsArr.length()) {
                val sObj = seasonsArr.optJSONObject(i) ?: continue
                if (sObj.optInt("number") == seasonNumber) {
                    targetMovieId = sObj.optString("movieId", cleanId)
                    break
                }
            }
        }

        val targetDataObj = if (targetMovieId != cleanId) {
            val sJson = executeGet("film-api/v1.9.9/movie", mapOf("movieId" to targetMovieId))
            sJson?.optJSONObject("data") ?: dataObj
        } else dataObj

        val episodesArr = targetDataObj?.optJSONArray("episodes")
        var epId = targetMovieId
        var foundEp: JSONObject? = null
        if (episodesArr != null && episodesArr.length() > 0) {
            foundEp = (0 until episodesArr.length()).mapNotNull { episodesArr.optJSONObject(it) }
                .find { it.optInt("number") == episodeNumber } ?: episodesArr.optJSONObject(0)
            epId = foundEp?.optString("id", targetMovieId) ?: targetMovieId
        }

        // Determine languageId if requested
        var langId: String? = null
        if (!resourceId.isNullOrBlank()) {
            if (resourceId.all { it.isDigit() }) {
                langId = resourceId
            } else {
                val tracks = foundEp?.optJSONArray("tracks")
                if (tracks != null) {
                    for (i in 0 until tracks.length()) {
                        val t = tracks.optJSONObject(i) ?: continue
                        if (t.optString("languageName").equals(resourceId, ignoreCase = true) ||
                            t.optString("languageId") == resourceId ||
                            t.optString("abbreviate").equals(resourceId, ignoreCase = true)) {
                            langId = t.optString("languageId")
                            break
                        }
                    }
                }
                if (langId == null) {
                    langId = KNOWN_LANGUAGE_IDS[resourceId.lowercase()]
                }
            }
        }

        // Call getVideo2
        val body = JSONObject().apply {
            put("mode", "1")
            put("appMarket", "GuanWang")
            put("clientType", CLIENT_TYPE)
            put("woolUser", "false")
            put("apkSignKey", APK_SIGN_KEY)
            put("androidVersion", "13")
            put("movieId", targetMovieId)
            put("episodeId", epId)
            put("isNewUser", "true")
            put("resolution", "2") // 720p base
            put("packageName", PACKAGE_NAME)
            if (!langId.isNullOrBlank()) {
                put("languageId", langId)
            }
        }

        val vidJson = executePost("film-api/v2.0.1/movie/getVideo2", emptyMap(), body) ?: return@withContext PlayInfo()
        val streamData = vidJson.optJSONObject("data") ?: return@withContext PlayInfo()
        val baseVideoUrl = streamData.optString("videoUrl")
        if (baseVideoUrl.isBlank()) return@withContext PlayInfo()

        val isPreview = streamData.optBoolean("isPreview", false) || baseVideoUrl.contains("index_preview")
        if (isPreview) {
            expandPreviewPlaylistInMemory(baseVideoUrl)
        }

        val streams = mutableListOf<StreamItem>()
        val subtitles = mutableListOf<SubtitleItem>()

        val isSignedUrl = baseVideoUrl.contains("Signature=", ignoreCase = true) ||
            baseVideoUrl.contains("KeyName=", ignoreCase = true) ||
            baseVideoUrl.contains("Expires=", ignoreCase = true)

        // Try 1080p CDN upgrade (replace /720/ with /1080/) only for unsigned URLs
        var fhd1080Url: String? = null
        if (!isSignedUrl && baseVideoUrl.contains("/720/")) {
            val candidate1080 = baseVideoUrl.replace("/720/", "/1080/")
            try {
                val probeReq = Request.Builder().url(candidate1080).head().header("User-Agent", "okhttp/4.9.0").build()
                val is1080Ok = httpClient.newCall(probeReq).execute().use { it.isSuccessful }
                if (is1080Ok) {
                    fhd1080Url = candidate1080
                    if (isPreview) {
                        expandPreviewPlaylistInMemory(candidate1080)
                    }
                }
            } catch (_: Exception) {}
        }

        if (!fhd1080Url.isNullOrEmpty()) {
            streams.add(StreamItem(quality = "1080p", url = fhd1080Url))
        }
        streams.add(StreamItem(quality = "720p", url = baseVideoUrl))
        // Do NOT rewrite path segments on signed CDN URLs (breaks Google-Edge-Cache Signature -> 403 Error 98)
        if (!isSignedUrl && baseVideoUrl.contains("/720/")) {
            val p480 = baseVideoUrl.replace("/720/", "/480/")
            if (isPreview) {
                expandPreviewPlaylistInMemory(p480)
            }
            streams.add(StreamItem(quality = "480p", url = p480))
        }

        // Subtitles
        val subsArr = streamData.optJSONArray("subtitles")
        if (subsArr != null) {
            for (i in 0 until subsArr.length()) {
                val s = subsArr.optJSONObject(i) ?: continue
                val subUrl = s.optString("url")
                val langTitle = s.optString("title", "English")
                if (subUrl.isNotBlank()) {
                    subtitles.add(SubtitleItem(language = langTitle, url = subUrl, format = "vtt"))
                }
            }
        }

        PlayInfo(streamList = streams, subTitleList = subtitles)
    }

    private fun mapContentItem(item: JSONObject): MovieSubject? {
        val idVal = if (item.has("movieId") && item.optString("movieId").isNotBlank() && item.optString("movieId") != "null" && item.optString("movieId") != "0") {
            item.optString("movieId")
        } else {
            item.optString("id", item.optString("redirectId", ""))
        }
        if (idVal.isBlank() || idVal == "null") return null

        val title = item.optString("title", item.optString("name", "Unknown"))
        val cover = item.optString("coverVerticalImage").ifBlank {
            item.optString("coverImage").ifBlank { "" }
        }
        val coverH = item.optString("coverHorizontalImage").ifBlank { cover }
        val score = item.optDouble("score", 0.0)
        val scoreStr = if (score > 0) String.format(Locale.US, "%.1f", score) else null
        val movieType = item.optInt("movieType", 2)
        val isTv = movieType in listOf(1, 3, 5)

        val pubTime = item.optLong("publishTime", 0L)
        val yearStr = if (pubTime > 0) {
            try {
                SimpleDateFormat("yyyy", Locale.US).format(Date(pubTime))
            } catch (_: Exception) { null }
        } else {
            item.optString("movieTypeName").takeIf { it.isNotBlank() }
        }

        val tagsArr = item.optJSONArray("tags")
        val genres = mutableListOf<String>()
        if (tagsArr != null) {
            for (i in 0 until tagsArr.length()) {
                val tObj = tagsArr.optJSONObject(i)
                val tName = tObj?.optString("name") ?: tagsArr.optString(i)
                if (!tName.isNullOrBlank()) genres.add(tName.trim())
            }
        }

        return MovieSubject(
            id = "castle_$idVal",
            name = title,
            poster = cover,
            backdrop = coverH,
            rating = scoreStr,
            year = yearStr,
            genres = genres,
            isTvShow = isTv
        )
    }

    // ── User Auth & Profile ──────────────────────────────────────────────────────

    data class CastleAuthResult(
        val token: String,
        val uid: String,
        val nickname: String,
        val email: String,
        val avatar: String = ""
    )

    fun getApiKey(uid: String): String {
        if (uid.length < 12) return uid
        val digitSum = uid.sumOf { it.digitToIntOrNull() ?: 0 }
        val i9 = (digitSum + 6) % 8
        return uid.substring(uid.length - i9) + uid.substring(0, 12 - i9)
    }

    private fun md5(input: String): String {
        val md = java.security.MessageDigest.getInstance("MD5")
        val bytes = md.digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }.lowercase(Locale.US)
    }

    suspend fun sendEmailLoginCode(email: String): Boolean = withContext(Dispatchers.IO) {
        if (!ensureKeysInitialized()) return@withContext false
        val base = activeBaseUrl ?: return@withContext false
        val params = sortedMapOf(
            "channel" to CHANNEL,
            "channelName" to CHANNEL,
            "clientType" to "1",
            "countryCode" to "IN",
            "email" to email.trim(),
            "packageName" to PACKAGE_NAME
        )
        val queryString = params.entries.joinToString("&") { "${it.key}=${it.value}" }
        val sign = md5(queryString)

        val body = JSONObject().apply {
            params.forEach { (k, v) -> put(k, if (k == "clientType") 1 else v) }
            put("sign", sign)
        }

        val url = "$base/film-passport/v1.8.0/user/sendEmailLoginCode"
        try {
            val req = Request.Builder()
                .url(url)
                .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("User-Agent", "okhttp/4.12.0")
                .header("version", "2.1.3")
                .header("clientType", "1")
                .build()
            val resp = httpClient.newCall(req).execute()
            val respStr = resp.body?.string() ?: return@withContext false
            val dec = decryptPayload(respStr) ?: JSONObject(respStr)
            dec.optInt("code") == 200
        } catch (e: Exception) {
            Log.e(TAG, "sendEmailLoginCode failed: ${e.message}")
            false
        }
    }

    suspend fun loginWithEmailCode(email: String, code: String): CastleAuthResult? = withContext(Dispatchers.IO) {
        if (!ensureKeysInitialized()) return@withContext null
        val base = activeBaseUrl ?: return@withContext null
        val deviceId = UUID.randomUUID().toString()
        val guid = deviceId.replace("-", "")

        val body = JSONObject().apply {
            put("code", code.trim())
            put("deviceId", deviceId)
            put("deviceName", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            put("deviceModel", android.os.Build.MODEL)
            put("deviceType", 1)
            put("clientType", 1)
            put("channel", CHANNEL)
            put("channelName", CHANNEL)
            put("packageName", PACKAGE_NAME)
            put("countryCode", "IN")
            put("version", "2.1.3")
            put("email", email.trim())
            put("guid", guid)
        }

        val url = "$base/film-passport/v1.8.0/user/loginForEmail"
        try {
            val req = Request.Builder()
                .url(url)
                .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("User-Agent", "okhttp/4.12.0")
                .header("version", "2.1.3")
                .header("clientType", "1")
                .build()
            val resp = httpClient.newCall(req).execute()
            val respStr = resp.body?.string() ?: return@withContext null
            val dec = decryptPayload(respStr) ?: JSONObject(respStr)
            if (dec.optInt("code") == 200) {
                val dataObj = dec.optJSONObject("data") ?: return@withContext null
                val token = dataObj.optString("token")
                val uid = dataObj.optString("uid")
                val nickname = dataObj.optString("nickname", "CastleUser")
                val userEmail = dataObj.optString("email", email)

                // Skip init profile setup dialog if needed
                if (dataObj.optInt("userInfoIsInitialized") == 0) {
                    try {
                        val skipReq = Request.Builder()
                            .url("$base/film-passport/v1.1/user/skipSetUserInitProfile?clientType=6&packageName=com.gxnet.castle.indiatv&channel=IndiaA&lang=en-US")
                            .post("{}".toRequestBody("application/json".toMediaType()))
                            .header("User-Agent", "okhttp/4.9.0")
                            .header("Authorization", token)
                            .build()
                        httpClient.newCall(skipReq).execute()
                    } catch (_: Exception) {}
                }

                CastleAuthResult(
                    token = token,
                    uid = uid,
                    nickname = nickname,
                    email = userEmail
                )
            } else null
        } catch (e: Exception) {
            Log.e(TAG, "loginWithEmailCode failed: ${e.message}")
            null
        }
    }

    suspend fun updateProfile(
        nickname: String,
        avatarUrl: String? = null,
        token: String,
        uid: String
    ): Boolean = withContext(Dispatchers.IO) {
        if (!ensureKeysInitialized()) return@withContext false
        val base = activeBaseUrl ?: return@withContext false
        val pkg = "com.gxnet.castle.indiatv"
        val clientType = "6"

        val formParams = sortedMapOf<String, String>()
        if (nickname.isNotBlank()) formParams["nickname"] = nickname
        if (!avatarUrl.isNullOrBlank()) formParams["userImg"] = avatarUrl
        formParams["packageName"] = pkg

        val apikey = getApiKey(uid)
        val ts = System.currentTimeMillis().toString()
        val nonce = UUID.randomUUID().toString().replace("-", "")

        val signMap = sortedMapOf<String, String>()
        signMap.putAll(formParams)
        signMap["apikey"] = apikey
        signMap["nonce"] = nonce
        signMap["timestamp"] = ts

        val sbkey = signMap.entries.joinToString("&") { "${it.key}=${it.value}" }
        val sign = md5(sbkey)

        val formBodyBuilder = okhttp3.FormBody.Builder()
        formParams.forEach { (k, v) -> formBodyBuilder.add(k, v) }
        val formBody = formBodyBuilder.build()

        val url = "$base/film-passport/v2.0.7/user/updateUserProfile?clientType=$clientType&packageName=$pkg&channel=IndiaA&lang=en-US"
        try {
            val req = Request.Builder()
                .url(url)
                .post(formBody)
                .header("version", "1.9.9")
                .header("clientType", clientType)
                .header("deviceId", UUID.randomUUID().toString())
                .header("guid", UUID.randomUUID().toString().replace("-", ""))
                .header("channel", "IndiaA")
                .header("timestamp", ts)
                .header("nonce", nonce)
                .header("sign", sign)
                .header("Authorization", token)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            val resp = httpClient.newCall(req).execute()
            val respStr = resp.body?.string() ?: return@withContext false
            val dec = decryptPayload(respStr) ?: JSONObject(respStr)
            dec.optInt("code") == 200
        } catch (e: Exception) {
            Log.e(TAG, "updateProfile failed: ${e.message}")
            false
        }
    }

    suspend fun uploadAvatar(imageBytes: ByteArray, token: String): String? = withContext(Dispatchers.IO) {
        if (!ensureKeysInitialized()) return@withContext null
        val base = activeBaseUrl ?: return@withContext null
        val mediaType = "image/jpeg".toMediaType()
        val body = okhttp3.MultipartBody.Builder()
            .setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("avatarFile", "avatar.jpg", imageBytes.toRequestBody(mediaType))
            .build()

        val url = "$base/film-api/v0.1/comment/uploadImage?clientType=1&packageName=$PACKAGE_NAME&channel=official&lang=en-US"
        try {
            val req = Request.Builder()
                .url(url)
                .post(body)
                .header("Authorization", token)
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            val resp = httpClient.newCall(req).execute()
            val respStr = resp.body?.string() ?: return@withContext null
            val dec = decryptPayload(respStr) ?: JSONObject(respStr)
            if (dec.optInt("code") == 200) {
                dec.optString("data")
            } else null
        } catch (e: Exception) {
            Log.e(TAG, "uploadAvatar failed: ${e.message}")
            null
        }
    }

    // ── Watchlist / Movie Library ───────────────────────────────────────────────

    private fun callSignedPost(
        endpoint: String,
        bodyMap: Map<String, Any>,
        token: String,
        uid: String
    ): JSONObject? {
        if (!ensureKeysInitialized()) return null
        val base = activeBaseUrl ?: return null
        val pkg = "com.gxnet.castle.indiatv"
        val clientType = "6"

        val bodyWithPkg = bodyMap.toMutableMap()
        if (!bodyWithPkg.containsKey("packageName")) {
            bodyWithPkg["packageName"] = pkg
        }

        val apikey = getApiKey(uid)
        val ts = System.currentTimeMillis().toString()
        val nonce = UUID.randomUUID().toString().replace("-", "")

        val signMap = sortedMapOf<String, String>()
        bodyWithPkg.forEach { (k, v) ->
            if (v.toString().isNotBlank() && v.toString() != "null") {
                signMap[k] = v.toString()
            }
        }
        signMap["apikey"] = apikey
        signMap["nonce"] = nonce
        signMap["timestamp"] = ts

        val sbkey = signMap.entries.joinToString("&") { "${it.key}=${it.value}" }
        val sign = md5(sbkey)

        val jsonBody = JSONObject()
        bodyWithPkg.forEach { (k, v) -> jsonBody.put(k, v) }

        val url = "$base/$endpoint?clientType=$clientType&packageName=$pkg&channel=IndiaA&lang=en-US"
        return try {
            val req = Request.Builder()
                .url(url)
                .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
                .header("version", "1.9.9")
                .header("clientType", clientType)
                .header("deviceId", UUID.randomUUID().toString())
                .header("guid", UUID.randomUUID().toString().replace("-", ""))
                .header("channel", "IndiaA")
                .header("timestamp", ts)
                .header("nonce", nonce)
                .header("sign", sign)
                .header("Authorization", token)
                .header("Content-Type", "application/json")
                .header("User-Agent", "okhttp/4.9.0")
                .build()
            val resp = httpClient.newCall(req).execute()
            val respStr = resp.body?.string() ?: return null
            decryptPayload(respStr, useTvKey = true) ?: JSONObject(respStr)
        } catch (e: Exception) {
            Log.e(TAG, "callSignedPost $endpoint failed: ${e.message}")
            null
        }
    }

    suspend fun getWatchlist(token: String, uid: String, page: Int = 1): List<MovieSubject> = withContext(Dispatchers.IO) {
        val body = mapOf("page" to page, "size" to 50, "mode" to 0)
        val dec = callSignedPost("film-api/v0.1/movielibrary/get", body, token, uid) ?: return@withContext emptyList()
        val dataObj = dec.optJSONObject("data") ?: return@withContext emptyList()
        val rows = dataObj.optJSONArray("rows") ?: return@withContext emptyList()
        val list = mutableListOf<MovieSubject>()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            val movie = mapContentItem(item) ?: continue
            list.add(movie)
        }
        list.distinctBy { it.id }
    }


    suspend fun addToWatchlist(movieId: String, token: String, uid: String): Boolean = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val dec = callSignedPost("film-api/v0.1/movielibrary/add", mapOf("movieId" to cleanId), token, uid)
        dec?.optInt("code") == 200
    }

    suspend fun removeFromWatchlist(movieId: String, token: String, uid: String): Boolean = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val dec = callSignedPost("film-api/v0.1/movielibrary/deleteByMovieId", mapOf("movieId" to cleanId), token, uid)
        dec?.optInt("code") == 200
    }

    suspend fun isMovieInWatchlist(movieId: String, token: String, uid: String): Boolean = withContext(Dispatchers.IO) {
        val cleanId = movieId.removePrefix("castle_")
        val dec = callSignedPost("film-api/v0.1/movielibrary/getStatusByMovieId", mapOf("movieId" to cleanId), token, uid)
        dec?.optJSONObject("data")?.optBoolean("exists", false) ?: false
    }
}
