package com.example.data.network

import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicHomeSection
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object KaraMoeNetworkClient {
    private const val BASE_URL = "https://kara.moe"

    private val client = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun parseKara(k: JSONObject, i18n: JSONObject?): MusicTrack? {
        val kid = k.optString("kid", "").takeIf { it.isNotBlank() } ?: return null
        val mediaFile = k.optString("mediafile", "").takeIf { it.isNotBlank() } ?: return null
        val titles = k.optJSONObject("titles")
        val defLang = k.optString("titles_default_language", "eng")
        val title = titles?.optString(defLang, "")?.takeIf { it.isNotBlank() }
            ?: titles?.optString("eng", "")?.takeIf { it.isNotBlank() }
            ?: titles?.keys()?.asSequence()?.firstOrNull()?.let { titles.optString(it) }
            ?: k.optString("songname", "Anime Track")

        val seriesName = resolveTagNames(k.optJSONArray("series"), i18n)
        val singerName = resolveTagNames(k.optJSONArray("singers"), i18n)
        val artist = listOfNotNull(
            singerName.takeIf { it.isNotBlank() },
            seriesName.takeIf { it.isNotBlank() }
        ).joinToString(" • ").ifBlank { "Karaoke Mugen" }

        return MusicTrack(
            id = kid,
            source = MusicSource.KARAMOE,
            title = title,
            artist = artist,
            album = seriesName,
            artworkUrl = "",
            durationSec = k.optLong("duration", 0L),
            streamUrl = "$BASE_URL/downloads/medias/$mediaFile"
        )
    }

    private fun resolveTagNames(arr: JSONArray?, i18n: JSONObject?): String {
        if (arr == null || arr.length() == 0) return ""
        val names = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val tag = arr.optJSONObject(i) ?: continue
            val tid = tag.optString("tid", "")
            val tagI18n = i18n?.optJSONObject(tid)
            val name = tagI18n?.optString("eng", "")?.takeIf { it.isNotBlank() }
                ?: tag.optString("name", "")
            if (name.isNotBlank()) names.add(name)
        }
        return names.joinToString(", ")
    }

    suspend fun getHomeSections(): List<MusicHomeSection> = withContext(Dispatchers.IO) {
        val sections = mutableListOf<MusicHomeSection>()
        val queries = listOf(
            Triple("Popular Anime OPs & EDs", "", "favorited"),
            Triple("Most Played Anime Songs", "", "played"),
            Triple("Most Requested", "", "requested"),
            Triple("Recently Added", "", "recent"),
            Triple("Discover Anime Mix", "", "random"),
            Triple("Naruto & Shippuden", "naruto", "favorited"),
            Triple("One Piece & Shonen", "one piece", "favorited"),
            Triple("Demon Slayer & Jujutsu Kaisen", "kimetsu", "favorited")
        )
        for ((title, filter, order) in queries) {
            val list = if (order == "random") {
                search(filter, order = null, size = 20, random = 20)
            } else {
                search(filter, order = order, size = 20)
            }
            if (list.isNotEmpty()) {
                sections.add(MusicHomeSection(title, list.map { MusicBrowseItem.TrackItem(it) }))
            }
        }
        sections
    }

    suspend fun resolveStreamUrl(kid: String): String? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$BASE_URL/api/karas/$kid")
                .header("User-Agent", "AnyFilm/4.8")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val obj = JSONObject(resp.body?.string() ?: return@withContext null)
                val mediaFile = obj.optString("mediafile", "").takeIf { it.isNotBlank() } ?: return@withContext null
                "$BASE_URL/downloads/medias/$mediaFile"
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun search(query: String, order: String? = null, size: Int = 25, random: Int? = null): List<MusicTrack> = withContext(Dispatchers.IO) {
        try {
            val url = "$BASE_URL/api/karas/search".toHttpUrl().newBuilder()
                .apply { if (query.isNotBlank()) addQueryParameter("filter", query) }
                .apply { if (!order.isNullOrBlank()) addQueryParameter("order", order) }
                .addQueryParameter("size", size.toString())
                .apply { if (random != null) addQueryParameter("random", random.toString()) }
                .addQueryParameter("safeOnly", "true")
                .build()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "AnyFilm/4.8")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val obj = JSONObject(resp.body?.string() ?: return@withContext emptyList())
                val i18n = obj.optJSONObject("i18n")
                val content = obj.optJSONArray("content") ?: return@withContext emptyList()
                buildList {
                    for (i in 0 until content.length()) {
                        content.optJSONObject(i)?.let { parseKara(it, i18n)?.let(::add) }
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
