package com.example.data.network

import androidx.compose.ui.graphics.Color
import com.example.R
import com.example.data.model.MovieSubject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.util.concurrent.TimeUnit

data class OttPlatform(
    val id: String,
    val name: String,
    val iconRes: Int,
    val brandColor: Color,
    val bgGradientTop: Color,
    val watchProviderId: Int? = null,
    val networkId: Int? = null,
    val companyId: Int? = null,
    val castlePlatformId: Int? = null
)

object TmdbOttService {
    private val plainClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val dohDns = object : Dns {
        private val fallbackIps = listOf(
            InetAddress.getByName("3.175.86.50"),
            InetAddress.getByName("3.175.86.37"),
            InetAddress.getByName("3.175.86.103"),
            InetAddress.getByName("3.175.86.67")
        )

        override fun lookup(hostname: String): List<InetAddress> {
            try {
                val appDoh = AppDohDns.lookup(hostname)
                if (appDoh.isNotEmpty()) return appDoh
            } catch (_: Exception) {}

            try {
                val sys = Dns.SYSTEM.lookup(hostname)
                if (sys.isNotEmpty()) return sys
            } catch (_: Exception) {}

            if (hostname.contains("themoviedb.org")) {
                try {
                    val req = Request.Builder()
                        .url("https://dns.google/resolve?name=$hostname&type=A")
                        .build()
                    val resp = plainClient.newCall(req).execute().use { r ->
                        if (r.isSuccessful) r.body?.string() else null
                    }
                    if (resp != null) {
                        val obj = JSONObject(resp)
                        val ans = obj.optJSONArray("Answer")
                        val list = mutableListOf<InetAddress>()
                        if (ans != null) {
                            for (i in 0 until ans.length()) {
                                val item = ans.getJSONObject(i)
                                if (item.optInt("type") == 1) {
                                    val ip = item.optString("data")
                                    if (ip.isNotBlank()) {
                                        list.add(InetAddress.getByName(ip))
                                    }
                                }
                            }
                        }
                        if (list.isNotEmpty()) return list
                    }
                } catch (_: Exception) {}

                return fallbackIps
            }

            return Dns.SYSTEM.lookup(hostname)
        }
    }

    private val client = OkHttpClient.Builder()
        .dns(dohDns)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val API_KEYS = listOf(
        "15d2ea6d0dc1d476efbca3eba2b9bbfb",
        "3e20e76d6d210b6cb128d17d233b64dc",
        "203f18d6bdc16a8e9a1fa73a6c6da6bc"
    )

    val movieBoxPlatforms = listOf(
        OttPlatform(
            id = "netflix",
            name = "Netflix",
            iconRes = R.drawable.ic_ott_netflix,
            brandColor = Color(0xFFE50914),
            bgGradientTop = Color(0xFF260608),
            watchProviderId = 8,
            networkId = 213
        ),
        OttPlatform(
            id = "prime",
            name = "Prime Video",
            iconRes = R.drawable.ic_ott_prime,
            brandColor = Color(0xFF00A8E1),
            bgGradientTop = Color(0xFF0C1826),
            watchProviderId = 119,
            networkId = 1024
        ),
        OttPlatform(
            id = "hotstar",
            name = "JioHotstar",
            iconRes = R.drawable.ic_ott_hotstar,
            brandColor = Color(0xFF8338EC),
            bgGradientTop = Color(0xFF1B0E38),
            watchProviderId = 2336,
            networkId = 2739
        ),
        OttPlatform(
            id = "pikashow",
            name = "PikaShow",
            iconRes = R.drawable.ic_ott_pikashow,
            brandColor = Color(0xFFFBBF24),
            bgGradientTop = Color(0xFF261A05)
        ),
        OttPlatform(
            id = "mxplayer",
            name = "MX Player",
            iconRes = R.drawable.ic_ott_mxplayer,
            brandColor = Color(0xFF0088FF),
            bgGradientTop = Color(0xFF061A33),
            watchProviderId = 515
        ),
        OttPlatform(
            id = "appletv",
            name = "Apple TV+",
            iconRes = R.drawable.ic_ott_appletv,
            brandColor = Color(0xFFFFFFFF),
            bgGradientTop = Color(0xFF1A1A1E),
            watchProviderId = 350,
            networkId = 2552
        ),
        OttPlatform(
            id = "hbo",
            name = "HBO",
            iconRes = R.drawable.ic_ott_hbo,
            brandColor = Color(0xFF5822B4),
            bgGradientTop = Color(0xFF140D2E),
            networkId = 49,
            companyId = 174
        ),
        OttPlatform(
            id = "sonyliv",
            name = "Sony LIV",
            iconRes = R.drawable.ic_ott_sonyliv,
            brandColor = Color(0xFFFF9900),
            bgGradientTop = Color(0xFF1E1408),
            watchProviderId = 237
        ),
        OttPlatform(
            id = "zee5",
            name = "ZEE5",
            iconRes = R.drawable.ic_ott_zee5,
            brandColor = Color(0xFFE81C76),
            bgGradientTop = Color(0xFF1F0815),
            watchProviderId = 232
        )
    )

    val castlePlatforms = listOf(
        OttPlatform(
            id = "castle_netflix",
            name = "Netflix",
            iconRes = R.drawable.ic_ott_netflix,
            brandColor = Color(0xFFE50914),
            bgGradientTop = Color(0xFF260608),
            castlePlatformId = 5
        ),
        OttPlatform(
            id = "castle_disney",
            name = "Disney+ Hotstar",
            iconRes = R.drawable.ic_ott_disney,
            brandColor = Color(0xFF0C2054),
            bgGradientTop = Color(0xFF081232),
            castlePlatformId = 19
        ),
        OttPlatform(
            id = "castle_prime",
            name = "Prime Video",
            iconRes = R.drawable.ic_ott_prime,
            brandColor = Color(0xFF00A8E1),
            bgGradientTop = Color(0xFF0C1826),
            castlePlatformId = 22
        ),
        OttPlatform(
            id = "castle_zee5",
            name = "ZEE5",
            iconRes = R.drawable.ic_ott_zee5,
            brandColor = Color(0xFFE81C76),
            bgGradientTop = Color(0xFF1F0815),
            castlePlatformId = 20
        ),
        OttPlatform(
            id = "castle_mxplayer",
            name = "MX Player",
            iconRes = R.drawable.ic_ott_mxplayer,
            brandColor = Color(0xFF0056FF),
            bgGradientTop = Color(0xFF0A1C40),
            castlePlatformId = 9
        ),
        OttPlatform(
            id = "castle_crunchyroll",
            name = "Crunchyroll",
            iconRes = R.drawable.ic_ott_crunchyroll,
            brandColor = Color(0xFFF47521),
            bgGradientTop = Color(0xFF2E1505),
            castlePlatformId = 26
        )
    )

    val allPlatforms: List<OttPlatform> get() = movieBoxPlatforms

    private fun makeRequest(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryTmdb(endpoint: String, params: String): List<MovieSubject> {
        var json: String? = null
        for (key in API_KEYS) {
            val url = "https://api.themoviedb.org/3/$endpoint?api_key=$key&$params"
            json = makeRequest(url)
            if (json != null) break
        }
        if (json == null) return emptyList()

        return parseTmdbResults(json, isTv = endpoint.contains("/tv"))
    }

    private fun parseTmdbResults(jsonStr: String, isTv: Boolean): List<MovieSubject> {
        val list = mutableListOf<MovieSubject>()
        try {
            val root = JSONObject(jsonStr)
            val results = root.optJSONArray("results") ?: return emptyList()
            for (i in 0 until results.length()) {
                val item = results.getJSONObject(i)
                val id = item.optLong("id")
                val title = if (isTv) item.optString("name") else item.optString("title")
                val origTitle = if (isTv) item.optString("original_name") else item.optString("original_title")
                val name = if (title.isNotBlank()) title else origTitle
                val posterPath = item.optString("poster_path")
                val backdropPath = item.optString("backdrop_path")
                val overview = item.optString("overview")
                val voteAvg = item.optDouble("vote_average", 0.0)
                val dateStr = if (isTv) item.optString("first_air_date") else item.optString("release_date")
                val year = if (dateStr.length >= 4) dateStr.substring(0, 4) else null

                val posterUrl = if (posterPath.isNotBlank() && posterPath != "null") {
                    "https://image.tmdb.org/t/p/w500$posterPath"
                } else if (backdropPath.isNotBlank() && backdropPath != "null") {
                    "https://image.tmdb.org/t/p/w500$backdropPath"
                } else ""

                val backdropUrl = if (backdropPath.isNotBlank() && backdropPath != "null") {
                    "https://image.tmdb.org/t/p/w1280$backdropPath"
                } else null

                if (name.isNotBlank() && posterUrl.isNotBlank()) {
                    list.add(
                        MovieSubject(
                            id = "tmdb_$id",
                            name = name,
                            poster = posterUrl,
                            description = overview,
                            rating = if (voteAvg > 0.0) String.format("%.1f", voteAvg) else null,
                            year = year,
                            isTvShow = isTv,
                            backdrop = backdropUrl
                        )
                    )
                }
            }
        } catch (_: Exception) {}
        return list
    }

    suspend fun getTopMovies(platform: OttPlatform): List<MovieSubject> = withContext(Dispatchers.IO) {
        val paramBuilder = StringBuilder("sort_by=popularity.desc&page=1")
        if (platform.watchProviderId != null) {
            paramBuilder.append("&watch_region=IN&with_watch_providers=${platform.watchProviderId}")
        } else if (platform.companyId != null) {
            paramBuilder.append("&with_companies=${platform.companyId}")
        }
        queryTmdb("discover/movie", paramBuilder.toString()).take(10)
    }

    suspend fun getTopShows(platform: OttPlatform): List<MovieSubject> = withContext(Dispatchers.IO) {
        val paramBuilder = StringBuilder("sort_by=popularity.desc&page=1")
        if (platform.networkId != null) {
            paramBuilder.append("&with_networks=${platform.networkId}")
        } else if (platform.watchProviderId != null) {
            paramBuilder.append("&watch_region=IN&with_watch_providers=${platform.watchProviderId}")
        }
        queryTmdb("discover/tv", paramBuilder.toString()).take(10)
    }

    suspend fun getRecentlyAdded(platform: OttPlatform, page: Int = 1): List<MovieSubject> = withContext(Dispatchers.IO) {
        val paramBuilder = StringBuilder("sort_by=popularity.desc&page=$page")
        if (platform.watchProviderId != null) {
            paramBuilder.append("&watch_region=IN&with_watch_providers=${platform.watchProviderId}")
        } else if (platform.networkId != null) {
            paramBuilder.append("&with_networks=${platform.networkId}")
        } else if (platform.companyId != null) {
            paramBuilder.append("&with_companies=${platform.companyId}")
        }
        queryTmdb("discover/movie", paramBuilder.toString())
    }

    suspend fun getPopularShows(platform: OttPlatform): List<MovieSubject> = withContext(Dispatchers.IO) {
        val paramBuilder = StringBuilder("sort_by=popularity.desc&page=2")
        if (platform.networkId != null) {
            paramBuilder.append("&with_networks=${platform.networkId}")
        } else if (platform.watchProviderId != null) {
            paramBuilder.append("&watch_region=IN&with_watch_providers=${platform.watchProviderId}")
        }
        queryTmdb("discover/tv", paramBuilder.toString())
    }

    suspend fun getGenreContent(platform: OttPlatform, genreId: Int, isTv: Boolean = false): List<MovieSubject> = withContext(Dispatchers.IO) {
        val endpoint = if (isTv) "discover/tv" else "discover/movie"
        val paramBuilder = StringBuilder("sort_by=popularity.desc&with_genres=$genreId&page=1")
        if (platform.watchProviderId != null) {
            paramBuilder.append("&watch_region=IN&with_watch_providers=${platform.watchProviderId}")
        } else if (platform.networkId != null && isTv) {
            paramBuilder.append("&with_networks=${platform.networkId}")
        } else if (platform.companyId != null) {
            paramBuilder.append("&with_companies=${platform.companyId}")
        }
        queryTmdb(endpoint, paramBuilder.toString())
    }

    suspend fun searchPlatform(platform: OttPlatform, query: String): List<MovieSubject> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val movies = queryTmdb("search/movie", "query=$encoded&page=1")
        val shows = queryTmdb("search/tv", "query=$encoded&page=1")
        (movies + shows).sortedByDescending { it.rating?.toDoubleOrNull() ?: 0.0 }
    }

    private val starRatingCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun fetchStarRating(title: String, isTv: Boolean): String? = withContext(Dispatchers.IO) {
        val cleanTitle = title.replace(Regex("\\[.*?\\]|\\(.*?\\)"), "").trim()
        if (cleanTitle.isBlank()) return@withContext null
        val cacheKey = "${if (isTv) "tv" else "mv"}_${cleanTitle.lowercase()}"
        starRatingCache[cacheKey]?.let { return@withContext it.ifEmpty { null } }

        val encoded = java.net.URLEncoder.encode(cleanTitle, "UTF-8")
        val endpoint = if (isTv) "search/tv" else "search/movie"
        var json: String? = null
        for (key in API_KEYS) {
            val url = "https://api.themoviedb.org/3/$endpoint?api_key=$key&query=$encoded&language=en-US&page=1"
            json = makeRequest(url)
            if (json != null) break
        }
        if (json == null) return@withContext null
        try {
            val results = JSONObject(json).optJSONArray("results") ?: return@withContext null
            val first = results.optJSONObject(0) ?: return@withContext null
            val voteAvg = first.optDouble("vote_average", 0.0)
            val formatted = if (voteAvg > 0.0) String.format(java.util.Locale.US, "%.1f", voteAvg) else ""
            starRatingCache[cacheKey] = formatted
            formatted.ifEmpty { null }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchTitleMetadata(title: String, isTv: Boolean): Pair<List<Int>, String?> = withContext(Dispatchers.IO) {
        val cleanTitle = title.replace(Regex("\\[.*?\\]|\\(.*?\\)"), "").trim()
        if (cleanTitle.isBlank()) return@withContext Pair(emptyList(), null)
        val encoded = java.net.URLEncoder.encode(cleanTitle, "UTF-8")
        val endpoint = if (isTv) "search/tv" else "search/movie"
        var json: String? = null
        for (key in API_KEYS) {
            val url = "https://api.themoviedb.org/3/$endpoint?api_key=$key&query=$encoded&language=en-US&page=1"
            json = makeRequest(url)
            if (json != null) break
        }
        if (json == null) return@withContext Pair(emptyList(), null)
        try {
            val results = JSONObject(json).optJSONArray("results") ?: return@withContext Pair(emptyList(), null)
            val first = results.optJSONObject(0) ?: return@withContext Pair(emptyList(), null)
            val genreArr = first.optJSONArray("genre_ids")
            val genres = mutableListOf<Int>()
            if (genreArr != null) {
                for (i in 0 until genreArr.length()) {
                    genres.add(genreArr.optInt(i))
                }
            }
            val origLang = first.optString("original_language").takeIf { it.isNotBlank() }
            Pair(genres, origLang)
        } catch (_: Exception) {
            Pair(emptyList(), null)
        }
    }

    suspend fun discoverRecentReleases(
        isTv: Boolean,
        genreIds: List<Int>,
        language: String?,
        isAnime: Boolean
    ): List<MovieSubject> = withContext(Dispatchers.IO) {
        val cal = java.util.Calendar.getInstance()
        cal.add(java.util.Calendar.DAY_OF_YEAR, -30)
        val dateFormat = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        val minDate = dateFormat.format(cal.time)
        val today = dateFormat.format(java.util.Date())

        val endpoint = if (isTv) "discover/tv" else "discover/movie"
        val dateParam = if (isTv) "first_air_date" else "primary_release_date"

        val params = StringBuilder("language=en-US&sort_by=popularity.desc&page=1&vote_count.gte=5")
        params.append("&$dateParam.gte=$minDate&$dateParam.lte=$today")

        if (isAnime) {
            params.append("&with_genres=16&with_original_language=ja")
        } else {
            if (genreIds.isNotEmpty()) {
                params.append("&with_genres=${genreIds.take(2).joinToString("|")}")
            }
            if (!language.isNullOrBlank()) {
                params.append("&with_original_language=$language")
            }
        }
        val strictResults = queryTmdb(endpoint, params.toString())
        if (strictResults.size >= 8) return@withContext strictResults

        // Broaden window (180 days) & drop strict language filter if recent niche results are sparse
        val calBroad = java.util.Calendar.getInstance()
        calBroad.add(java.util.Calendar.DAY_OF_YEAR, -180)
        val broadMinDate = dateFormat.format(calBroad.time)
        val broadParams = StringBuilder("language=en-US&sort_by=popularity.desc&page=1&vote_count.gte=20")
        broadParams.append("&$dateParam.gte=$broadMinDate&$dateParam.lte=$today")
        if (isAnime) {
            broadParams.append("&with_genres=16&with_original_language=ja")
        } else if (genreIds.isNotEmpty()) {
            broadParams.append("&with_genres=${genreIds.take(2).joinToString("|")}")
        }
        val broadResults = queryTmdb(endpoint, broadParams.toString())
        val combined = (strictResults + broadResults).distinctBy { it.id }
        if (combined.size >= 5) return@withContext combined

        val trendingEndpoint = if (isTv) "trending/tv/week" else "trending/movie/week"
        val trendingResults = queryTmdb(trendingEndpoint, "language=en-US")
        (combined + trendingResults).distinctBy { it.id }
    }

    private val posterFallbackCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun searchPosterUrl(rawTitle: String, isTvShow: Boolean): String? = withContext(Dispatchers.IO) {
        val cleaned = rawTitle
            .replace(Regex("\\[.*?\\]|\\(.*?\\)"), " ")
            .replace(Regex("(?i)\\b(hindi|english|tamil|telugu|dual|dubbed|dub|sub|season\\s*\\d+|s\\d+)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return@withContext null

        val cacheKey = "${isTvShow}_${cleaned.lowercase()}"
        posterFallbackCache[cacheKey]?.let { return@withContext it.ifEmpty { null } }

        val encoded = java.net.URLEncoder.encode(cleaned, "UTF-8")
        val endpoint = if (isTvShow) "search/tv" else "search/movie"
        var json: String? = null
        for (key in API_KEYS) {
            val url = "https://api.themoviedb.org/3/$endpoint?api_key=$key&query=$encoded&language=en-US&include_adult=false&page=1"
            json = makeRequest(url)
            if (json != null) break
        }
        if (json == null) {
            // Fallback to multi search if tv/movie specific returned null
            for (key in API_KEYS) {
                val url = "https://api.themoviedb.org/3/search/multi?api_key=$key&query=$encoded&language=en-US&include_adult=false&page=1"
                json = makeRequest(url)
                if (json != null) break
            }
        }
        if (json == null) return@withContext null

        try {
            val root = JSONObject(json)
            val results = root.optJSONArray("results") ?: return@withContext null
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val posterPath = item.optString("poster_path")
                if (posterPath.isNotBlank() && posterPath != "null") {
                    val fullUrl = "https://image.tmdb.org/t/p/w500$posterPath"
                    posterFallbackCache[cacheKey] = fullUrl
                    return@withContext fullUrl
                }
            }
        } catch (_: Exception) {}
        posterFallbackCache[cacheKey] = ""
        null
    }

    suspend fun searchSuggestions(query: String, animeOnly: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()
        val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
        var json: String? = null
        for (key in API_KEYS) {
            val url = "https://api.themoviedb.org/3/search/multi?api_key=$key&query=$encoded&language=en-US&include_adult=false&page=1"
            json = makeRequest(url)
            if (json != null) break
        }
        if (json == null) return@withContext emptyList()

        val titles = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        try {
            val root = JSONObject(json)
            val results = root.optJSONArray("results") ?: return@withContext emptyList()
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val mediaType = item.optString("media_type")
                if (mediaType != "movie" && mediaType != "tv") continue
                if (item.optBoolean("adult", false)) continue

                if (animeOnly) {
                    val genreIds = item.optJSONArray("genre_ids")
                    var hasAnimation = false
                    if (genreIds != null) {
                        for (g in 0 until genreIds.length()) {
                            if (genreIds.optInt(g) == 16) {
                                hasAnimation = true
                                break
                            }
                        }
                    }
                    if (!hasAnimation) continue

                    val origLang = item.optString("original_language")
                    val originCountries = item.optJSONArray("origin_country")
                    var isJapan = origLang.equals("ja", ignoreCase = true)
                    if (!isJapan && originCountries != null) {
                        for (c in 0 until originCountries.length()) {
                            if (originCountries.optString(c).equals("JP", ignoreCase = true)) {
                                isJapan = true
                                break
                            }
                        }
                    }
                    if (!isJapan) continue
                }

                val title = (if (mediaType == "tv") item.optString("name") else item.optString("title"))
                    .ifBlank { if (mediaType == "tv") item.optString("original_name") else item.optString("original_title") }
                    .trim()
                if (title.isNotEmpty() && seen.add(title.lowercase())) {
                    titles.add(title)
                    if (titles.size >= 15) break
                }
            }
        } catch (_: Exception) {}
        titles
    }
}
