package com.example.ui.viewmodel

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.MovieDatabase
import com.example.data.local.MusicHistoryEntity
import com.example.data.local.MusicLikedTrackEntity
import com.example.data.local.MusicPlaylistEntity
import com.example.data.local.MusicPlaylistTrackEntity
import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicHomeSection
import com.example.data.model.MusicMoodCategory
import com.example.data.model.MusicPlaylist
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.data.network.GaanaNetworkClient
import com.example.data.network.JioSaavnNetworkClient
import com.example.data.network.KaraMoeNetworkClient
import com.example.data.network.YtMusicNetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MusicViewModel(application: Application) : AndroidViewModel(application) {
    private val musicDao = MovieDatabase.getDatabase(application).musicDao()

    val userPlaylists: StateFlow<List<MusicPlaylistEntity>> = musicDao.getAllPlaylists()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val allPlaylistTracks: StateFlow<List<MusicPlaylistTrackEntity>> = musicDao.getAllPlaylistTracks()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val likedTracks: StateFlow<List<MusicLikedTrackEntity>> = musicDao.getAllLikedTracks()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val recentHistory: StateFlow<List<MusicHistoryEntity>> = musicDao.getRecentHistory()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    var activeSource by mutableStateOf(MusicSource.YTMUSIC)
        private set

    var homeSections by mutableStateOf<List<MusicHomeSection>>(emptyList())
        private set
    var isHomeLoading by mutableStateOf(false)
        private set

    var searchQuery by mutableStateOf("")
        private set
    var searchSource by mutableStateOf<MusicSource?>(null)
        private set
    var searchTracks by mutableStateOf<List<MusicTrack>>(emptyList())
        private set
    var searchPlaylists by mutableStateOf<List<MusicPlaylist>>(emptyList())
        private set
    var searchGroupedTracks by mutableStateOf<Map<MusicSource, List<MusicTrack>>>(emptyMap())
        private set
    var isSearching by mutableStateOf(false)
        private set

    var selectedPlaylist by mutableStateOf<MusicPlaylist?>(null)
        private set
    var isPlaylistLoading by mutableStateOf(false)
        private set

    var moodCategoryGroups by mutableStateOf<List<Pair<String, List<MusicMoodCategory>>>>(emptyList())
        private set
    var selectedMoodCategory by mutableStateOf<MusicMoodCategory?>(null)
        private set
    var moodCategorySections by mutableStateOf<List<MusicHomeSection>>(emptyList())
        private set
    var isMoodCategoryLoading by mutableStateOf(false)
        private set

    private val homeCache = mutableMapOf<MusicSource, List<MusicHomeSection>>()
    private val cacheTtlMs = 10L * 60 * 60 * 1000 // 10 hours

    init {
        loadHome(MusicSource.YTMUSIC)
        loadMoodCategories()
    }

    fun loadMoodCategories() {
        if (moodCategoryGroups.isNotEmpty()) return
        viewModelScope.launch {
            val cached = readMoodsCache()
            if (cached != null) {
                moodCategoryGroups = cached
                return@launch
            }
            val fresh = YtMusicNetworkClient.getMoodsAndGenres()
            if (fresh.isNotEmpty()) {
                moodCategoryGroups = fresh
                writeMoodsCache(fresh)
            }
        }
    }

    fun openMoodCategory(cat: MusicMoodCategory) {
        selectedMoodCategory = cat
        moodCategorySections = emptyList()
        viewModelScope.launch {
            isMoodCategoryLoading = true
            moodCategorySections = YtMusicNetworkClient.getCategorySections(cat.browseId, cat.params)
            isMoodCategoryLoading = false
        }
    }

    fun closeMoodCategory() {
        selectedMoodCategory = null
        moodCategorySections = emptyList()
    }

    fun selectSource(source: MusicSource) {
        activeSource = source
        loadHome(source)
    }

    fun loadHome(source: MusicSource = activeSource, forceRefresh: Boolean = false) {
        if (!forceRefresh) {
            homeCache[source]?.let {
                homeSections = it
                return
            }
        }
        viewModelScope.launch {
            if (!forceRefresh) {
                val diskCached = readHomeCache(source)
                if (diskCached != null) {
                    homeCache[source] = diskCached
                    if (activeSource == source) {
                        homeSections = diskCached
                    }
                    return@launch
                }
            }
            isHomeLoading = true
            val sections = when (source) {
                MusicSource.YTMUSIC -> YtMusicNetworkClient.getHomeSections()
                MusicSource.JIOSAAVN -> JioSaavnNetworkClient.getHomeSections()
                MusicSource.GAANA -> GaanaNetworkClient.getHomeSections()
                MusicSource.KARAMOE -> KaraMoeNetworkClient.getHomeSections()
            }
            if (sections.isNotEmpty()) {
                homeCache[source] = sections
                writeHomeCache(source, sections)
            }
            if (activeSource == source) {
                homeSections = sections
            }
            isHomeLoading = false
        }
    }

    private suspend fun readHomeCache(source: MusicSource): List<MusicHomeSection>? = withContext(Dispatchers.IO) {
        try {
            val file = File(getApplication<Application>().cacheDir, "music_home_${source.id}.json")
            if (!file.exists()) return@withContext null
            val root = JSONObject(file.readText())
            val savedAt = root.optLong("ts", 0L)
            if (System.currentTimeMillis() - savedAt > cacheTtlMs) return@withContext null
            val secsArr = root.optJSONArray("sections") ?: return@withContext null
            val out = mutableListOf<MusicHomeSection>()
            for (i in 0 until secsArr.length()) {
                val secObj = secsArr.optJSONObject(i) ?: continue
                val title = secObj.optString("title", "")
                val itemsArr = secObj.optJSONArray("items") ?: continue
                val items = mutableListOf<MusicBrowseItem>()
                for (j in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.optJSONObject(j) ?: continue
                    val kind = itemObj.optString("kind", "")
                    if (kind == "track") {
                        items.add(
                            MusicBrowseItem.TrackItem(
                                MusicTrack(
                                    id = itemObj.getString("id"),
                                    source = MusicSource.fromId(itemObj.getString("source")),
                                    title = itemObj.getString("title"),
                                    artist = itemObj.optString("artist", ""),
                                    album = itemObj.optString("album", ""),
                                    artworkUrl = itemObj.optString("artworkUrl", ""),
                                    durationSec = itemObj.optLong("durationSec", 0L),
                                    streamUrl = itemObj.optString("streamUrl", "").takeIf { it.isNotBlank() },
                                    lyricsId = itemObj.optString("lyricsId", "").takeIf { it.isNotBlank() }
                                )
                            )
                        )
                    } else if (kind == "playlist") {
                        items.add(
                            MusicBrowseItem.PlaylistItem(
                                MusicPlaylist(
                                    id = itemObj.getString("id"),
                                    source = MusicSource.fromId(itemObj.getString("source")),
                                    title = itemObj.getString("title"),
                                    subtitle = itemObj.optString("subtitle", ""),
                                    artworkUrl = itemObj.optString("artworkUrl", ""),
                                    isAlbum = itemObj.optBoolean("isAlbum", false)
                                )
                            )
                        )
                    }
                }
                if (items.isNotEmpty()) out.add(MusicHomeSection(title, items))
            }
            out.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun writeHomeCache(source: MusicSource, sections: List<MusicHomeSection>) = withContext(Dispatchers.IO) {
        try {
            val secsArr = JSONArray()
            for (sec in sections) {
                val itemsArr = JSONArray()
                for (item in sec.items) {
                    when (item) {
                        is MusicBrowseItem.TrackItem -> {
                            val t = item.track
                            itemsArr.put(
                                JSONObject()
                                    .put("kind", "track")
                                    .put("id", t.id)
                                    .put("source", t.source.id)
                                    .put("title", t.title)
                                    .put("artist", t.artist)
                                    .put("album", t.album)
                                    .put("artworkUrl", t.artworkUrl)
                                    .put("durationSec", t.durationSec)
                                    .put("streamUrl", t.streamUrl ?: "")
                                    .put("lyricsId", t.lyricsId ?: "")
                            )
                        }
                        is MusicBrowseItem.PlaylistItem -> {
                            val p = item.playlist
                            itemsArr.put(
                                JSONObject()
                                    .put("kind", "playlist")
                                    .put("id", p.id)
                                    .put("source", p.source.id)
                                    .put("title", p.title)
                                    .put("subtitle", p.subtitle)
                                    .put("artworkUrl", p.artworkUrl)
                                    .put("isAlbum", p.isAlbum)
                            )
                        }
                    }
                }
                secsArr.put(JSONObject().put("title", sec.title).put("items", itemsArr))
            }
            val root = JSONObject()
                .put("ts", System.currentTimeMillis())
                .put("sections", secsArr)
            File(getApplication<Application>().cacheDir, "music_home_${source.id}.json").writeText(root.toString())
        } catch (_: Exception) {
        }
    }

    private suspend fun readMoodsCache(): List<Pair<String, List<MusicMoodCategory>>>? = withContext(Dispatchers.IO) {
        try {
            val file = File(getApplication<Application>().cacheDir, "music_moods_cache.json")
            if (!file.exists()) return@withContext null
            val root = JSONObject(file.readText())
            if (System.currentTimeMillis() - root.optLong("ts", 0L) > cacheTtlMs) return@withContext null
            val groupsArr = root.optJSONArray("groups") ?: return@withContext null
            val out = mutableListOf<Pair<String, List<MusicMoodCategory>>>()
            for (i in 0 until groupsArr.length()) {
                val g = groupsArr.optJSONObject(i) ?: continue
                val gTitle = g.optString("title", "")
                val catsArr = g.optJSONArray("cats") ?: continue
                val cats = mutableListOf<MusicMoodCategory>()
                for (j in 0 until catsArr.length()) {
                    val c = catsArr.optJSONObject(j) ?: continue
                    cats.add(
                        MusicMoodCategory(
                            title = c.getString("title"),
                            colorArgb = c.getLong("colorArgb"),
                            browseId = c.getString("browseId"),
                            params = c.optString("params", "")
                        )
                    )
                }
                if (cats.isNotEmpty()) out.add(gTitle to cats)
            }
            out.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun writeMoodsCache(groups: List<Pair<String, List<MusicMoodCategory>>>) = withContext(Dispatchers.IO) {
        try {
            val groupsArr = JSONArray()
            for ((gTitle, cats) in groups) {
                val catsArr = JSONArray()
                for (c in cats) {
                    catsArr.put(
                        JSONObject()
                            .put("title", c.title)
                            .put("colorArgb", c.colorArgb)
                            .put("browseId", c.browseId)
                            .put("params", c.params)
                    )
                }
                groupsArr.put(JSONObject().put("title", gTitle).put("cats", catsArr))
            }
            val root = JSONObject()
                .put("ts", System.currentTimeMillis())
                .put("groups", groupsArr)
            File(getApplication<Application>().cacheDir, "music_moods_cache.json").writeText(root.toString())
        } catch (_: Exception) {
        }
    }

    fun updateSearchSource(source: MusicSource?) {
        searchSource = source
        if (searchQuery.isNotBlank()) {
            performSearch(searchQuery)
        }
    }

    fun performSearch(query: String) {
        searchQuery = query
        if (query.isBlank()) {
            searchTracks = emptyList()
            searchPlaylists = emptyList()
            searchGroupedTracks = emptyMap()
            return
        }
        viewModelScope.launch {
            isSearching = true
            when (val src = searchSource) {
                null -> coroutineScope {
                    val ytDef = async { YtMusicNetworkClient.search(query) }
                    val jioDef = async { JioSaavnNetworkClient.searchSongs(query) }
                    val gaanaDef = async { GaanaNetworkClient.searchSongs(query) }
                    val karaDef = async { KaraMoeNetworkClient.search(query) }

                    val (ytTracks, ytPlaylists) = ytDef.await()
                    val jioTracks = jioDef.await()
                    val gaanaTracks = gaanaDef.await()
                    val karaTracks = karaDef.await()

                    val grouped = linkedMapOf<MusicSource, List<MusicTrack>>()
                    if (ytTracks.isNotEmpty()) grouped[MusicSource.YTMUSIC] = ytTracks
                    if (jioTracks.isNotEmpty()) grouped[MusicSource.JIOSAAVN] = jioTracks
                    if (gaanaTracks.isNotEmpty()) grouped[MusicSource.GAANA] = gaanaTracks
                    if (karaTracks.isNotEmpty()) grouped[MusicSource.KARAMOE] = karaTracks

                    searchGroupedTracks = grouped
                    searchTracks = emptyList()
                    searchPlaylists = ytPlaylists
                }
                MusicSource.YTMUSIC -> {
                    val (t, p) = YtMusicNetworkClient.search(query)
                    searchGroupedTracks = emptyMap()
                    searchTracks = t
                    searchPlaylists = p
                }
                MusicSource.JIOSAAVN -> {
                    searchGroupedTracks = emptyMap()
                    searchTracks = JioSaavnNetworkClient.searchSongs(query)
                    searchPlaylists = JioSaavnNetworkClient.searchPlaylists(query)
                }
                MusicSource.GAANA -> {
                    searchGroupedTracks = emptyMap()
                    searchTracks = GaanaNetworkClient.searchSongs(query)
                    searchPlaylists = emptyList()
                }
                MusicSource.KARAMOE -> {
                    searchGroupedTracks = emptyMap()
                    searchTracks = KaraMoeNetworkClient.search(query)
                    searchPlaylists = emptyList()
                }
            }
            isSearching = false
        }
    }

    fun openPlaylist(playlist: MusicPlaylist) {
        selectedPlaylist = playlist
        if (playlist.tracks.isNotEmpty()) return
        viewModelScope.launch {
            isPlaylistLoading = true
            val loaded = when (playlist.source) {
                MusicSource.YTMUSIC -> YtMusicNetworkClient.getPlaylistDetails(playlist.id)
                MusicSource.JIOSAAVN -> JioSaavnNetworkClient.getPlaylistDetails(playlist.id)
                MusicSource.GAANA -> GaanaNetworkClient.getPlaylistDetails(playlist.id)
                MusicSource.KARAMOE -> playlist
            }
            if (loaded != null) {
                selectedPlaylist = loaded
            }
            isPlaylistLoading = false
        }
    }

    fun closePlaylist() {
        selectedPlaylist = null
    }
}
