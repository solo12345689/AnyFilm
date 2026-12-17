package com.example.data.network

import android.util.Base64
import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicHomeSection
import com.example.data.model.MusicLyrics
import com.example.data.model.MusicPlaylist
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
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

object JioSaavnNetworkClient {
    private const val BASE_URL = "https://www.jiosaavn.com/api.php"
    private const val DES_KEY = "38346591"

    private val client = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun callApi(endpoint: String, params: Map<String, String>): String? {
        val urlBuilder = BASE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("__call", endpoint)
            .addQueryParameter("_format", "json")
            .addQueryParameter("_marker", "0")
            .addQueryParameter("api_version", "4")
            .addQueryParameter("ctx", "web6dot0")
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }

        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
            .header("Accept", "application/json")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string() else null
        }
    }

    fun decryptMediaUrl(encrypted: String): String? {
        if (encrypted.isBlank()) return null
        return try {
            val raw = Base64.decode(encrypted, Base64.DEFAULT)
            val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(DES_KEY.toByteArray(Charsets.UTF_8), "DES"))
            val decrypted = String(cipher.doFinal(raw), Charsets.UTF_8)
            decrypted.replace("_96", "_320").replace("http://", "https://")
        } catch (_: Exception) {
            null
        }
    }

    private fun upscaleImage(url: String): String {
        return url.replace(Regex("50x50|150x150"), "500x500").replace("http://", "https://")
    }

    private fun decodeHtml(text: String): String {
        return text.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&apos;", "'")
    }

    private fun parseSong(obj: JSONObject): MusicTrack? {
        val id = obj.optString("id", "").takeIf { it.isNotBlank() } ?: return null
        val more = obj.optJSONObject("more_info")
        val encUrl = more?.optString("encrypted_media_url", "") ?: ""
        val stream = decryptMediaUrl(encUrl)
        val primaryArtists = more?.optJSONObject("artistMap")?.optJSONArray("primary_artists")
        val artistNames = buildList {
            if (primaryArtists != null) {
                for (i in 0 until primaryArtists.length()) {
                    val n = primaryArtists.optJSONObject(i)?.optString("name", "") ?: ""
                    if (n.isNotBlank()) add(decodeHtml(n))
                }
            }
        }.joinToString(", ").ifBlank {
            decodeHtml(obj.optString("subtitle", "").substringBefore(" - "))
        }

        return MusicTrack(
            id = id,
            source = MusicSource.JIOSAAVN,
            title = decodeHtml(obj.optString("title", obj.optString("song", "Unknown"))),
            artist = artistNames.ifBlank { "JioSaavn" },
            album = decodeHtml(more?.optString("album", "") ?: ""),
            artworkUrl = upscaleImage(obj.optString("image", "")),
            durationSec = more?.optString("duration", "0")?.toLongOrNull() ?: 0L,
            streamUrl = stream,
            lyricsId = if (more?.optString("has_lyrics") == "true") id else null
        )
    }

    suspend fun getHomeSections(): List<MusicHomeSection> = withContext(Dispatchers.IO) {
        val sections = mutableListOf<MusicHomeSection>()
        val queries = listOf(
            Triple("Trending Playlists", "playlist", "hindi"),
            Triple("Top Hindi Songs", "song", "hindi"),
            Triple("Trending Hindi Albums", "album", "hindi"),
            Triple("Top Punjabi Songs", "song", "punjabi"),
            Triple("Punjabi Playlists", "playlist", "punjabi"),
            Triple("Top English Hits", "song", "english"),
            Triple("English Playlists", "playlist", "english"),
            Triple("English Albums", "album", "english"),
            Triple("Tamil Hits", "song", "tamil"),
            Triple("Telugu Hits", "song", "telugu")
        )
        for ((sectionTitle, entityType, lang) in queries) {
            try {
                val raw = callApi("content.getTrending", mapOf("entity_type" to entityType, "entity_language" to lang))
                    ?: continue
                val arr = JSONArray(raw)
                val items = mutableListOf<MusicBrowseItem>()
                for (i in 0 until minOf(arr.length(), 20)) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (entityType == "playlist" || entityType == "album") {
                        val id = obj.optString("id", "").takeIf { it.isNotBlank() } ?: continue
                        items.add(
                            MusicBrowseItem.PlaylistItem(
                                MusicPlaylist(
                                    id = if (entityType == "album") "album:$id" else id,
                                    source = MusicSource.JIOSAAVN,
                                    title = decodeHtml(obj.optString("title", "Playlist")),
                                    subtitle = decodeHtml(obj.optString("subtitle", "JioSaavn")),
                                    artworkUrl = upscaleImage(obj.optString("image", "")),
                                    isAlbum = entityType == "album"
                                )
                            )
                        )
                    } else {
                        parseSong(obj)?.let { items.add(MusicBrowseItem.TrackItem(it)) }
                    }
                }
                if (items.isNotEmpty()) sections.add(MusicHomeSection(sectionTitle, items))
            } catch (_: Exception) {
            }
        }
        sections
    }

    suspend fun searchSongs(query: String, limit: Int = 25): List<MusicTrack> = withContext(Dispatchers.IO) {
        try {
            val raw = callApi("search.getResults", mapOf("q" to query, "p" to "1", "n" to limit.toString()))
                ?: return@withContext emptyList()
            val results = JSONObject(raw).optJSONArray("results") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until results.length()) {
                    results.optJSONObject(i)?.let { parseSong(it)?.let(::add) }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun searchPlaylists(query: String, limit: Int = 15): List<MusicPlaylist> = withContext(Dispatchers.IO) {
        try {
            val raw = callApi("search.getPlaylistResults", mapOf("q" to query, "p" to "1", "n" to limit.toString()))
                ?: return@withContext emptyList()
            val results = JSONObject(raw).optJSONArray("results") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until results.length()) {
                    val obj = results.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").takeIf { it.isNotBlank() } ?: continue
                    add(
                        MusicPlaylist(
                            id = id,
                            source = MusicSource.JIOSAAVN,
                            title = decodeHtml(obj.optString("title", "Playlist")),
                            subtitle = decodeHtml(obj.optString("subtitle", "")),
                            artworkUrl = upscaleImage(obj.optString("image", ""))
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getPlaylistDetails(playlistId: String): MusicPlaylist? = withContext(Dispatchers.IO) {
        try {
            val isAlbum = playlistId.startsWith("album:")
            val cleanId = playlistId.removePrefix("album:")
            val raw = if (isAlbum) {
                callApi("content.getAlbumDetails", mapOf("albumid" to cleanId))
            } else {
                callApi("playlist.getDetails", mapOf("listid" to cleanId, "p" to "1", "n" to "100"))
            } ?: return@withContext null
            val obj = JSONObject(raw)
            val list = obj.optJSONArray("list") ?: JSONArray()
            val tracks = buildList {
                for (i in 0 until list.length()) {
                    list.optJSONObject(i)?.let { parseSong(it)?.let(::add) }
                }
            }
            MusicPlaylist(
                id = playlistId,
                source = MusicSource.JIOSAAVN,
                title = decodeHtml(obj.optString("title", "Playlist")),
                subtitle = decodeHtml(obj.optString("subtitle", "${tracks.size} songs")),
                artworkUrl = upscaleImage(obj.optString("image", tracks.firstOrNull()?.artworkUrl ?: "")),
                trackCount = tracks.size,
                tracks = tracks
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun resolveStreamUrl(songId: String): String? = withContext(Dispatchers.IO) {
        try {
            val raw = callApi("song.getDetails", mapOf("pids" to songId)) ?: return@withContext null
            val songs = JSONObject(raw).optJSONArray("songs") ?: return@withContext null
            val song = songs.optJSONObject(0) ?: return@withContext null
            val enc = song.optJSONObject("more_info")?.optString("encrypted_media_url", "") ?: ""
            decryptMediaUrl(enc)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getUpNext(songId: String): List<MusicTrack> = withContext(Dispatchers.IO) {
        try {
            val stationRaw = callApi(
                "webradio.createEntityStation",
                mapOf("entity_id" to "[\"$songId\"]", "entity_type" to "queue")
            ) ?: return@withContext emptyList()
            val stationId = JSONObject(stationRaw).optString("stationid", "")
            if (stationId.isBlank()) return@withContext emptyList()
            val songsRaw = callApi("webradio.getSong", mapOf("stationid" to stationId, "k" to "20"))
                ?: return@withContext emptyList()
            val obj = JSONObject(songsRaw)
            buildList {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "stationid") continue
                    val songObj = obj.optJSONObject(k)?.optJSONObject("song") ?: continue
                    parseSong(songObj)?.let(::add)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getLyrics(songId: String): MusicLyrics? = withContext(Dispatchers.IO) {
        try {
            val raw = callApi("lyrics.getLyrics", mapOf("lyrics_id" to songId)) ?: return@withContext null
            val text = JSONObject(raw).optString("lyrics", "").replace("<br>", "\n")
            if (text.isBlank()) null else MusicLyrics(plainText = decodeHtml(text), sourceLabel = "JioSaavn")
        } catch (_: Exception) {
            null
        }
    }
}
