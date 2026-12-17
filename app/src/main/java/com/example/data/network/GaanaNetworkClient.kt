package com.example.data.network

import android.util.Base64
import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicHomeSection
import com.example.data.model.MusicPlaylist
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object GaanaNetworkClient {
    private const val AES_KEY = "gy1t#b@jl(b\$wtme"

    private val client = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun post(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .post("".toRequestBody(null))
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string() else null
        }
    }

    fun decryptLink(encryptedData: String): String? {
        if (encryptedData.isBlank()) return null
        return try {
            val trimmed = encryptedData.trim()
            val offset = trimmed[0].digitToInt()
            val iv = trimmed.substring(offset, offset + 16).toByteArray(Charsets.UTF_8)
            val cipherBytes = Base64.decode(trimmed.substring(offset + 16), Base64.DEFAULT)
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(AES_KEY.toByteArray(Charsets.UTF_8), "AES"),
                IvParameterSpec(iv)
            )
            var decrypted = cipher.doFinal(cipherBytes)
            val pad = decrypted.lastOrNull()?.toInt() ?: 0
            if (pad in 1..16 && decrypted.takeLast(pad).all { it.toInt() == pad }) {
                decrypted = decrypted.copyOf(decrypted.size - pad)
            }
            String(decrypted, Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseTrack(t: JSONObject): MusicTrack? {
        val seokey = t.optString("seokey", "").takeIf { it.isNotBlank() } ?: return null
        val artistsArr = t.optJSONArray("artist")
        val artists = buildList {
            if (artistsArr != null) {
                for (i in 0 until artistsArr.length()) {
                    val n = artistsArr.optJSONObject(i)?.optString("name", "") ?: ""
                    if (n.isNotBlank()) add(n)
                }
            }
        }.joinToString(", ").ifBlank { "Gaana" }

        val urls = t.optJSONObject("urls")
        val msg = urls?.optJSONObject("high")?.optString("message", "")
            ?.takeIf { it.isNotBlank() }
            ?: urls?.optJSONObject("medium")?.optString("message", "")
            ?: ""
        val stream = decryptLink(msg)?.replace("64.mp4", "320.mp4")

        return MusicTrack(
            id = seokey,
            source = MusicSource.GAANA,
            title = t.optString("track_title", t.optString("name", "Unknown")),
            artist = artists,
            album = t.optString("album_title", ""),
            artworkUrl = t.optString("artwork_large", t.optString("artwork_web", t.optString("artwork", ""))),
            durationSec = t.optString("duration", "0").toLongOrNull() ?: 0L,
            streamUrl = stream
        )
    }

    suspend fun getHomeSections(): List<MusicHomeSection> = withContext(Dispatchers.IO) {
        val sections = mutableListOf<MusicHomeSection>()
        try {
            val chartsRaw = post("https://apiv2.gaana.com/home/playlist/top-charts?view=all&limit=0,15")
            if (!chartsRaw.isNullOrBlank()) {
                val arr = JSONObject(chartsRaw).optJSONArray("entities") ?: JSONArray()
                val items = mutableListOf<MusicBrowseItem>()
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    val seokey = e.optString("seokey", "").takeIf { it.isNotBlank() } ?: continue
                    items.add(
                        MusicBrowseItem.PlaylistItem(
                            MusicPlaylist(
                                id = seokey,
                                source = MusicSource.GAANA,
                                title = e.optString("name", "Chart"),
                                subtitle = "Gaana Top Charts",
                                artworkUrl = e.optString("artwork", "")
                            )
                        )
                    )
                }
                if (items.isNotEmpty()) sections.add(MusicHomeSection("Gaana Top Charts", items))
            }
        } catch (_: Exception) {
        }

        try {
            val trendingRaw = post("https://gaana.com/apiv2?type=miscTrendingSongs")
            if (!trendingRaw.isNullOrBlank()) {
                val arr = JSONObject(trendingRaw).optJSONArray("entities") ?: JSONArray()
                val items = mutableListOf<MusicBrowseItem>()
                for (i in 0 until minOf(arr.length(), 20)) {
                    val e = arr.optJSONObject(i) ?: continue
                    val seokey = e.optString("seokey", "").takeIf { it.isNotBlank() } ?: continue
                    items.add(
                        MusicBrowseItem.TrackItem(
                            MusicTrack(
                                id = seokey,
                                source = MusicSource.GAANA,
                                title = e.optString("name", "Unknown"),
                                artist = e.optString("language", "Gaana"),
                                artworkUrl = e.optString("artwork", "")
                            )
                        )
                    )
                }
                if (items.isNotEmpty()) sections.add(MusicHomeSection("Trending on Gaana", items))
            }
        } catch (_: Exception) {
        }

        val releaseLangs = listOf(
            "Hindi New Releases" to "Hindi",
            "Punjabi New Releases" to "Punjabi",
            "English New Releases" to "English",
            "Tamil New Releases" to "Tamil",
            "Telugu New Releases" to "Telugu"
        )
        for ((sectionTitle, lang) in releaseLangs) {
            try {
                val newRaw = post("https://gaana.com/apiv2?page=0&type=miscNewRelease&language=$lang")
                if (!newRaw.isNullOrBlank()) {
                    val arr = JSONObject(newRaw).optJSONArray("entities") ?: JSONArray()
                    val items = mutableListOf<MusicBrowseItem>()
                    for (i in 0 until minOf(arr.length(), 20)) {
                        val e = arr.optJSONObject(i) ?: continue
                        val seokey = e.optString("seokey", "").takeIf { it.isNotBlank() } ?: continue
                        items.add(
                            MusicBrowseItem.TrackItem(
                                MusicTrack(
                                    id = seokey,
                                    source = MusicSource.GAANA,
                                    title = e.optString("name", "Unknown"),
                                    artist = e.optString("language", lang),
                                    artworkUrl = e.optString("artwork", "")
                                )
                            )
                        )
                    }
                    if (items.isNotEmpty()) sections.add(MusicHomeSection(sectionTitle, items))
                }
            } catch (_: Exception) {
            }
        }
        sections
    }

    suspend fun searchSongs(query: String, limit: Int = 20): List<MusicTrack> = withContext(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val raw = post("https://gaana.com/apiv2?country=IN&page=0&secType=track&type=search&keyword=$encoded")
                ?: return@withContext emptyList()
            val gr = JSONObject(raw).optJSONArray("gr") ?: return@withContext emptyList()
            val gd = gr.optJSONObject(0)?.optJSONArray("gd") ?: return@withContext emptyList()
            val out = mutableListOf<MusicTrack>()
            for (i in 0 until minOf(gd.length(), limit)) {
                val item = gd.optJSONObject(i) ?: continue
                val seo = item.optString("seo", "").takeIf { it.isNotBlank() } ?: continue
                out.add(
                    MusicTrack(
                        id = seo,
                        source = MusicSource.GAANA,
                        title = item.optString("ti", "Unknown"),
                        artist = item.optString("sti", "Gaana"),
                        artworkUrl = item.optString("aw", "")
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getPlaylistDetails(seokey: String): MusicPlaylist? = withContext(Dispatchers.IO) {
        try {
            val raw = post("https://gaana.com/apiv2?type=playlistDetail&seokey=$seokey") ?: return@withContext null
            val obj = JSONObject(raw)
            val tracksArr = obj.optJSONArray("tracks") ?: JSONArray()
            val tracks = buildList {
                for (i in 0 until tracksArr.length()) {
                    tracksArr.optJSONObject(i)?.let { parseTrack(it)?.let(::add) }
                }
            }
            val playlistObj = obj.optJSONObject("playlist")
            MusicPlaylist(
                id = seokey,
                source = MusicSource.GAANA,
                title = playlistObj?.optString("title", "Gaana Playlist") ?: "Gaana Playlist",
                subtitle = "${tracks.size} songs",
                artworkUrl = playlistObj?.optString("artwork", "") ?: tracks.firstOrNull()?.artworkUrl ?: "",
                trackCount = tracks.size,
                tracks = tracks
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun resolveStreamUrl(seokey: String): String? = withContext(Dispatchers.IO) {
        try {
            val raw = post("https://gaana.com/apiv2?type=songDetail&seokey=$seokey") ?: return@withContext null
            val tracks = JSONObject(raw).optJSONArray("tracks") ?: return@withContext null
            val track = tracks.optJSONObject(0) ?: return@withContext null
            parseTrack(track)?.streamUrl
        } catch (_: Exception) {
            null
        }
    }
}
