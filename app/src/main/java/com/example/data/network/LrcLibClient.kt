package com.example.data.network

import com.example.data.model.LrcLine
import com.example.data.model.MusicLyrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit

object LrcLibClient {
    private val client = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val lrcRegex = Regex("""\[(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?\](.*)""")

    suspend fun fetchLyrics(trackName: String, artistName: String): MusicLyrics? = withContext(Dispatchers.IO) {
        if (trackName.isBlank()) return@withContext null
        try {
            val cleanTitle = trackName
                .replace(Regex("""\s*\([^)]*(official|video|audio|lyrics|remaster|feat)[^)]*\)""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s*\|.*"""), "")
                .trim()
            val cleanArtist = artistName.substringBefore(",").substringBefore("&").trim()

            val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
                .addQueryParameter("track_name", cleanTitle.ifBlank { trackName })
                .apply { if (cleanArtist.isNotBlank()) addQueryParameter("artist_name", cleanArtist) }
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "AnyFilm/4.8 (Android)")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                val arr = JSONArray(body)
                if (arr.length() == 0) return@withContext null

                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val synced = obj.optString("syncedLyrics", "").takeIf { it.isNotBlank() && it != "null" }
                    val plain = obj.optString("plainLyrics", "").takeIf { it.isNotBlank() && it != "null" }
                    if (synced != null || plain != null) {
                        val lines = if (synced != null) parseLrc(synced) else emptyList()
                        return@withContext MusicLyrics(
                            plainText = plain ?: lines.joinToString("\n") { it.text },
                            syncedLines = lines,
                            sourceLabel = "LRCLIB"
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
        null
    }

    fun parseLrc(raw: String): List<LrcLine> {
        val result = mutableListOf<LrcLine>()
        raw.lineSequence().forEach { line ->
            val match = lrcRegex.matchEntire(line.trim()) ?: return@forEach
            val min = match.groupValues[1].toLongOrNull() ?: return@forEach
            val sec = match.groupValues[2].toLongOrNull() ?: return@forEach
            val fracRaw = match.groupValues[3]
            val ms = when (fracRaw.length) {
                0 -> 0L
                1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                else -> fracRaw.take(3).toLongOrNull() ?: 0L
            }
            val text = match.groupValues[4].trim()
            if (text.isNotEmpty()) {
                result.add(LrcLine(timeMs = (min * 60_000L) + (sec * 1_000L) + ms, text = text))
            }
        }
        return result.sortedBy { it.timeMs }
    }
}
