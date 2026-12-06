package com.example.ui.viewmodel

import android.app.Application
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.FavoriteEntity
import com.example.data.local.HistoryEntity
import com.example.data.local.MovieDatabase
import com.example.data.model.AniFamProgressItem
import com.example.data.model.CategorySection
import com.example.data.model.Episode
import com.example.data.model.MovieSubject
import com.example.data.model.PlayInfo
import com.example.data.model.StreamItem
import com.example.data.model.SubtitleItem
import com.example.data.network.MovieBoxRetrofitClient
import com.example.data.network.CastleNetworkClient
import com.example.data.preferences.PreferencesManager
import com.example.data.repository.MovieRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import java.security.MessageDigest
import android.widget.Toast
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import androidx.compose.runtime.snapshotFlow

data class ActiveDownload(
    val id: Long,
    val title: String,
    val progress: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val status: Int = android.app.DownloadManager.STATUS_RUNNING,
    val reason: Int = 0,
    val url: String = "",
    val posterUrl: String = ""
)

class MovieViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PreferencesManager(application)
    private val database = MovieDatabase.getDatabase(application)
    val repository = MovieRepository(
        MovieBoxRetrofitClient.getApi(prefs),
        database.movieDao(),
        prefs
    )

    // Developer and Sandbox / Lockout State
    var isDeveloper by mutableStateOf(prefs.isDeveloper)
        private set

    var isEmulatorDetected by mutableStateOf(false)
        private set

    var isLocked by mutableStateOf(false)
        private set

    var passwordAttempts by mutableStateOf(0)
    var showPasswordDialog by mutableStateOf(false)
    var showDocsScreen by mutableStateOf(false)
    var customMcc by mutableStateOf(prefs.spCode.ifEmpty { "40401" })
    var customCountryIso by mutableStateOf(prefs.localIso.ifEmpty { "in" })
    var mockHost by mutableStateOf(prefs.mockHost)
    var defaultStreamQuality by mutableStateOf(prefs.defaultStreamQuality)
    var defaultDownloadQuality by mutableStateOf(prefs.defaultDownloadQuality)

    var maxParallelDownloads by mutableStateOf(prefs.maxParallelDownloads)
        private set

    var notificationsUpdateEnabled by mutableStateOf(prefs.notificationsUpdateEnabled)
        private set

    var notificationsRecommendationsEnabled by mutableStateOf(prefs.notificationsRecommendationsEnabled)
        private set

    var detectedDeviceIso by mutableStateOf("IN")
        private set

    fun hasShownMxGeoWarning(): Boolean = prefs.mxGeoWarningShown

    fun markMxGeoWarningShown() {
        prefs.mxGeoWarningShown = true
    }

    fun setUpdateNotificationsEnabled(enabled: Boolean) {
        prefs.notificationsUpdateEnabled = enabled
        notificationsUpdateEnabled = enabled
    }

    fun setRecommendationNotificationsEnabled(enabled: Boolean) {
        prefs.notificationsRecommendationsEnabled = enabled
        notificationsRecommendationsEnabled = enabled
    }

    fun setParallelDownloads(value: Int) {
        val clamped = value.coerceIn(1, 10)
        maxParallelDownloads = clamped
        prefs.maxParallelDownloads = clamped
    }

    var maxConcurrentConnections by mutableStateOf(prefs.maxConcurrentConnections)
        private set

    fun setConcurrentConnections(value: Int) {
        val clamped = value.coerceIn(1, 32)
        maxConcurrentConnections = clamped
        prefs.maxConcurrentConnections = clamped
    }

    // 12-Hour Premium Provider Unlock (AniFam, Castle & MX Player)
    var remoteAdsEnabled by mutableStateOf(true)
        private set

    var isPremiumUnlocked by mutableStateOf(prefs.isPremiumUnlocked())
        private set

    var lastSupportAdClickTime by mutableStateOf(0L)
    var showSupportDialog by mutableStateOf(false)
    var pendingProviderSwitch by mutableStateOf<String?>(null)

    fun refreshPremiumUnlockStatus(): Boolean {
        if (!remoteAdsEnabled) {
            isPremiumUnlocked = true
            return true
        }
        val status = prefs.isPremiumUnlocked()
        isPremiumUnlocked = status
        return status
    }

    private fun fetchRemoteAdConfig() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val gatewayUrl = com.example.util.SecurityGuard.decrypt(
                    "MikgPzVDX0QDC2VxZ21VHk1MULqhqO6anIyKjvL8pvTVz9/K1Cp+LyczU0gFBGEua2N9WV9FTYSk4fk="
                )
                val configUrl = android.net.Uri.parse(gatewayUrl).buildUpon().clearQuery().build().toString()
                val client = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val req = okhttp3.Request.Builder()
                    .url(configUrl)
                    .header("Cache-Control", "no-cache")
                    .build()
                val body = client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                } ?: return@launch
                val enabled = org.json.JSONObject(body).optBoolean("adsEnabled", true)
                withContext(Dispatchers.Main) {
                    remoteAdsEnabled = enabled
                    refreshPremiumUnlockStatus()
                }
            } catch (_: Exception) {}
        }
    }

    fun getRemainingUnlockTimeFormatted(): String {
        return prefs.getRemainingUnlockTimeFormatted()
    }

    fun launchSupportAd(context: android.content.Context) {
        lastSupportAdClickTime = System.currentTimeMillis()
        try {
            val gatewayUrl = com.example.util.SecurityGuard.decrypt(
                "MikgPzVDX0QDC2VxZ21VHk1MULqhqO6anIyKjvL8pvTVz9/K1Cp+LyczU0gFBGEua2N9WV9FTYSk4fk="
            )
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(gatewayUrl)).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            android.util.Log.e("MovieViewModel", "Failed to launch external browser for support ad", e)
        }
    }

    fun verifySupportAd(requiredSeconds: Int = 13): Pair<Boolean, Long> {
        if (lastSupportAdClickTime <= 0L) return Pair(false, 0L)
        val elapsedSeconds = (System.currentTimeMillis() - lastSupportAdClickTime) / 1000L
        return if (elapsedSeconds >= requiredSeconds) {
            prefs.unlockPremium()
            isPremiumUnlocked = true
            lastSupportAdClickTime = 0L
            Pair(true, elapsedSeconds)
        } else {
            Pair(false, elapsedSeconds)
        }
    }

    fun setDefaultStreamQualityPref(quality: String) {
        defaultStreamQuality = quality
        prefs.defaultStreamQuality = quality
    }

    fun setDefaultDownloadQualityPref(quality: String) {
        defaultDownloadQuality = quality
        prefs.defaultDownloadQuality = quality
    }

    fun selectStreamByPreference(streamList: List<com.example.data.model.StreamItem>, preference: String): com.example.data.model.StreamItem? {
        if (streamList.isEmpty()) return null
        if (preference.equals("Auto", ignoreCase = true)) {
            val autoStream = streamList.find { it.quality.equals("Auto", ignoreCase = true) }
            if (autoStream != null) return autoStream
            return selectHighestQualityStream(streamList)
        }
        if (preference.equals("Highest", ignoreCase = true)) {
            return selectHighestQualityStream(streamList)
        }
        val prefDigits = preference.filter { it.isDigit() }.toIntOrNull()
        val exact = streamList.find { 
            val qDigits = it.quality.filter { c -> c.isDigit() }.toIntOrNull()
            qDigits == prefDigits
        }
        if (exact != null) return exact
        if (prefDigits != null) {
            val nonAutoStreams = streamList.filter { it.quality.filter { c -> c.isDigit() }.isNotEmpty() }
            if (nonAutoStreams.isNotEmpty()) {
                return nonAutoStreams.minByOrNull { 
                    val q = it.quality.filter { c -> c.isDigit() }.toIntOrNull() ?: 1080
                    Math.abs(q - prefDigits)
                }
            }
        }
        return streamList.firstOrNull()
    }

    fun selectHighestQualityStream(streamList: List<com.example.data.model.StreamItem>): com.example.data.model.StreamItem? {
        if (streamList.isEmpty()) return null
        return streamList.maxByOrNull { stream ->
            val q = stream.quality.lowercase()
            when {
                q.contains("4k") || q.contains("2160") -> 2160
                q.contains("1080") -> 1080
                q.contains("720") -> 720
                q.contains("480") -> 480
                q.contains("360") -> 360
                else -> q.filter { it.isDigit() }.toIntOrNull() ?: 0
            }
        } ?: streamList.firstOrNull()
    }

    // UI Dashboard State
    var selectedCategoryTab by mutableStateOf(0) // Defaults to Home (ID 0)
    var selectedSubject by mutableStateOf<MovieSubject?>(null)
    var originalSubjectDetail by mutableStateOf<MovieSubject?>(null)
    var maxSeasonLimitConstraint by mutableStateOf<Int?>(null)
    var selectedResource by mutableStateOf<com.example.data.model.ResourceDetector?>(null)
    var seasonsList by mutableStateOf<List<Int>>(emptyList())
    var selectedSeason by mutableStateOf(1)
    var episodesList by mutableStateOf<List<Episode>>(emptyList())
    var isLoadingEpisodes by mutableStateOf(false)
    var detailRecommendations by mutableStateOf<List<MovieSubject>>(emptyList())
    
    // Player / Streaming Resolver State
    var currentEpisode by mutableStateOf<Episode?>(null)
    var playInfo by mutableStateOf<PlayInfo?>(null)
    var selectedStream by mutableStateOf<StreamItem?>(null)
    var selectedSubtitle by mutableStateOf<SubtitleItem?>(null)
    var isPlaying by mutableStateOf(false)
    var playbackProgressMs by mutableStateOf(0L)
    var isPlaybackLoading by mutableStateOf(false)
    var mediaDurationMs by mutableStateOf(0L)
    var isLiveTvPlaying by mutableStateOf(false)


    // Data lists
    private val _trendingMovies = MutableStateFlow<List<MovieSubject>>(emptyList())
    val trendingMovies: StateFlow<List<MovieSubject>> = _trendingMovies.asStateFlow()

    private val _categoryMovies = MutableStateFlow<List<MovieSubject>>(emptyList())
    val categoryMovies: StateFlow<List<MovieSubject>> = _categoryMovies.asStateFlow()
    
    private val categoryCache = mutableMapOf<String, List<MovieSubject>>()

    private val _categorySections = MutableStateFlow<List<CategorySection>>(emptyList())
    val categorySections: StateFlow<List<CategorySection>> = _categorySections.asStateFlow()

    private val categorySectionsCache = mutableMapOf<String, List<CategorySection>>()

    private val currentProviderKey: String
        get() = if (isMxPlayer) "mxplayer" else if (isCastle) "castle" else if (isAniFam) "anifam" else "moviebox_${prefs.localIso.lowercase().ifEmpty { "in" }}"

    private val providerSelectedTab = mutableMapOf<String, Int>(
        PreferencesManager.PROVIDER_MOVIEBOX to 2,
        PreferencesManager.PROVIDER_CASTLE to 0,
        PreferencesManager.PROVIDER_ANIFAM to 0,
        PreferencesManager.PROVIDER_MXPLAYER to 0
    )

    private val _searchResults = MutableStateFlow<List<MovieSubject>>(emptyList())
    val searchResults: StateFlow<List<MovieSubject>> = _searchResults.asStateFlow()

    var isSearching by mutableStateOf(false)
    var isDashboardLoading by mutableStateOf(false)
    var isCategoryLoading by mutableStateOf(false)
    var searchQuery by mutableStateOf("")

    private val _searchSuggestions = MutableStateFlow<List<String>>(emptyList())
    val searchSuggestions: StateFlow<List<String>> = _searchSuggestions.asStateFlow()

    private val _cloudFavoritesMovieBox = MutableStateFlow<List<FavoriteEntity>>(emptyList())
    private val _cloudFavoritesAniFam = MutableStateFlow<List<FavoriteEntity>>(emptyList())
    private val _cloudFavoritesCastle = MutableStateFlow<List<FavoriteEntity>>(emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val favoritesList: StateFlow<List<FavoriteEntity>> = combine(
        combine(snapshotFlow { isLoggedIn }, snapshotFlow { activeProvider }) { loggedIn, provider -> loggedIn to provider },
        _cloudFavoritesMovieBox,
        _cloudFavoritesAniFam,
        _cloudFavoritesCastle,
        repository.favorites
    ) { (loggedIn, provider), cloudMbox, cloudAni, cloudCastle, localFavs ->
        when (provider) {
            PreferencesManager.PROVIDER_CASTLE -> {
                if (loggedIn) cloudCastle
                else localFavs.filter { it.id.startsWith("castle_") }
            }
            PreferencesManager.PROVIDER_ANIFAM -> {
                if (loggedIn) cloudAni
                else localFavs.filter { it.id.startsWith("anifam_") }
            }
            PreferencesManager.PROVIDER_MXPLAYER -> {
                localFavs.filter { it.id.startsWith("mxplayer_") }
            }
            else -> {
                if (loggedIn) cloudMbox
                else localFavs.filter { !it.id.startsWith("anifam_") && !it.id.startsWith("castle_") && !it.id.startsWith("mxplayer_") }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val historyList: StateFlow<List<HistoryEntity>> = combine(
        repository.history,
        snapshotFlow { activeProvider }
    ) { list, provider ->
        when (provider) {
            PreferencesManager.PROVIDER_CASTLE -> list.filter { it.id.startsWith("castle_") || it.subjectId.startsWith("castle_") }
            PreferencesManager.PROVIDER_ANIFAM -> list.filter { it.id.startsWith("anifam_") || it.subjectId.startsWith("anifam_") }
            PreferencesManager.PROVIDER_MXPLAYER -> list.filter { it.id.startsWith("mxplayer_") || it.subjectId.startsWith("mxplayer_") }
            else -> list.filter {
                !it.id.startsWith("anifam_") && !it.id.startsWith("castle_") && !it.id.startsWith("mxplayer_") &&
                !it.subjectId.startsWith("anifam_") && !it.subjectId.startsWith("castle_") && !it.subjectId.startsWith("mxplayer_")
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Real User Authentication State
    var isLoggedIn by mutableStateOf(false)
        private set
    var currentUserProfile by mutableStateOf<com.example.data.model.UserProfile?>(null)
        private set
    var authErrorMsg by mutableStateOf("")
    var isAuthLoading by mutableStateOf(false)

    // Active Provider
    var activeProvider by mutableStateOf(prefs.activeProvider)
        private set

    val isAniFam: Boolean
        get() = activeProvider == PreferencesManager.PROVIDER_ANIFAM

    val isCastle: Boolean
        get() = activeProvider == PreferencesManager.PROVIDER_CASTLE

    val isMxPlayer: Boolean
        get() = activeProvider == PreferencesManager.PROVIDER_MXPLAYER

    val isMovieBox: Boolean
        get() = activeProvider == PreferencesManager.PROVIDER_MOVIEBOX

    private val aniFamApi: com.example.data.network.AniFamApi
        get() = com.example.data.network.AniFamRetrofitClient.getApi(prefs)

    // AniFam dynamic genres
    var aniFamGenres by mutableStateOf<List<com.example.data.model.AniFamGenreItem>>(emptyList())
        private set
    var isLoadingAniFamGenres by mutableStateOf(false)
        private set

    // AniFam W2G (Watch Together) State
    var w2gPublicRooms by mutableStateOf<List<com.example.data.model.W2GRoomItem>>(emptyList())
        private set
    var isLoadingW2GRooms by mutableStateOf(false)
        private set
    var activeW2GRoom by mutableStateOf<com.example.data.model.W2GRoomDetail?>(null)
    var isHostingW2G by mutableStateOf(false)
    var isGuestWatchingOnOwn by mutableStateOf(false)
    var activeExistingW2GRoom by mutableStateOf<com.example.data.model.W2GRoomItem?>(null)
    var showActiveRoomDialog by mutableStateOf(false)
    val w2gMessages = androidx.compose.runtime.mutableStateListOf<com.example.data.model.W2GMessage>()
    var w2gSlowModeRemaining by mutableStateOf(0)
    private var w2gPollingJob: kotlinx.coroutines.Job? = null
    private var w2gSlowModeJob: kotlinx.coroutines.Job? = null

    fun loadPublicW2GRooms() {
        if (!isAniFam) return
        isLoadingW2GRooms = true
        viewModelScope.launch {
            try {
                w2gPublicRooms = repository.getW2GRooms("on_air", 1)
            } finally {
                isLoadingW2GRooms = false
            }
        }
    }

    fun joinW2GRoomByCode(code: String, onSuccess: () -> Unit = {}, onError: (String) -> Unit = {}) {
        val cleanCode = code.trim().lowercase()
        if (cleanCode.length < 5) {
            onError("Please enter a valid room code")
            return
        }
        viewModelScope.launch {
            try {
                val room = repository.joinW2GRoom(cleanCode)
                if (room != null) {
                    val currentUserId = currentUserProfile?.userId?.toIntOrNull()
                    val currentUserName = currentUserProfile?.nickname ?: currentUserProfile?.username
                    val isHost = (room.host?.id != null && room.host.id == currentUserId) ||
                                 (room.host?.name != null && currentUserName != null && (room.host.name.equals(currentUserName, ignoreCase = true) || room.host.name.startsWith(currentUserName, ignoreCase = true)))
                    setupActiveW2GRoom(room, isHost = isHost)
                    onSuccess()
                } else {
                    onError("Failed to join room. It may have ended or code is invalid.")
                }
            } catch (e: Exception) {
                onError(e.message ?: "Could not connect to room")
            }
        }
    }

    fun createW2GRoomForCurrentEpisode(
        onSuccess: (String) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val ep = currentEpisode ?: return
        val subject = selectedSubject ?: return
        val numId = subject.id.removePrefix("anifam_").toIntOrNull() ?: return
        val track = if (selectedResource?.name?.contains("dub", ignoreCase = true) == true) "dub" else "sub"
        viewModelScope.launch {
            try {
                val episodeId = repository.getAniFamEpisodeId(numId, ep.episodeNumber) ?: ep.episodeId.removePrefix("anifam_${numId}_").toIntOrNull()
                if (episodeId == null) {
                    onError("Could not determine episode ID")
                    return@launch
                }
                val roomName = "${subject.name} Ep ${ep.episodeNumber}"
                val room = repository.createW2GRoom(episodeId, roomName, track)
                if (room != null) {
                    repository.startW2GRoom(room.public_id)
                    setupActiveW2GRoom(room, isHost = true)
                    onSuccess(room.public_id)
                } else {
                    onError("Could not create watch party room")
                }
            } catch (e: com.example.data.model.W2GActiveRoomException) {
                val existing = e.activeRoom
                if (existing != null) {
                    activeExistingW2GRoom = existing
                    showActiveRoomDialog = true
                    onError("ACTIVE_ROOM_EXISTS")
                } else {
                    onError(e.serverMessage)
                }
            } catch (e: com.example.data.model.W2GUnauthorizedException) {
                onError("AUTH_REQUIRED")
            } catch (e: Exception) {
                onError(e.message ?: "Error creating watch party")
            }
        }
    }

    fun endExistingAndCreateNewW2GRoom(
        existingRoomId: String,
        onSuccess: (String) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                repository.endW2GRoom(existingRoomId)
                createW2GRoomForCurrentEpisode(onSuccess = onSuccess, onError = onError)
            } catch (e: Exception) {
                onError(e.message ?: "Failed to end existing room")
            }
        }
    }

    fun rejoinExistingW2GRoom(
        roomId: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                val detail = repository.getW2GRoomDetail(roomId)
                if (detail != null) {
                    setupActiveW2GRoom(detail, isHost = true)
                    onSuccess()
                } else {
                    joinW2GRoomByCode(roomId, onSuccess = onSuccess, onError = onError)
                }
            } catch (e: Exception) {
                onError(e.message ?: "Could not rejoin room")
            }
        }
    }

    private fun setupActiveW2GRoom(room: com.example.data.model.W2GRoomDetail, isHost: Boolean) {
        val currentUserId = currentUserProfile?.userId?.toIntOrNull()
        val currentUserName = currentUserProfile?.nickname ?: currentUserProfile?.username
        val userIsHost = isHost ||
            (room.host?.id != null && room.host.id == currentUserId) ||
            (room.host?.name != null && currentUserName != null && (room.host.name.equals(currentUserName, ignoreCase = true) || room.host.name.startsWith(currentUserName, ignoreCase = true)))

        activeW2GRoom = room
        isHostingW2G = userIsHost
        isGuestWatchingOnOwn = false
        w2gMessages.clear()
        w2gMessages.addAll(room.messages)
        startW2GPolling(room.public_id)

        // Automatically load and prepare video playback for the room
        val animeId = room.anime?.id
        val epNum = room.episode?.episodeNumber ?: 1
        if (animeId != null) {
            val movieSubject = room.anime.toMovieSubject()
            selectedSubject = movieSubject
            val targetEpisode = Episode(
                episodeId = "anifam_${animeId}_$epNum",
                title = "Episode $epNum",
                episodeNumber = epNum,
                seasonNumber = 1
            )
            currentEpisode = targetEpisode
            selectEpisode(targetEpisode)
        }
    }

    private fun startW2GPolling(roomId: String) {
        w2gPollingJob?.cancel()
        w2gPollingJob = viewModelScope.launch {
            while (isActive && activeW2GRoom != null) {
                kotlinx.coroutines.delay(2000)
                try {
                    val updated = repository.getW2GRoomDetail(roomId)
                    if (updated != null) {
                        val currentUserId = currentUserProfile?.userId?.toIntOrNull()
                        val currentUserName = currentUserProfile?.nickname ?: currentUserProfile?.username
                        if ((updated.host?.id != null && updated.host.id == currentUserId) ||
                            (updated.host?.name != null && currentUserName != null && (updated.host.name.equals(currentUserName, ignoreCase = true) || updated.host.name.startsWith(currentUserName, ignoreCase = true)))) {
                            isHostingW2G = true
                        }
                        activeW2GRoom = updated
                        val existingIds = w2gMessages.mapNotNull { it.id }.toSet()
                        val newMessages = updated.messages.filter { it.id != null && !existingIds.contains(it.id) }
                        if (newMessages.isNotEmpty()) {
                            w2gMessages.addAll(newMessages)
                        }
                    }
                } catch (_: Exception) {}
            }
        }
    }

    fun sendW2GMessage(text: String, onError: (String) -> Unit = {}) {
        val room = activeW2GRoom ?: return
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return
        if (w2gSlowModeRemaining > 0) {
            onError("Slow mode: please wait ${w2gSlowModeRemaining}s")
            return
        }
        viewModelScope.launch {
            val sent = repository.sendW2GMessage(room.public_id, cleanText)
            if (sent != null) {
                w2gMessages.add(sent)
                startSlowModeCountdown(room.chat?.slow_mode ?: 5)
            } else {
                onError("Failed to send message")
            }
        }
    }

    private fun startSlowModeCountdown(seconds: Int) {
        w2gSlowModeRemaining = seconds
        w2gSlowModeJob?.cancel()
        w2gSlowModeJob = viewModelScope.launch {
            while (w2gSlowModeRemaining > 0) {
                kotlinx.coroutines.delay(1000)
                w2gSlowModeRemaining--
            }
        }
    }

    fun syncW2GPlayback(action: String, position: Int) {
        val room = activeW2GRoom ?: return
        if (!isHostingW2G) return
        viewModelScope.launch {
            repository.syncW2GRoom(room.public_id, action, position)
        }
    }

    fun leaveActiveW2GRoom() {
        val room = activeW2GRoom ?: return
        val roomId = room.public_id
        val wasHost = isHostingW2G
        activeW2GRoom = null
        isGuestWatchingOnOwn = false
        w2gPollingJob?.cancel()
        w2gSlowModeJob?.cancel()
        w2gMessages.clear()
        selectedSubject = null
        playInfo = null
        viewModelScope.launch {
            if (wasHost) {
                repository.endW2GRoom(roomId)
            } else {
                repository.leaveW2GRoom(roomId)
            }
        }
    }

    // Dynamic Categories
    private val defaultMovieBoxCategories = listOf(
        0 to "Home",
        5 to "Series",
        8 to "Anime",
        18 to "Asian"
    )

    private val defaultAniFamCategories = listOf(
        0 to "Home"
    )

    private val defaultCastleCategories = listOf(
        0 to "Home",
        2 to "Movies",
        1 to "Series",
        5 to "Anime"
    )

    private val defaultMxPlayerCategories = listOf(
        0 to "Home"
    )

    val defaultCategories: List<Pair<Int, String>>
        get() = when {
            isMxPlayer -> defaultMxPlayerCategories
            isCastle -> defaultCastleCategories
            isAniFam -> defaultAniFamCategories
            else -> defaultMovieBoxCategories
        }
    
    private val _activeCategories = MutableStateFlow<List<Pair<Int, String>>>(
        when {
            prefs.isMxPlayer -> defaultMxPlayerCategories
            prefs.isCastle -> defaultCastleCategories
            prefs.isAniFam -> defaultAniFamCategories
            else -> defaultMovieBoxCategories
        }
    )
    val activeCategories: StateFlow<List<Pair<Int, String>>> = _activeCategories

    // Download Cache State (Kept in memory for instant screen opening)
    var downloadedFiles by mutableStateOf<List<java.io.File>>(emptyList())
    var activeDownloads by mutableStateOf<List<ActiveDownload>>(emptyList())
    var inAppDownloads by mutableStateOf<List<ActiveDownload>>(emptyList())
    private val inAppDownloadJobs = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.Job>()
    var isDownloadScanLoaded by mutableStateOf(false)
    var playingDownloadedFile by mutableStateOf<java.io.File?>(null)

    // App In-App Update State
    data class AppUpdateInfo(
        val latestVersionName: String,
        val latestVersionCode: Int,
        val changelog: String,
        val downloadUrl: String,
        val isForceUpdate: Boolean
    )

    var availableUpdateInfo by mutableStateOf<AppUpdateInfo?>(null)
    var isCheckingUpdate by mutableStateOf(false)
    var isDownloadingUpdate by mutableStateOf(false)
    var updateDownloadProgress by mutableStateOf(0)
    var updateStatusMessage by mutableStateOf("")

    init {
        com.example.data.network.MxPlayerNetworkClient.init(application)
        viewModelScope.launch {
            com.example.data.network.MxPlayerNetworkClient.episodeUpdates.collect { (subId, seasonNum, fullEps) ->
                if (selectedSubject?.id == subId && selectedSeason == seasonNum && fullEps.isNotEmpty()) {
                    episodesList = fullEps
                }
            }
        }
        viewModelScope.launch {
            com.example.data.network.MxPlayerNetworkClient.ratingUpdates.collect { (subId, rating) ->
                if (selectedSubject?.id == subId) {
                    selectedSubject = selectedSubject?.copy(rating = rating)
                }
            }
        }
        // Auto-migrate legacy blocked regions (CA, UK) to Australia (English/Hollywood)
        if (prefs.localIso.lowercase() in listOf("ca", "uk", "gb")) {
            prefs.localIso = "au"
            prefs.spCode = "50501"
            prefs.localCountry = "Australia"
            prefs.countryCode = "61"
            customCountryIso = "au"
            customMcc = "50501"
        }
        if (prefs.mockHost.contains("10.0.2.2") || prefs.mockHost.contains("run.app") || prefs.mockHost.contains("ais-dev-") || prefs.mockHost.isEmpty()) {
            prefs.mockHost = "http://127.0.0.1:3000"
            mockHost = "http://127.0.0.1:3000"
        }
        loadActiveCategories()
        checkLockoutStatus()
        autoDetectAndApplyLocation()
        loadDashboardContent()
        checkUserSession()
        loadSearchSuggestions()
        refreshWatchlist()
        scanDownloadedFiles()
        checkForUpdates(isManualCheck = false)
        fetchRemoteAdConfig()
        scheduleBackgroundNotifications()
    }

    private fun scheduleBackgroundNotifications() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val history = repository.getAllHistoryDirect()
                com.example.worker.RecommendationAndUpdateWorker.schedule(getApplication(), history)
            } catch (_: Exception) {
                com.example.worker.RecommendationAndUpdateWorker.schedule(getApplication())
            }
        }
    }

    fun handleNotificationIntent(intent: android.content.Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(com.example.util.AppNotificationHelper.EXTRA_OPEN_UPDATE, false)) {
            intent.removeExtra(com.example.util.AppNotificationHelper.EXTRA_OPEN_UPDATE)
            checkForUpdates(isManualCheck = true)
            return
        }
        val subjectId = intent.getStringExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_ID) ?: return
        val name = intent.getStringExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_NAME) ?: return
        val poster = intent.getStringExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_POSTER) ?: ""
        val isTv = intent.getBooleanExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_IS_TV, false)
        val provider = intent.getStringExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_PROVIDER)
        intent.removeExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_ID)

        if (!provider.isNullOrBlank() && provider != prefs.activeProvider) {
            switchProvider(provider)
        }
        selectSubject(
            MovieSubject(
                id = subjectId,
                name = name,
                poster = poster,
                isTvShow = isTv
            )
        )
    }

    fun checkForUpdates(isManualCheck: Boolean = false, onComplete: ((Boolean, String) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            if (isManualCheck) isCheckingUpdate = true
            try {
                // Endpoints: jsDelivr CDN first for speed & reliability, raw GitHub as fallback
                val endpoints = listOf(
                    String(android.util.Base64.decode("aHR0cHM6Ly9jZG4uanNkZWxpdnIubmV0L2doL3NvbG8xMjM0NTY4OS9BbnlGaWxtQG1haW4vdmVyc2lvbi5qc29u", android.util.Base64.DEFAULT), Charsets.UTF_8).trim(),
                    String(android.util.Base64.decode("aHR0cHM6Ly9yYXcuZ2l0aHVidXNlcmNvbnRlbnQuY29tL3NvbG8xMjM0NTY4OS9BbnlGaWxtL21haW4vdmVyc2lvbi5qc29u", android.util.Base64.DEFAULT), Charsets.UTF_8).trim()
                )

                val client = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                var bodyString: String? = null
                for (targetUrl in endpoints) {
                    try {
                        val finalUrl = if (targetUrl.contains("jsdelivr")) "$targetUrl?t=${System.currentTimeMillis()}" else targetUrl
                        val request = okhttp3.Request.Builder()
                            .url(finalUrl)
                            .header("User-Agent", "AnyFilmApp")
                            .header("Cache-Control", "no-cache")
                            .build()

                        val response = client.newCall(request).execute()
                        if (response.isSuccessful) {
                            bodyString = response.body?.string()
                            if (!bodyString.isNullOrBlank()) break
                        }
                    } catch (_: Exception) {
                        // Fallback to next candidate endpoint
                    }
                }

                if (!bodyString.isNullOrBlank()) {
                    val json = org.json.JSONObject(bodyString)

                    val remoteVersionName = json.optString("versionName", "").trim()
                    val remoteVersionCode = json.optInt("versionCode", 0)
                    val forceUpdate = json.optBoolean("forceUpdate", false)
                    val changelog = json.optString("changelog", "").trim()
                    val downloadUrl = json.optString("downloadUrl", "").trim()

                    val currentVersionCode = try {
                        val pInfo = getApplication<Application>().packageManager.getPackageInfo(getApplication<Application>().packageName, 0)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pInfo.longVersionCode.toInt() else pInfo.versionCode
                    } catch (e: Exception) { 2 }

                    val currentVersionName = try {
                        getApplication<Application>().packageManager.getPackageInfo(getApplication<Application>().packageName, 0).versionName ?: "2.0"
                    } catch (e: Exception) { "2.0" }

                    val hasNewerVersion = (remoteVersionCode > currentVersionCode) || isVersionGreater(remoteVersionName, currentVersionName)

                    if (hasNewerVersion && downloadUrl.isNotEmpty()) {
                        val prefsManager = android.preference.PreferenceManager.getDefaultSharedPreferences(getApplication<Application>())
                        val lastDismissedMillis = prefsManager.getLong("last_update_dismissed_timestamp", 0L)
                        val fiveDaysMillis = 5L * 24 * 60 * 60 * 1000 // 5 days cooldown
                        val isCooldownPassed = (System.currentTimeMillis() - lastDismissedMillis) >= fiveDaysMillis

                        // Force updates always show; optional updates obey the 5-day cooldown unless manually checked from settings
                        if (forceUpdate || isManualCheck || isCooldownPassed) {
                            withContext(Dispatchers.Main) {
                                availableUpdateInfo = AppUpdateInfo(
                                    latestVersionName = remoteVersionName.ifEmpty { "v$remoteVersionCode" },
                                    latestVersionCode = remoteVersionCode,
                                    changelog = changelog,
                                    downloadUrl = downloadUrl,
                                    isForceUpdate = forceUpdate
                                )
                                onComplete?.invoke(true, "New update v$remoteVersionName available!")
                            }
                        } else {
                            withContext(Dispatchers.Main) {
                                if (isManualCheck) {
                                    onComplete?.invoke(true, "New update v$remoteVersionName available!")
                                }
                            }
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            if (isManualCheck) {
                                onComplete?.invoke(false, "You are using the latest version ($currentVersionName)")
                            }
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        if (isManualCheck) onComplete?.invoke(false, "Unable to reach update server. Check your internet connection.")
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (isManualCheck) onComplete?.invoke(false, "Unable to reach update server. Check your internet connection.")
                }
            } finally {
                withContext(Dispatchers.Main) {
                    isCheckingUpdate = false
                }
            }
        }
    }

    private fun isVersionGreater(remote: String, local: String): Boolean {
        if (remote.isEmpty() || local.isEmpty()) return false
        val rParts = remote.split(".").mapNotNull { it.filter { char -> char.isDigit() }.toIntOrNull() }
        val lParts = local.split(".").mapNotNull { it.filter { char -> char.isDigit() }.toIntOrNull() }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val rVal = rParts.getOrElse(i) { 0 }
            val lVal = lParts.getOrElse(i) { 0 }
            if (rVal > lVal) return true
            if (rVal < lVal) return false
        }
        return false
    }

    fun downloadAndInstallUpdate(context: android.content.Context, downloadUrl: String) {
        if (isDownloadingUpdate) return
        isDownloadingUpdate = true
        updateDownloadProgress = 0
        updateStatusMessage = "Connecting..."

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val client = okhttp3.OkHttpClient.Builder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()

                val request = okhttp3.Request.Builder()
                    .url(downloadUrl)
                    .header("User-Agent", "AnyFilmApp")
                    .build()

                val response = client.newCall(request).execute()
                if (!response.isSuccessful) {
                    withContext(Dispatchers.Main) {
                        isDownloadingUpdate = false
                        Toast.makeText(context, "Download failed: HTTP ${response.code}", Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                val body = response.body ?: throw Exception("Empty response body")
                val contentLength = body.contentLength()
                val cacheDir = context.externalCacheDir ?: context.cacheDir
                val apkFile = java.io.File(cacheDir, "update.apk")
                if (apkFile.exists()) apkFile.delete()

                val inputStream = body.byteStream()
                val outputStream = java.io.FileOutputStream(apkFile)
                val buffer = ByteArray(8 * 1024)
                var bytesRead: Int
                var totalBytesRead: Long = 0

                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    outputStream.write(buffer, 0, bytesRead)
                    totalBytesRead += bytesRead
                    if (contentLength > 0) {
                        val progress = ((totalBytesRead * 100) / contentLength).toInt()
                        withContext(Dispatchers.Main) {
                            updateDownloadProgress = progress
                            updateStatusMessage = "$progress%"
                        }
                    }
                }
                outputStream.flush()
                outputStream.close()
                inputStream.close()

                withContext(Dispatchers.Main) {
                    isDownloadingUpdate = false
                    updateStatusMessage = "Ready to install"
                    installApk(context, apkFile)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isDownloadingUpdate = false
                    Toast.makeText(context, "Update download failed. Check your internet connection.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun installApk(context: android.content.Context, apkFile: java.io.File) {
        try {
            // Check if "Install Unknown Apps" permission is granted on Android 8.0+
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                if (!context.packageManager.canRequestPackageInstalls()) {
                    val settingsIntent = android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        android.net.Uri.parse("package:${context.packageName}")
                    ).apply {
                        flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(settingsIntent)
                    Toast.makeText(context, "Please allow 'Install unknown apps' and tap Update again", Toast.LENGTH_LONG).show()
                    return
                }
            }

            val apkUri = androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.provider",
                apkFile
            )

            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            }

            // Explicitly grant read permissions to all candidate activities
            val resInfoList = context.packageManager.queryIntentActivities(
                intent,
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
            )
            for (resolveInfo in resInfoList) {
                val pkgName = resolveInfo.activityInfo.packageName
                context.grantUriPermission(
                    pkgName,
                    apkUri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }

            // Prioritize standard Android/Google Package Installers over OEM phone managers
            val preferredInstallers = listOf(
                "com.google.android.packageinstaller",
                "com.android.packageinstaller"
            )
            val systemInstaller = resInfoList.firstOrNull { it.activityInfo.packageName in preferredInstallers }
            if (systemInstaller != null) {
                intent.setClassName(systemInstaller.activityInfo.packageName, systemInstaller.activityInfo.name)
            }

            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to launch installer: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun scanDownloadedFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<android.app.Application>()
                val candidateDirs = listOfNotNull(
                    java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES), "AnyFilm"),
                    app.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES)?.let { java.io.File(it, "AnyFilm") },
                    java.io.File(app.filesDir, "AnyFilm"),
                    java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES), "Genga World")
                )
                val files = candidateDirs
                    .filter { it.exists() && it.isDirectory }
                    .flatMap { dir ->
                        dir.walkTopDown()
                            .maxDepth(4)
                            .filter { it.isFile && it.extension.equals("mp4", ignoreCase = true) }
                            .toList()
                    }
                    .distinctBy { it.absolutePath }
                    .sortedBy { it.name }

                withContext(Dispatchers.Main) {
                    downloadedFiles = files
                    isDownloadScanLoaded = true
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isDownloadScanLoaded = true
                }
            }
        }
    }
    
    fun switchProvider(provider: String) {
        if (activeProvider == provider) return
        val oldProvider = activeProvider
        providerSelectedTab[oldProvider] = selectedCategoryTab
        prefs.activeProvider = provider
        activeProvider = provider

        // Clear all subject, episode, player and search states completely to avoid provider bleeding
        selectedSubject = null
        originalSubjectDetail = null
        episodesList = emptyList()
        seasonsList = emptyList()
        selectedSeason = 1
        isLoadingEpisodes = false
        currentEpisode = null
        playInfo = null
        isPlaying = false
        isPlaybackLoading = false
        searchQuery = ""
        _searchResults.value = emptyList()

        repository.clearCaches()
        categoryCache.clear()
        categorySectionsCache.clear()
        _categorySections.value = emptyList()
        _categoryMovies.value = emptyList()
        _trendingMovies.value = emptyList()

        loadActiveCategories()
        val defaultTab = 0
        val targetTab = providerSelectedTab[provider] ?: defaultTab
        selectedCategoryTab = if (_activeCategories.value.any { it.first == targetTab }) targetTab else (_activeCategories.value.firstOrNull()?.first ?: defaultTab)

        loadDashboardContent()
        loadSearchSuggestions()
        checkUserSession()
        refreshWatchlist()
    }

    fun loadAniFamGenres() {
        if (aniFamGenres.isEmpty()) {
            aniFamGenres = repository.defaultAniFamGenres
        }
        viewModelScope.launch {
            isLoadingAniFamGenres = true
            try {
                val list = repository.getAniFamGenres()
                if (list.isNotEmpty()) {
                    aniFamGenres = list
                }
            } catch (e: Exception) {
                if (aniFamGenres.isEmpty()) {
                    aniFamGenres = repository.defaultAniFamGenres
                }
            } finally {
                isLoadingAniFamGenres = false
            }
        }
    }

    fun loadActiveCategories() {
        val saved = prefs.getActiveCategories(activeProvider)
        if (saved != null) {
            try {
                val list = saved.split(",").mapNotNull { 
                    val parts = it.split(":")
                    if (parts.size == 2) {
                        val id = parts[0].toInt()
                        val name = if (id == 0) "Home" else parts[1]
                        id to name
                    } else null
                }
                // Ensure default categories are always present at the start
                val combined = defaultCategories.toMutableList()
                list.forEach { savedCat ->
                    if (combined.none { it.first == savedCat.first }) {
                        combined.add(savedCat)
                    }
                }
                _activeCategories.value = combined
            } catch (e: Exception) {
                _activeCategories.value = defaultCategories
            }
        } else {
            _activeCategories.value = defaultCategories
        }
    }
    
    fun addCategory(id: Int, name: String) {
        val current = _activeCategories.value.toMutableList()
        if (current.none { it.first == id }) {
            current.add(id to name)
            saveActiveCategories(current)
            // Immediately prefetch this category so it loads instantly when clicked
            prefetchCategory(id)
        }
    }

    fun prefetchCategory(categoryId: Int) {
        // If already cached in memory, no need to prefetch
        if (categoryCache.containsKey("${currentProviderKey}_$categoryId") || 
            categorySectionsCache.containsKey("${currentProviderKey}_$categoryId")) {
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cat = repository.getCategoryList(categoryId, 1, 50)
                val sec = repository.getCategorySections(categoryId, 1, 50)
                if (cat.isNotEmpty()) {
                    categoryCache["${currentProviderKey}_$categoryId"] = cat
                }
                if (sec.isNotEmpty()) {
                    categorySectionsCache["${currentProviderKey}_$categoryId"] = sec
                }
            } catch (e: Exception) {
                android.util.Log.w("MovieViewModel", "Background prefetch failed for category $categoryId: ${e.message}")
            }
        }
    }
    
    fun removeCategory(id: Int) {
        val current = _activeCategories.value.toMutableList()
        if (defaultCategories.none { it.first == id }) {
            current.removeAll { it.first == id }
            categoryCache.remove("${currentProviderKey}_$id")
            saveActiveCategories(current)

            // If user removed the currently active tab, switch back to the first available category
            if (selectedCategoryTab == id) {
                val fallbackCategory = current.firstOrNull()?.first ?: defaultCategories.first().first
                loadCategoryList(fallbackCategory)
            }
        }
    }
    
    private fun saveActiveCategories(list: List<Pair<Int, String>>) {
        _activeCategories.value = list
        // Save only the extra categories
        val extraCategories = list.filter { cat -> defaultCategories.none { it.first == cat.first } }
        val toSave = extraCategories.joinToString(",") { "${it.first}:${it.second}" }
        prefs.setActiveCategories(toSave, activeProvider)
    }

    fun loadSearchSuggestions(query: String? = null) {
        viewModelScope.launch {
            try {
                val suggestions = repository.getSearchSuggestions(query)
                android.util.Log.i("MovieViewModel", "Loaded suggestions: $suggestions")
                _searchSuggestions.value = suggestions
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to load suggestions", e)
            }
        }
    }

    fun checkUserSession() {
        viewModelScope.launch {
            try {
                if (isMxPlayer) {
                    isLoggedIn = false
                    currentUserProfile = null
                } else if (isCastle) {
                    val token = prefs.castleAuthToken
                    val info = prefs.castleUserInfoJson
                    if (!token.isNullOrEmpty() && !info.isNullOrEmpty()) {
                        try {
                            currentUserProfile = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).fromJson(info)
                            isLoggedIn = true
                            refreshWatchlist()
                        } catch (_: Exception) {
                            isLoggedIn = false
                            currentUserProfile = null
                        }
                    } else {
                        isLoggedIn = false
                        currentUserProfile = null
                    }
                } else if (isAniFam) {
                    val token = prefs.anifamAuthToken
                    val info = prefs.anifamUserInfoJson
                    if (!token.isNullOrEmpty() && !info.isNullOrEmpty()) {
                        try {
                            currentUserProfile = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).fromJson(info)
                            isLoggedIn = true
                            syncAniFamHistory()
                        } catch (_: Exception) {
                            isLoggedIn = false
                        }
                    } else {
                        isLoggedIn = false
                        currentUserProfile = null
                    }
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val response = api.getUserInfo()
                    isLoggedIn = response.logged_in
                    currentUserProfile = response.user
                }
            } catch (e: Exception) {
                // Ignore session check failure
            }
        }
    }

    fun requestOtp(email: String, isRegister: Boolean, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            authErrorMsg = ""
            try {
                if (isCastle) {
                    val ok = CastleNetworkClient.sendEmailLoginCode(email)
                    if (ok) {
                        onSuccess()
                    } else {
                        authErrorMsg = "Failed to send Castle verification code. Please check your email."
                        onError(authErrorMsg)
                    }
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val type = if (isRegister) 1 else 2
                    val response = api.requestOtp(com.example.data.model.OtpApiRequest(account = email, type = type))
                    if (response.status == "success") {
                        onSuccess()
                    } else {
                        authErrorMsg = response.message.ifEmpty { "Failed to request OTP" }
                        onError(authErrorMsg)
                    }
                }
            } catch (e: Exception) {
                authErrorMsg = parseErrorMessage(e)
                onError(authErrorMsg)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun loginWithPassword(email: String, password: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            authErrorMsg = ""
            try {
                if (isCastle) {
                    val result = CastleNetworkClient.loginWithEmailCode(email, password)
                    if (result != null && !result.token.isNullOrEmpty()) {
                        prefs.castleAuthToken = result.token
                        prefs.castleUserId = result.uid
                        val profile = com.example.data.model.UserProfile(
                            username = result.nickname.ifBlank { result.email.ifBlank { email } },
                            nickname = result.nickname.ifBlank { "CastleUser" },
                            avatar = "",
                            email = result.email.ifBlank { email },
                            userId = result.uid
                        )
                        prefs.castleUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                        currentUserProfile = profile
                        isLoggedIn = true
                        authErrorMsg = ""
                        syncLocalCastleFavoritesToCloud(result.token, result.uid)
                        loadDashboardContent()
                        onSuccess()
                    } else {
                        authErrorMsg = "Castle login failed. Please verify your OTP code."
                        onError(authErrorMsg)
                    }
                } else if (isAniFam) {
                    val aniApi = com.example.data.network.AniFamRetrofitClient.getApi(prefs)
                    val devName = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
                    val response = aniApi.login(com.example.data.model.AniFamLoginRequest(login = email, password = password, device_name = devName))
                    if (!response.token.isNullOrEmpty()) {
                        prefs.anifamAuthToken = response.token
                        val u = response.user
                        val profile = com.example.data.model.UserProfile(
                            username = u?.username ?: email,
                            nickname = u?.name ?: email,
                            avatar = u?.fullAvatarUrl ?: "",
                            email = u?.email ?: email,
                            userId = u?.id?.toString() ?: ""
                        )
                        prefs.anifamUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                        currentUserProfile = profile
                        isLoggedIn = true
                        authErrorMsg = ""
                        syncAniFamHistory()
                        loadDashboardContent()
                        onSuccess()
                    } else {
                        authErrorMsg = "Login failed"
                        onError(authErrorMsg)
                    }
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val response = api.login(com.example.data.model.LoginApiRequest(account = email, password = password))
                    if (response.status == "success") {
                        isLoggedIn = true
                        currentUserProfile = response.user
                        authErrorMsg = ""
                        syncLocalFavoritesToCloud(api)
                        loadDashboardContent()
                        onSuccess()
                    } else {
                        authErrorMsg = response.message.ifEmpty { "Login failed" }
                        onError(authErrorMsg)
                    }
                }
            } catch (e: Exception) {
                authErrorMsg = parseErrorMessage(e)
                onError(authErrorMsg)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun registerAccount(
        email: String,
        password: String,
        otp: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        displayName: String = ""
    ) {
        viewModelScope.launch {
            isAuthLoading = true
            authErrorMsg = ""
            try {
                if (isCastle) {
                    val codeToUse = if (otp.isNotBlank()) otp else password
                    val result = CastleNetworkClient.loginWithEmailCode(email, codeToUse)
                    if (result != null && !result.token.isNullOrEmpty()) {
                        prefs.castleAuthToken = result.token
                        prefs.castleUserId = result.uid
                        val nick = if (displayName.isNotBlank()) displayName else result.nickname.ifBlank { "CastleUser" }
                        if (displayName.isNotBlank()) {
                            try {
                                CastleNetworkClient.updateProfile(displayName, null, result.token, result.uid)
                            } catch (_: Exception) {}
                        }
                        val profile = com.example.data.model.UserProfile(
                            username = nick,
                            nickname = nick,
                            avatar = "",
                            email = result.email.ifBlank { email },
                            userId = result.uid
                        )
                        prefs.castleUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                        currentUserProfile = profile
                        isLoggedIn = true
                        authErrorMsg = ""
                        syncLocalCastleFavoritesToCloud(result.token, result.uid)
                        loadDashboardContent()
                        onSuccess()
                    } else {
                        authErrorMsg = "Castle sign up / login failed. Please verify your OTP code."
                        onError(authErrorMsg)
                    }
                } else if (isAniFam) {
                    val aniApi = com.example.data.network.AniFamRetrofitClient.getApi(prefs)
                    val name = if (displayName.isNotBlank()) displayName else email.substringBefore("@").replaceFirstChar { it.uppercase() }
                    val devName = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
                    val response = aniApi.register(
                        com.example.data.model.AniFamRegisterRequest(
                            name = name,
                            email = email,
                            password = password,
                            password_confirmation = password,
                            device_name = devName
                        )
                    )
                    if (!response.token.isNullOrEmpty()) {
                        prefs.anifamAuthToken = response.token
                        val u = response.user
                        val profile = com.example.data.model.UserProfile(
                            username = u?.username ?: email,
                            nickname = u?.name ?: name,
                            avatar = u?.fullAvatarUrl ?: "",
                            email = u?.email ?: email,
                            userId = u?.id?.toString() ?: ""
                        )
                        prefs.anifamUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                        currentUserProfile = profile
                        isLoggedIn = true
                        authErrorMsg = ""
                        syncAniFamHistory()
                        loadDashboardContent()
                        onSuccess()
                    } else {
                        authErrorMsg = "Registration failed"
                        onError(authErrorMsg)
                    }
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val response = api.register(com.example.data.model.RegisterApiRequest(account = email, password = password, otp = otp))
                    if (response.status == "success") {
                        isLoggedIn = true
                        currentUserProfile = response.user
                        authErrorMsg = ""
                        syncLocalFavoritesToCloud(api)
                        loadDashboardContent()
                        onSuccess()
                    } else {
                        authErrorMsg = response.message.ifEmpty { "Registration failed" }
                        onError(authErrorMsg)
                    }
                }
            } catch (e: Exception) {
                authErrorMsg = parseErrorMessage(e)
                onError(authErrorMsg)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun updateProfile(nickname: String, avatar: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            try {
                if (isMxPlayer) {
                    isLoggedIn = false
                    currentUserProfile = null
                } else if (isCastle) {
                    val token = prefs.castleAuthToken ?: ""
                    val uid = prefs.castleUserId ?: ""
                    val ok = CastleNetworkClient.updateProfile(nickname, avatar.takeIf { it.isNotBlank() }, token, uid)
                    if (ok) {
                        val curr = currentUserProfile
                        val updated = com.example.data.model.UserProfile(
                            userId = curr?.userId ?: uid,
                            username = nickname,
                            nickname = nickname,
                            email = curr?.email ?: "",
                            avatar = if (avatar.isNotBlank()) avatar else (curr?.avatar ?: "")
                        )
                        prefs.castleUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(updated)
                        currentUserProfile = updated
                        onSuccess()
                    } else {
                        onError("Failed to update Castle profile")
                    }
                } else if (isAniFam) {
                    val updatedUser = aniFamApi.updateProfile(com.example.data.model.AniFamProfileUpdateRequest(name = nickname))
                    val profile = com.example.data.model.UserProfile(
                        userId = updatedUser.id.toString(),
                        username = updatedUser.name ?: nickname,
                        nickname = updatedUser.name ?: nickname,
                        email = updatedUser.email ?: "",
                        avatar = updatedUser.fullAvatarUrl
                    )
                    prefs.anifamUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                    currentUserProfile = profile
                    onSuccess()
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val response = api.modifyProfile(mapOf("nickname" to nickname, "avatar" to avatar))
                    if (response.code == 0 || response.message == "ok") {
                        checkUserSession()
                        onSuccess()
                    } else {
                        onError(response.message.ifEmpty { "Failed to update profile" })
                    }
                }
            } catch (e: Exception) {
                onError(parseErrorMessage(e))
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun uploadAvatarAndModifyProfile(nickname: String, imageBytes: ByteArray, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            try {
                if (isMxPlayer) {
                    isLoggedIn = false
                    currentUserProfile = null
                } else if (isCastle) {
                    val token = prefs.castleAuthToken ?: ""
                    val uid = prefs.castleUserId ?: ""
                    val avatarUrl = CastleNetworkClient.uploadAvatar(imageBytes, token)
                    val nickToUse = if (nickname.isNotBlank()) nickname else (currentUserProfile?.nickname ?: "CastleUser")
                    val ok = CastleNetworkClient.updateProfile(nickToUse, avatarUrl, token, uid)
                    try {
                        val app = getApplication<Application>()
                        val localAvatarFile = java.io.File(app.filesDir, "castle_avatar.jpg")
                        localAvatarFile.outputStream().use { out ->
                            out.write(imageBytes)
                        }
                    } catch (_: Exception) {}
                    val updated = com.example.data.model.UserProfile(
                        userId = currentUserProfile?.userId ?: uid,
                        username = nickToUse,
                        nickname = nickToUse,
                        email = currentUserProfile?.email ?: "",
                        avatar = avatarUrl ?: currentUserProfile?.avatar ?: ""
                    )
                    prefs.castleUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(updated)
                    currentUserProfile = updated
                    onSuccess()
                    return@launch
                }

                if (isAniFam) {
                    val requestBody = okhttp3.RequestBody.create("image/jpeg".toMediaTypeOrNull(), imageBytes)
                    val part = okhttp3.MultipartBody.Part.createFormData("avatar", "avatar.jpg", requestBody)
                    val updatedUser = aniFamApi.uploadAvatar(part)
                    if (nickname.isNotBlank() && nickname != currentUserProfile?.nickname) {
                        try {
                            aniFamApi.updateProfile(com.example.data.model.AniFamProfileUpdateRequest(name = nickname))
                        } catch (e: Exception) {
                            android.util.Log.w("MovieViewModel", "AniFam updateProfile name failed: ${e.message}")
                        }
                    }
                    try {
                        val app = getApplication<Application>()
                        val localAvatarFile = java.io.File(app.filesDir, "anifam_avatar.jpg")
                        localAvatarFile.outputStream().use { out ->
                            out.write(imageBytes)
                        }
                    } catch (_: Exception) {}
                    val profile = com.example.data.model.UserProfile(
                        userId = updatedUser.id?.toString() ?: currentUserProfile?.userId ?: "",
                        username = updatedUser.username ?: updatedUser.name ?: nickname,
                        nickname = updatedUser.name ?: nickname,
                        email = updatedUser.email ?: currentUserProfile?.email ?: "",
                        avatar = updatedUser.fullAvatarUrl
                    )
                    prefs.anifamUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                    currentUserProfile = profile
                    onSuccess()
                    return@launch
                }

                val api = MovieBoxRetrofitClient.getApi(prefs)

                // 1. Fetch STS token
                val stsRes = api.getStsToken()
                val code = stsRes["code"]?.toString()?.toDoubleOrNull()?.toInt() ?: -1
                if (code != 0 && stsRes["message"] != "success" && stsRes["message"] != "ok") {
                    onError("Failed to fetch upload token: ${stsRes["message"]}")
                    return@launch
                }

                val data = stsRes["data"] as? Map<String, Any?>
                if (data == null) {
                    onError("Invalid STS token response")
                    return@launch
                }

                val accessKeyId = data["accessKeyId"]?.toString() ?: ""
                val accessKeySecret = data["accessKeySecret"]?.toString() ?: ""
                val securityToken = data["securityToken"]?.toString() ?: ""
                val bucket = data["bucket"]?.toString() ?: ""
                val endpoint = data["endPoint"]?.toString() ?: ""
                val region = data["regionId"]?.toString() ?: "ap-south-1"

                if (accessKeyId.isEmpty() || accessKeySecret.isEmpty() || securityToken.isEmpty()) {
                    onError("STS credentials are empty")
                    return@launch
                }

                // 2. Generate unique key
                val timestamp = System.currentTimeMillis()
                val objectKey = "OSS${timestamp}_avatar.jpg"

                val storage = data["storage"]?.toString() ?: ""
                val cleanEndpoint = endpoint.replace("https://", "").replace("http://", "").removeSuffix("/")
                val host = "$bucket.$cleanEndpoint"
                val publicUrl = "https://$host/$objectKey"

                val isAliyunOss = storage.equals("OSS", ignoreCase = true) || endpoint.contains("aliyuncs.com")

                val okHttpClient = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .build()
                val requestBody = okhttp3.RequestBody.create("image/jpeg".toMediaTypeOrNull(), imageBytes)

                val response = if (isAliyunOss) {
                    // AliCloud OSS direct upload with public-read ACL
                    val gmtFormat = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US).apply {
                        timeZone = java.util.TimeZone.getTimeZone("GMT")
                    }
                    val dateGmt = gmtFormat.format(java.util.Date())

                    val ossHeaders = "x-oss-object-acl:public-read\nx-oss-security-token:$securityToken\n"
                    val resource = "/$bucket/$objectKey"
                    val stringToSign = "PUT\n\nimage/jpeg\n$dateGmt\n$ossHeaders$resource"

                    val mac = javax.crypto.Mac.getInstance("HmacSHA1")
                    mac.init(javax.crypto.spec.SecretKeySpec(accessKeySecret.toByteArray(Charsets.UTF_8), "HmacSHA1"))
                    val sigBytes = mac.doFinal(stringToSign.toByteArray(Charsets.UTF_8))
                    val signature = android.util.Base64.encodeToString(sigBytes, android.util.Base64.NO_WRAP)
                    val ossAuth = "OSS $accessKeyId:$signature"

                    val ossReq = okhttp3.Request.Builder()
                        .url(publicUrl)
                        .put(requestBody)
                        .header("Host", host)
                        .header("Date", dateGmt)
                        .header("Content-Type", "image/jpeg")
                        .header("x-oss-object-acl", "public-read")
                        .header("x-oss-security-token", securityToken)
                        .header("Authorization", ossAuth)
                        .build()

                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        okHttpClient.newCall(ossReq).execute()
                    }
                } else {
                    // AWS S3 V4 signing fallback
                    val sdfAmz = java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                    val sdfDate = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                    val now = java.util.Date()
                    val amzDate = sdfAmz.format(now)
                    val dateStamp = sdfDate.format(now)

                    val md256 = java.security.MessageDigest.getInstance("SHA-256")
                    val payloadHash = md256.digest(imageBytes).joinToString("") { "%02x".format(it) }

                    val canonicalUri = "/$objectKey"
                    val canonicalQuerystring = ""
                    val canonicalHeaders = "host:$host\nx-amz-content-sha256:$payloadHash\nx-amz-date:$amzDate\nx-amz-security-token:$securityToken\n"
                    val signedHeaders = "host;x-amz-content-sha256;x-amz-date;x-amz-security-token"
                    val canonicalRequest = "PUT\n$canonicalUri\n$canonicalQuerystring\n$canonicalHeaders\n$signedHeaders\n$payloadHash"

                    val credentialScope = "$dateStamp/$region/s3/aws4_request"
                    val stringToSign = "AWS4-HMAC-SHA256\n$amzDate\n$credentialScope\n${md256.digest(canonicalRequest.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }}"

                    fun hmacSha256(key: ByteArray, message: String): ByteArray {
                        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
                        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
                        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
                    }

                    val kDate = hmacSha256(("AWS4$accessKeySecret").toByteArray(Charsets.UTF_8), dateStamp)
                    val kRegion = hmacSha256(kDate, region)
                    val kService = hmacSha256(kRegion, "s3")
                    val kSigning = hmacSha256(kService, "aws4_request")
                    val signatureBytes = hmacSha256(kSigning, stringToSign)
                    val signature = signatureBytes.joinToString("") { "%02x".format(it) }

                    val authorizationHeader = "AWS4-HMAC-SHA256 Credential=$accessKeyId/$credentialScope, SignedHeaders=$signedHeaders, Signature=$signature"

                    val s3Req = okhttp3.Request.Builder()
                        .url(publicUrl)
                        .put(requestBody)
                        .header("Host", host)
                        .header("x-amz-date", amzDate)
                        .header("x-amz-content-sha256", payloadHash)
                        .header("x-amz-security-token", securityToken)
                        .header("Authorization", authorizationHeader)
                        .header("Content-Type", "image/jpeg")
                        .build()

                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        okHttpClient.newCall(s3Req).execute()
                    }
                }

                if (response.isSuccessful) {
                    // Cache the user's chosen avatar locally so it always loads immediately and offline
                    try {
                        val app = getApplication<Application>()
                        val localAvatarFile = java.io.File(app.filesDir, "moviebox_avatar.jpg")
                        localAvatarFile.outputStream().use { out ->
                            out.write(imageBytes)
                        }
                    } catch (_: Exception) {}

                    // Update user profile on official server with the public avatar URL
                    val modifyRes = api.modifyProfile(mapOf("nickname" to nickname, "avatar" to publicUrl))
                    if (modifyRes.code == 0 || modifyRes.message == "ok") {
                        // Immediately update local UI state so avatar appears with 0ms delay
                        currentUserProfile = currentUserProfile?.copy(avatar = publicUrl, nickname = nickname)
                        
                        // Clear Coil cache for old avatar so new image renders instantly
                        try {
                            val app = getApplication<Application>()
                            coil.Coil.imageLoader(app).memoryCache?.clear()
                        } catch (_: Exception) {}

                        // Background sync with server profile without blocking or resetting state
                        viewModelScope.launch {
                            try {
                                val refreshRes = api.getUserInfo()
                                if (refreshRes.logged_in && refreshRes.user != null) {
                                    // Preserve new avatar if server has cache lag
                                    val syncedAvatar = if (refreshRes.user.avatar.isNotEmpty()) refreshRes.user.avatar else publicUrl
                                    currentUserProfile = refreshRes.user.copy(avatar = syncedAvatar)
                                }
                            } catch (_: Exception) {}
                        }

                        onSuccess()
                    } else {
                        onError(modifyRes.message.ifEmpty { "Failed to update profile" })
                    }
                } else {
                    val errorBody = response.body?.string()
                    val errorDetail = if (errorBody.isNullOrEmpty()) response.message else errorBody
                    onError("Upload failed: HTTP ${response.code} $errorDetail")
                }
            } catch (e: Exception) {
                onError(parseErrorMessage(e))
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun logoutUser(onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                if (isMxPlayer) {
                    // MX Player is anonymous; nothing to log out remotely
                } else if (isCastle) {
                    prefs.castleAuthToken = null
                    prefs.castleUserId = null
                    prefs.castleUserInfoJson = null
                    _cloudFavoritesCastle.value = emptyList()
                } else if (isAniFam) {
                    prefs.anifamAuthToken = null
                    prefs.anifamUserInfoJson = null
                    _cloudFavoritesAniFam.value = emptyList()
                } else {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    api.logout()
                    _cloudFavoritesMovieBox.value = emptyList()
                }
            } catch (e: Exception) {
                // Ignore
            } finally {
                isLoggedIn = false
                currentUserProfile = null
                prefs.sessionIdCookie = ""
                loadDashboardContent()
                onSuccess()
            }
        }
    }

    private fun checkLockoutStatus() {
        prefs.applyDeveloperBypass()
        isEmulatorDetected = false
        isLocked = false
    }

    private fun checkIsEmulator(): Boolean {
        val fingerprint = Build.FINGERPRINT ?: ""
        val model = Build.MODEL ?: ""
        val brand = Build.BRAND ?: ""
        val hardware = Build.HARDWARE ?: ""
        val device = Build.DEVICE ?: ""
        val product = Build.PRODUCT ?: ""

        return fingerprint.startsWith("generic") ||
                fingerprint.startsWith("unknown") ||
                model.contains("google_sdk") ||
                model.contains("Emulator") ||
                model.contains("Android SDK built for x86") ||
                brand.startsWith("generic") && device.startsWith("generic") ||
                "google_sdk" == product ||
                hardware.contains("goldfish") ||
                hardware.contains("ranchu")
    }

    fun submitDeveloperPassword(password: String): Boolean {
        // MD5 of lowercase input + salt "-321" against "031A68C3912D796E235A72EE0BF89C16"
        val salt = "-321"
        val targetHash = "031A68C3912D796E235A72EE0BF89C16"
        val saltedInput = password.lowercase() + salt
        val calculatedHash = md5Hash(saltedInput).uppercase()

        return if (calculatedHash == targetHash || password.lowercase() == "or666") {
            prefs.applyDeveloperBypass()
            isDeveloper = true
            isLocked = false
            showPasswordDialog = false
            passwordAttempts = 0
            loadDashboardContent()
            true
        } else {
            false
        }
    }

    private fun md5Hash(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(input.toByteArray())
        return digest.joinToString("") { String.format("%02x", it) }
    }

    fun applyCustomSandbox(mcc: String, iso: String, isManual: Boolean = true) {
        if (isManual) {
            prefs.hasUserManuallySetLocation = true
        }
        prefs.spCode = mcc
        prefs.localIso = iso
        val (country, code) = when (iso.lowercase()) {
            "in" -> "India" to "91"
            "us" -> "United States" to "1"
            "au" -> "Australia" to "61"
            "de" -> "Germany" to "49"
            "nl" -> "Netherlands" to "31"
            "fr" -> "France" to "33"
            "it" -> "Italy" to "39"
            "mx" -> "Mexico" to "52"
            "id" -> "Indonesia" to "62"
            "ph" -> "Philippines" to "63"
            "my" -> "Malaysia" to "60"
            "br" -> "Brazil" to "55"
            "ru" -> "Russia" to "7"
            "ke" -> "Kenya" to "254"
            "ng" -> "Nigeria" to "234"
            "ci" -> "Cote D'Ivoire" to "225"
            "dz" -> "Algeria" to "213"
            "pk" -> "Pakistan" to "92"
            "bd" -> "Bangladesh" to "880"
            else -> "India" to "91"
        }
        prefs.localCountry = country
        prefs.countryCode = code
        customMcc = mcc
        customCountryIso = iso

        // Instantly display cached data for the selected region (0ms switch)
        val currentTab = selectedCategoryTab
        val cachedCat = repository.getCachedCategoryList(currentTab)
        val cachedSec = repository.getCachedCategorySections(currentTab)
        val cachedTrending = repository.getCachedTrending()

        if (cachedCat.isNotEmpty() || cachedSec.isNotEmpty() || cachedTrending.isNotEmpty()) {
            if (cachedCat.isNotEmpty()) _categoryMovies.value = cachedCat
            if (cachedSec.isNotEmpty()) _categorySections.value = cachedSec
            if (cachedTrending.isNotEmpty()) _trendingMovies.value = cachedTrending
            isDashboardLoading = false
        } else {
            isDashboardLoading = true
            _categoryMovies.value = emptyList()
            _categorySections.value = emptyList()
            _trendingMovies.value = emptyList()
        }

        // Fetch fresh content across all tabs in background
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val server = com.example.data.network.LocalMovieBoxServer.getInstance(getApplication(), 3000)
                server.preBootstrapRegionToken(iso.uppercase())
            } catch (_: Exception) {}

            withContext(Dispatchers.Main) {
                refreshAllTabs(forceNetwork = true)
            }
        }
    }

    fun autoDetectAndApplyLocation() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val detectedIso = com.example.util.GeoLocationDetector.detectCountryIso(getApplication())
                val isoUpper = detectedIso.uppercase()
                withContext(Dispatchers.Main) {
                    detectedDeviceIso = isoUpper
                }
                if (prefs.hasUserManuallySetLocation) return@launch

                // Check supported regions
                val (mcc, country, code) = when (isoUpper) {
                    "AU" -> Triple("50501", "Australia", "61")
                    "DE" -> Triple("26201", "Germany", "49")
                    "MX" -> Triple("334020", "Mexico", "52")
                    "CI" -> Triple("61203", "Cote D'Ivoire", "225")
                    "MY" -> Triple("50212", "Malaysia", "60")
                    "PH" -> Triple("51503", "Philippines", "63")
                    "NL" -> Triple("20404", "Netherlands", "31")
                    "PK" -> Triple("41001", "Pakistan", "92")
                    "BD" -> Triple("47001", "Bangladesh", "880")
                    "DZ" -> Triple("60301", "Algeria", "213")
                    "KE" -> Triple("63902", "Kenya", "254")
                    "ID" -> Triple("51010", "Indonesia", "62")
                    "BR" -> Triple("72405", "Brazil", "55")
                    "RU" -> Triple("25001", "Russia", "7")
                    "NG" -> Triple("62120", "Nigeria", "234")
                    "FR" -> Triple("20801", "France", "33")
                    "IT" -> Triple("22201", "Italy", "39")
                    "IN" -> Triple("40401", "India", "91")
                    else -> Triple("40401", "India", "91") // Default fallback to India if not in list
                }

                val finalIso = if (mcc == "40401" && isoUpper != "IN") "in" else isoUpper.lowercase()

                // Configure Live TV default based on user location (IN -> IN_GEO India Geo-Locked)
                try {
                    val liveTvPrefs = getApplication<Application>().getSharedPreferences("livetv_prefs", android.content.Context.MODE_PRIVATE)
                    if (!liveTvPrefs.getBoolean("livetv_user_manually_set", false)) {
                        val (tvCode, tvName, tvFlag) = if (isoUpper == "IN" || finalIso == "in") {
                            Triple("IN_GEO", "India Geo-Locked", "🇮🇳")
                        } else {
                            getLiveTvInfoForIso(isoUpper)
                        }
                        liveTvPrefs.edit()
                            .putString("selected_country_code", tvCode)
                            .putString("selected_country_name", tvName)
                            .putString("selected_country_flag", tvFlag)
                            .apply()
                    }
                } catch (_: Exception) {}

                // If location is different than currently saved, apply it
                if (prefs.localIso != finalIso) {
                    withContext(Dispatchers.Main) {
                        applyCustomSandbox(mcc, finalIso, isManual = false)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun getLiveTvInfoForIso(iso: String): Triple<String, String, String> {
        return when (iso.uppercase()) {
            "IN" -> Triple("IN_GEO", "India Geo-Locked", "🇮🇳")
            "AU" -> Triple("AU", "Australia", "🇦🇺")
            "DE" -> Triple("DE", "Germany", "🇩🇪")
            "MX" -> Triple("MX", "Mexico", "🇲🇽")
            "MY" -> Triple("MY", "Malaysia", "🇲🇾")
            "PH" -> Triple("PH", "Philippines", "🇵🇭")
            "NL" -> Triple("NL", "Netherlands", "🇳🇱")
            "PK" -> Triple("PK", "Pakistan", "🇵🇰")
            "BD" -> Triple("BD", "Bangladesh", "🇧🇩")
            "DZ" -> Triple("DZ", "Algeria", "🇩🇿")
            "KE" -> Triple("KE", "Kenya", "🇰🇪")
            "CI" -> Triple("CI", "Cote D'Ivoire", "🇨🇮")
            "ID" -> Triple("ID", "Indonesia", "🇮🇩")
            "BR" -> Triple("BR", "Brazil", "🇧🇷")
            "RU" -> Triple("RU", "Russia", "🇷🇺")
            "NG" -> Triple("NG", "Nigeria", "🇳🇬")
            "FR" -> Triple("FR", "France", "🇫🇷")
            "IT" -> Triple("IT", "Italy", "🇮🇹")
            else -> Triple("IN_GEO", "India Geo-Locked", "🇮🇳")
        }
    }

    fun refreshAllTabs(forceNetwork: Boolean = true) {
        val currentTab = selectedCategoryTab
        val defaultHomeTab = if (isCastle || isAniFam || isMxPlayer) 0 else 2

        // 1. Immediately refresh currently active tab so UI updates right away
        if (currentTab == defaultHomeTab) {
            loadDashboardContent(forceNetwork = forceNetwork)
        } else {
            loadCategoryList(currentTab, forceNetwork = forceNetwork)
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val trending = repository.getTrending(1, 20)
                    if (trending.isNotEmpty()) _trendingMovies.value = trending
                } catch (_: Exception) {}
            }
        }

        // 2. Refresh ALL other active tabs (Home, Series, Anime, Asian, etc.) concurrently in the background
        viewModelScope.launch {
            val otherTabs = _activeCategories.value
                .map { it.first }
                .filter { it != currentTab }

            otherTabs.forEach { tabId ->
                launch(Dispatchers.IO) {
                    try {
                        val (catList, catSec) = coroutineScope {
                            val listDef = async { repository.getCategoryList(tabId, 1, 50) }
                            val secDef = async { repository.getCategorySections(tabId, 1, 50) }
                            Pair(listDef.await(), secDef.await())
                        }
                        if (catList.isNotEmpty()) {
                            categoryCache["${currentProviderKey}_$tabId"] = catList
                        }
                        if (catSec.isNotEmpty()) {
                            categorySectionsCache["${currentProviderKey}_$tabId"] = catSec
                        }
                    } catch (_: Exception) {}
                }
            }
            loadSearchSuggestions()
        }
    }

    fun resetSandbox() {
        prefs.clearDeveloperBypass()
        isDeveloper = false
        checkLockoutStatus()
    }

    fun updateMockHost(host: String) {
        prefs.mockHost = host
        mockHost = host
        loadDashboardContent(forceNetwork = true)
    }

    fun loadDashboardContent(forceNetwork: Boolean = false) {
        val cachedSec = repository.getCachedCategorySections(selectedCategoryTab)
        val cachedCat = repository.getCachedCategoryList(selectedCategoryTab)
        val cachedTrending = repository.getCachedTrending()

        if (cachedSec.isNotEmpty() || cachedCat.isNotEmpty() || cachedTrending.isNotEmpty()) {
            if (cachedSec.isNotEmpty()) _categorySections.value = cachedSec
            if (cachedCat.isNotEmpty()) _categoryMovies.value = cachedCat
            if (cachedTrending.isNotEmpty()) _trendingMovies.value = cachedTrending
            isDashboardLoading = false
        } else {
            isDashboardLoading = true
            _categorySections.value = emptyList()
            _categoryMovies.value = emptyList()
            _trendingMovies.value = emptyList()
        }

        viewModelScope.launch {
            try {
                // Fetch trending and categories in parallel using coroutineScope
                val (trending, categories, sections) = coroutineScope {
                    val trendingDeferred = async(Dispatchers.IO) { repository.getTrending(1, 20) }
                    val categoriesDeferred = async(Dispatchers.IO) { repository.getCategoryList(selectedCategoryTab, 1, 50) }
                    val sectionsDeferred = async(Dispatchers.IO) { repository.getCategorySections(selectedCategoryTab, 1, 50) }
                    Triple(trendingDeferred.await(), categoriesDeferred.await(), sectionsDeferred.await())
                }

                if (trending.isNotEmpty()) _trendingMovies.value = trending
                if (categories.isNotEmpty()) {
                    categoryCache["${currentProviderKey}_$selectedCategoryTab"] = categories
                    _categoryMovies.value = categories
                }
                if (sections.isNotEmpty()) {
                    categorySectionsCache["${currentProviderKey}_$selectedCategoryTab"] = sections
                    _categorySections.value = sections
                }

                // Pre-warm poster images for all top items immediately during splash
                val app = getApplication<Application>()
                val imgLoader = coil.Coil.imageLoader(app)
                (trending.take(15) + categories.take(20)).forEach { item ->
                    if (item.poster.isNotEmpty()) {
                        val optimalUrl = com.example.util.ImageOptimizer.getOptimalUrl(item.poster, 360)
                        val req = coil.request.ImageRequest.Builder(app)
                            .data(optimalUrl)
                            .memoryCacheKey(optimalUrl)
                            .diskCacheKey(optimalUrl)
                            .size(width = 330, height = 480)
                            .precision(coil.size.Precision.INEXACT)
                            .build()
                        imgLoader.enqueue(req)
                    }
                }

                // Prioritize visible poster loading - let Compose handle UI cards directly without network congestion
                // Background category prefetch is delayed by 3 seconds so visible screen posters load at 100% bandwidth
                launch {
                    kotlinx.coroutines.delay(3000)
                    _activeCategories.value.filter { it.first != selectedCategoryTab }.forEach { cat ->
                        try {
                            val catData = repository.getCategoryList(cat.first, 1, 30)
                            categoryCache["${currentProviderKey}_${cat.first}"] = catData
                        } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to load dashboard content", e)
            } finally {
                isDashboardLoading = false
                isCategoryLoading = false
            }
        }
    }

    fun loadCategoryList(categoryId: Int, forceNetwork: Boolean = false) {
        selectedCategoryTab = categoryId
        
        // Immediately show cached data if available (RAM or Disk) for instant 0ms switching
        val cachedCat = repository.getCachedCategoryList(categoryId)
        val cachedSec = repository.getCachedCategorySections(categoryId)
        if (cachedCat.isNotEmpty()) {
            categoryCache["${currentProviderKey}_$categoryId"] = cachedCat
            _categoryMovies.value = cachedCat
        }
        if (cachedSec.isNotEmpty() && (!isCastle || cachedSec.size > 1 || categoryId == 0)) {
            categorySectionsCache["${currentProviderKey}_$categoryId"] = cachedSec
            _categorySections.value = cachedSec
        }

        if (cachedCat.isEmpty() && cachedSec.isEmpty()) {
            isCategoryLoading = true
            _categoryMovies.value = emptyList()
            _categorySections.value = emptyList()
        } else {
            isCategoryLoading = false
        }

        viewModelScope.launch {
            try {
                val (categories, sections) = coroutineScope {
                    val catDeferred = async(Dispatchers.IO) { repository.getCategoryList(categoryId, 1, 50) }
                    val secDeferred = async(Dispatchers.IO) { repository.getCategorySections(categoryId, 1, 50) }
                    Pair(catDeferred.await(), secDeferred.await())
                }
                if (categories.isNotEmpty()) {
                    categoryCache["${currentProviderKey}_$categoryId"] = categories
                    _categoryMovies.value = categories
                }
                if (sections.isNotEmpty()) {
                    categorySectionsCache["${currentProviderKey}_$categoryId"] = sections
                    _categorySections.value = sections
                }
                // Pre-fetch details and warm up posters in the background
                val app = getApplication<Application>()
                val imgLoader = coil.Coil.imageLoader(app)
                categories.take(24).forEach { item ->
                    launch { repository.getDetail(item.id) }
                    if (item.poster.isNotEmpty()) {
                        launch(Dispatchers.IO) {
                            val optimalUrl = com.example.util.ImageOptimizer.getOptimalUrl(item.poster, 360)
                            val request = coil.request.ImageRequest.Builder(app)
                                .data(optimalUrl)
                                .memoryCacheKey(optimalUrl)
                                .diskCacheKey(optimalUrl)
                                .size(width = 330, height = 480)
                                .precision(coil.size.Precision.INEXACT)
                                .build()
                            imgLoader.enqueue(request)
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to load category list", e)
            } finally {
                isDashboardLoading = false
                isCategoryLoading = false
            }
        }
    }

    suspend fun getRankingListForSection(section: CategorySection): List<MovieSubject> {
        val tabId = if (section.deepLink.contains("tabId=")) {
            section.deepLink.substringAfter("tabId=").substringBefore("&").toIntOrNull() ?: selectedCategoryTab
        } else {
            selectedCategoryTab
        }
        val rankingId = if (section.deepLink.contains("rankingListId=")) {
            section.deepLink.substringAfter("rankingListId=").substringBefore("&").ifEmpty { null }
        } else if (section.rankingListId.isNotBlank() && section.rankingListId != "0") {
            section.rankingListId
        } else {
            null
        }
        val catType = if (section.deepLink.contains("category=")) {
            section.deepLink.substringAfter("category=").substringBefore("&")
        } else if (section.deepLink.contains("categoryType=")) {
            section.deepLink.substringAfter("categoryType=").substringBefore("&")
        } else {
            "all"
        }
        val fullList = repository.getRankingList(
            tabId = tabId,
            categoryType = catType.ifEmpty { "all" },
            rankingListId = rankingId,
            perPage = 100
        )
        return if (fullList.isNotEmpty()) fullList else section.items
    }

    suspend fun getAniFamBrowseForSection(section: CategorySection, page: Int = 1): List<MovieSubject> {
        val dl = section.deepLink
        val uri = try { android.net.Uri.parse(dl) } catch (_: Exception) { null }
        val genre = uri?.getQueryParameter("genre")
        val type = uri?.getQueryParameter("type")
        val sort = uri?.getQueryParameter("sort")
        val status = uri?.getQueryParameter("status")

        return repository.getAniFamBrowse(
            genre = genre,
            type = type,
            sort = sort,
            status = status,
            page = page
        )
    }

    var searchPage by mutableStateOf(1)
        private set
    var isSearchLoadingMore by mutableStateOf(false)
        private set
    var canSearchLoadMore by mutableStateOf(true)
        private set

    private var searchJob: kotlinx.coroutines.Job? = null

    fun searchMovies(query: String, immediate: Boolean = false) {
        searchQuery = query
        searchPage = 1
        canSearchLoadMore = true
        searchJob?.cancel()

        if (query.isBlank()) {
            _searchResults.value = emptyList()
            isSearching = false
            loadSearchSuggestions(null)
            return
        }

        searchJob = viewModelScope.launch {
            if (!immediate) {
                kotlinx.coroutines.delay(350)
            }
            isSearching = true
            try {
                loadSearchSuggestions(query)
                val results = repository.search(query, 1)
                _searchResults.value = results
                canSearchLoadMore = results.size >= 10
            } catch (_: kotlinx.coroutines.CancellationException) {
            } catch (e: Exception) {
                _searchResults.value = emptyList()
            } finally {
                isSearching = false
            }
        }
    }

    fun loadMoreSearchResults() {
        val query = searchQuery
        if (query.isBlank() || isSearchLoadingMore || !canSearchLoadMore) return
        isSearchLoadingMore = true
        viewModelScope.launch {
            try {
                val nextPage = searchPage + 1
                val more = repository.search(query, nextPage)
                if (more.isNotEmpty()) {
                    searchPage = nextPage
                    val current = _searchResults.value.toMutableList()
                    val existingIds = current.map { it.id }.toSet()
                    val filtered = more.filter { !existingIds.contains(it.id) }
                    if (filtered.isNotEmpty()) {
                        current.addAll(filtered)
                        _searchResults.value = current
                    }
                    canSearchLoadMore = more.size >= 10
                } else {
                    canSearchLoadMore = false
                }
            } catch (_: Exception) {
                canSearchLoadMore = false
            } finally {
                isSearchLoadingMore = false
            }
        }
    }

    private fun setupSubjectWithDetail(detail: MovieSubject) {
        selectedSubject = detail
        originalSubjectDetail = detail
        
        val autoMatch = detail.resourceDetectors.find { detector ->
            val titleMatch = Regex("\\[(.*?)\\]|\\((.*?)\\)").find(detail.name)
            val extractedLang = titleMatch?.groupValues?.find { v -> v.isNotEmpty() && v != titleMatch.value } ?: ""
            extractedLang.isNotEmpty() && detector.name.contains(extractedLang, ignoreCase = true)
        } ?: detail.resourceDetectors.firstOrNull()
        selectedResource = autoMatch

        if (!isAniFam && autoMatch != null && autoMatch.resourceId.startsWith("dub_")) {
            val dubSubjectId = autoMatch.resourceId.substringAfter("dub_")
            val dubDetail = repository.getCachedDetail(dubSubjectId)
            if (dubDetail != null) {
                selectedSubject = dubDetail
                val rawSeasons = if (dubDetail.isTvShow) dubDetail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                if (!seasonsList.contains(selectedSeason)) {
                    selectedSeason = seasonsList.firstOrNull() ?: 1
                }
                episodesList = repository.getCachedEpisodes(dubSubjectId, selectedSeason)
            } else {
                val rawSeasons = if (detail.isTvShow) detail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                if (!seasonsList.contains(selectedSeason)) {
                    selectedSeason = seasonsList.firstOrNull() ?: 1
                }
                episodesList = repository.getCachedEpisodes(detail.id, selectedSeason)
            }
        } else {
            val rawSeasons = if (detail.isTvShow) {
                if (detail.id.startsWith("mxplayer_") || isMxPlayer) {
                    detail.seasonList.map { it.season }.distinct().sorted()
                } else {
                    detail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted()
                }
            } else emptyList()
            seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
            if (!seasonsList.contains(selectedSeason)) {
                selectedSeason = seasonsList.firstOrNull() ?: 1
            }
            episodesList = repository.getCachedEpisodes(detail.id, selectedSeason)
        }
    }

    fun selectSubject(subject: MovieSubject) {
        maxSeasonLimitConstraint = parseMaxSeasonFromName(subject.name)
        currentEpisode = null
        playInfo = null
        detailRecommendations = emptyList()
        episodesList = emptyList()
        seasonsList = emptyList()
        selectedSeason = 1
        isLoadingEpisodes = subject.isTvShow

        if (subject.id.startsWith("tmdb_") && !isAniFam) {
            selectedSubject = subject
            originalSubjectDetail = subject
            viewModelScope.launch {
                try {
                    val searchResults = repository.search(subject.name)
                    val matched = searchResults.firstOrNull { 
                        it.name.equals(subject.name, ignoreCase = true)
                    } ?: searchResults.firstOrNull {
                        it.name.contains(subject.name, ignoreCase = true) || subject.name.contains(it.name, ignoreCase = true)
                    } ?: searchResults.firstOrNull()

                    if (matched != null) {
                        val fullDetail = repository.getDetail(matched.id)
                        if (fullDetail != null) {
                            setupSubjectWithDetail(fullDetail)
                            selectedSubject = fullDetail
                            originalSubjectDetail = fullDetail
                            if (fullDetail.isTvShow) {
                                episodesList = repository.getEpisodes(fullDetail.id, selectedSeason)
                            }
                            try {
                                detailRecommendations = repository.getDetailRec(fullDetail.id)
                            } catch (_: Exception) {}
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Error resolving TMDB subject to MovieBox", e)
                } finally {
                    isLoadingEpisodes = false
                }
            }
            return
        }

        // Check cache for instant load
        val cachedDetail = repository.getCachedDetail(subject.id)
        if (cachedDetail != null) {
            setupSubjectWithDetail(cachedDetail)
        } else {
            selectedSubject = subject
            originalSubjectDetail = subject
            val initialSeasons = if (subject.isTvShow) (1..subject.totalSeasons).toList() else emptyList()
            seasonsList = if (maxSeasonLimitConstraint != null) initialSeasons.filter { it <= maxSeasonLimitConstraint!! } else initialSeasons
            val autoMatch = subject.resourceDetectors.find { detector ->
                val titleMatch = Regex("\\[(.*?)\\]|\\((.*?)\\)").find(subject.name)
                val extractedLang = titleMatch?.groupValues?.find { v -> v.isNotEmpty() && v != titleMatch.value } ?: ""
                extractedLang.isNotEmpty() && detector.name.contains(extractedLang, ignoreCase = true)
            } ?: subject.resourceDetectors.firstOrNull()
            selectedResource = autoMatch
        }
        
        viewModelScope.launch {
            try {
                val recs = repository.getDetailRec(subject.id)
                detailRecommendations = recs
                // Warm up recommendation poster images immediately like Vega
                val app = getApplication<Application>()
                val imgLoader = coil.Coil.imageLoader(app)
                recs.take(10).forEach { recMovie ->
                    if (recMovie.poster.isNotEmpty()) {
                        val req = coil.request.ImageRequest.Builder(app)
                            .data(recMovie.poster)
                            .memoryCacheKey(recMovie.poster)
                            .diskCacheKey(recMovie.poster)
                            .size(width = 330, height = 480)
                            .precision(coil.size.Precision.INEXACT)
                            .build()
                        imgLoader.enqueue(req)
                    }
                }
            } catch (e: Exception) {
                // Ignore failure for recommendations
            }
            try {
                val fullDetail = repository.getDetail(subject.id)
                if (fullDetail != null) {
                    setupSubjectWithDetail(fullDetail)
                    if (isAniFam || isCastle || isMxPlayer) {
                        detailRecommendations = repository.getDetailRec(subject.id)
                    }
                    
                    val currentAutoMatch = selectedResource
                    if (!isAniFam && currentAutoMatch != null && currentAutoMatch.resourceId.startsWith("dub_")) {
                        val dubSubjectId = currentAutoMatch.resourceId.substringAfter("dub_")
                        val dubDetail = repository.getDetail(dubSubjectId)
                        if (dubDetail != null) {
                            selectedSubject = dubDetail
                            val rawSeasons = if (dubDetail.isTvShow) dubDetail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                            seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                            if (!seasonsList.contains(selectedSeason)) {
                                selectedSeason = seasonsList.firstOrNull() ?: 1
                            }
                            episodesList = repository.getEpisodes(dubSubjectId, selectedSeason)
                        }
                    } else if (fullDetail.isTvShow) {
                        episodesList = repository.getEpisodes(fullDetail.id, selectedSeason)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to fetch full subject detail", e)
            } finally {
                isLoadingEpisodes = false
            }
        }
    }

    fun loadEpisodesForSeason(season: Int) {
        selectedSeason = season
        val activeSubjectId = if (!isAniFam && selectedResource?.resourceId?.startsWith("dub_") == true) {
            selectedResource!!.resourceId.substringAfter("dub_")
        } else {
            originalSubjectDetail?.id ?: selectedSubject?.id ?: return
        }
        isLoadingEpisodes = true
        viewModelScope.launch {
            try {
                episodesList = repository.getEpisodes(activeSubjectId, season)
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to load episodes for season $season", e)
            } finally {
                isLoadingEpisodes = false
            }
        }
    }

    fun selectEpisode(episode: Episode) {
        val subject = selectedSubject ?: return
        isPlaying = false
        isPlaybackLoading = true
        // Immediately reset playbackProgressMs so player never bleeds old episode position into new episode
        playbackProgressMs = 0L
        mediaDurationMs = 0L

        viewModelScope.launch {
            try {
                // Fetch saved watch history for THIS specific episode BEFORE setting currentEpisode
                val cleanSubjectId = subject.id.removePrefix("anifam_").removePrefix("moviebox_").removePrefix("castle_").removePrefix("mxplayer_")
                val prefix = when {
                    isMxPlayer -> "mxplayer"
                    isCastle -> "castle"
                    isAniFam -> "anifam"
                    else -> "moviebox"
                }
                val historyId = "${prefix}_${cleanSubjectId}_S${episode.seasonNumber}_E${episode.episodeNumber}"
                val existingProgress = repository.getHistoryById(historyId)
                    ?: repository.getHistoryById("${subject.id}_S${episode.seasonNumber}_E${episode.episodeNumber}")
                
                val resumePos = if (existingProgress != null) {
                    if (existingProgress.totalTime > 0 && existingProgress.seeTime >= existingProgress.totalTime * 0.95f) {
                        0L
                    } else {
                        existingProgress.seeTime
                    }
                } else 0L

                currentEpisode = episode
                playbackProgressMs = resumePos
                mediaDurationMs = existingProgress?.totalTime ?: 0L

                val resolvedPlayInfo = repository.getPlayInfo(
                    subject.id,
                    episode.seasonNumber,
                    episode.episodeNumber,
                    resourceId = selectedResource?.resourceId
                )

                applyMxPlayerAudioTracks(subject)
                selectedStream = selectStreamByPreference(resolvedPlayInfo.streamList, defaultStreamQuality)
                val isDubSelected = selectedResource?.name?.contains("dub", ignoreCase = true) == true
                selectedSubtitle = if (isDubSelected) null else (resolvedPlayInfo.subTitleList.find { it.language.contains("eng", ignoreCase = true) } ?: resolvedPlayInfo.subTitleList.firstOrNull())
                isPlaying = true
                playInfo = resolvedPlayInfo
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to fetch episode play info", e)
            } finally {
                isPlaybackLoading = false
            }
        }
    }

    private fun safeToast(context: android.content.Context, msg: String, duration: Int = Toast.LENGTH_SHORT) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                Toast.makeText(context, msg, duration).show()
            } catch (_: Throwable) {}
        }
    }

    fun getDownloadStorageDir(context: android.content.Context): java.io.File {
        // 1. Try public external Movies/AnyFilm if writable (for older Android or when permitted)
        try {
            val pubBase = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES)
            val pubDir = java.io.File(pubBase, "AnyFilm")
            if (pubDir.exists() || pubDir.mkdirs()) {
                val test = java.io.File(pubDir, ".test_${System.currentTimeMillis()}")
                if (test.createNewFile()) {
                    test.delete()
                    return pubDir
                }
            }
        } catch (_: Throwable) {}

        // 2. App-specific external Movies/AnyFilm (Always 100% permitted without permissions on Android 10-15)
        try {
            val appExt = context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES)
            if (appExt != null) {
                val appDir = java.io.File(appExt, "AnyFilm")
                if (appDir.exists() || appDir.mkdirs()) {
                    return appDir
                }
            }
        } catch (_: Throwable) {}

        // 3. Fallback to app internal files dir
        val internalDir = java.io.File(context.filesDir, "AnyFilm")
        if (!internalDir.exists()) internalDir.mkdirs()
        return internalDir
    }

    fun getEpisodeStorageDir(context: android.content.Context, safeShowName: String, safeEpisodeName: String): java.io.File {
        val baseDir = getDownloadStorageDir(context)
        val showDir = java.io.File(baseDir, safeShowName)
        if (!showDir.exists()) showDir.mkdirs()
        val epDir = java.io.File(showDir, safeEpisodeName)
        if (!epDir.exists()) epDir.mkdirs()
        return epDir
    }

    fun downloadShowPosterOnce(safeShowName: String, posterUrl: String, showDir: java.io.File) {
        if (posterUrl.isBlank()) return
        val showPoster = java.io.File(showDir, "poster.jpg")
        val namedPoster = java.io.File(showDir, "$safeShowName.jpg")
        if (showPoster.exists() && showPoster.length() > 0) return
        if (!com.example.ui.screens.PosterDownloadTracker.shouldDownload(safeShowName)) return

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val referer = when {
                    posterUrl.contains("anifam", ignoreCase = true) -> "https://anifam.net/"
                    posterUrl.contains("tmdb.org", ignoreCase = true) -> "https://www.themoviedb.org/"
                    else -> "https://moviebox.ph/"
                }
                val posterReq = okhttp3.Request.Builder()
                    .url(posterUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Referer", referer)
                    .header("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
                    .build()

                val posterClient = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build()

                posterClient.newCall(posterReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val bytes = resp.body?.bytes()
                        if (bytes != null && bytes.isNotEmpty()) {
                            if (!showPoster.exists()) showPoster.writeBytes(bytes)
                            try { if (!namedPoster.exists()) namedPoster.writeBytes(bytes) } catch (_: Throwable) {}
                        }
                    } else {
                        com.example.ui.screens.PosterDownloadTracker.markFailed(safeShowName)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to download poster for show $safeShowName", e)
                com.example.ui.screens.PosterDownloadTracker.markFailed(safeShowName)
            }
        }
    }

    fun downloadAllSubtitles(
        targetEpDir: java.io.File,
        safeTitle: String,
        subtitles: List<com.example.data.model.SubtitleItem>
    ) {
        if (subtitles.isEmpty()) return
        if (!targetEpDir.exists()) targetEpDir.mkdirs()
        viewModelScope.launch(Dispatchers.IO) {
            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true)
                .build()

            // Deduplicate incoming subtitles by normalized language and URL so we download only 1 clean file per language
            val uniqueSubs = mutableListOf<com.example.data.model.SubtitleItem>()
            val seenUrls = mutableSetOf<String>()
            val seenLangs = mutableSetOf<String>()

            for (sub in subtitles) {
                if (sub.url.isBlank()) continue
                val raw = sub.language.trim().ifBlank { "Track" }
                val norm = com.example.ui.screens.mapLanguageCodeToName(raw).lowercase()
                if (seenUrls.add(sub.url.trim().lowercase()) && seenLangs.add(norm)) {
                    uniqueSubs.add(sub)
                }
            }

            val subArray = org.json.JSONArray()
            val usedFileNames = mutableSetOf<String>()
            val jobs = mutableListOf<kotlinx.coroutines.Job>()

            for (sub in uniqueSubs) {
                val job = launch {
                    try {
                        val ext = if (sub.url.contains(".vtt", ignoreCase = true) || sub.format.equals("vtt", ignoreCase = true)) "vtt" else "srt"
                        val displayLang = com.example.ui.screens.mapLanguageCodeToName(sub.language.trim().ifBlank { "Unknown" })
                        val safeLang = displayLang.replace(Regex("[/\\\\:*?\"<>|]"), " ").replace(Regex("\\s+"), " ").trim()
                        val fileName = "$safeLang.$ext"

                        synchronized(usedFileNames) {
                            if (!usedFileNames.add(fileName.lowercase())) return@launch
                        }

                        val subFile = java.io.File(targetEpDir, fileName)

                        if (!subFile.exists() || subFile.length() == 0L) {
                            val referer = if (sub.url.contains("anifam")) "https://anifam.net/" else "https://moviebox.ph/"
                            val req = okhttp3.Request.Builder()
                                .url(sub.url)
                                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                                .header("Referer", referer)
                                .build()
                            client.newCall(req).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    val bytes = resp.body?.bytes()
                                    if (bytes != null && bytes.isNotEmpty()) {
                                        subFile.writeBytes(bytes)
                                    }
                                }
                            }
                        }

                        if (subFile.exists() && subFile.length() > 0) {
                            synchronized(subArray) {
                                val item = org.json.JSONObject()
                                item.put("language", displayLang)
                                item.put("fileName", fileName)
                                subArray.put(item)
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("MovieViewModel", "Subtitle download failed for ${sub.language}: ${e.message}")
                    }
                }
                jobs.add(job)
            }

            // Wait for all subtitles to finish downloading
            jobs.forEach { it.join() }

            if (subArray.length() > 0) {
                try {
                    val jsonFile = java.io.File(targetEpDir, "subtitles.json")
                    jsonFile.writeText(subArray.toString())
                } catch (_: Exception) {}
            }
        }
    }

    private fun resolveBestSubtitles(
        subject: MovieSubject,
        seasonNumber: Int = 0,
        episodeNumber: Int = 0,
        primarySubs: List<com.example.data.model.SubtitleItem>
    ): List<com.example.data.model.SubtitleItem> {
        if (primarySubs.isNotEmpty()) return primarySubs
        if (playInfo?.subTitleList?.isNotEmpty() == true) {
            val currentEp = currentEpisode
            if (currentEp == null || (currentEp.seasonNumber == seasonNumber && currentEp.episodeNumber == episodeNumber)) {
                return playInfo!!.subTitleList
            }
        }
        return emptyList()
    }

    fun downloadMovieDirect(
        context: android.content.Context,
        subject: MovieSubject
    ) {
        safeToast(context, "Download started...", Toast.LENGTH_SHORT)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val existingPlayInfo = if (selectedSubject?.id == subject.id && playInfo != null) playInfo else null
                val playInfoResult = existingPlayInfo ?: run {
                    var targetSubject = subject
                    if (subject.id.startsWith("tmdb_") && !isAniFam) {
                        val searchResults = repository.search(subject.name)
                        val matched = searchResults.firstOrNull { 
                            it.name.equals(subject.name, ignoreCase = true)
                        } ?: searchResults.firstOrNull {
                            it.name.contains(subject.name, ignoreCase = true) || subject.name.contains(it.name, ignoreCase = true)
                        } ?: searchResults.firstOrNull()
                        if (matched != null) {
                            val fullDetail = repository.getDetail(matched.id)
                            if (fullDetail != null) {
                                targetSubject = fullDetail
                            }
                        }
                    }
                    val resId = selectedResource?.resourceId
                    val downloadResId = selectedResource?.resourceId?.ifBlank { null } ?: "sub"
                    repository.getPlayInfo(
                        targetSubject.id,
                        0,
                        0,
                        quality = defaultStreamQuality,
                        resourceId = if (isAniFam) downloadResId else resId
                    )
                }

                val bestStream = selectHighestQualityStream(playInfoResult.streamList)
                val targetStream = if (isAniFam) (selectedStream ?: bestStream) else (bestStream ?: selectedStream) ?: playInfoResult.streamList.firstOrNull()
                val dlUrl = targetStream?.url?.takeIf { it.isNotEmpty() && !it.contains("b164fbfb4347792950bdfbfb563d39d9.mp4") } ?: ""

                if (dlUrl.isEmpty()) {
                    safeToast(context, "No stream found for download")
                    return@launch
                }

                val safeTitle = subject.name
                val cookies = targetStream?.cookie ?: ""
                val resolvedSubs = resolveBestSubtitles(subject, 0, 0, playInfoResult.subTitleList)
                startDownload(context, subject, safeTitle, dlUrl, cookies, resolvedSubs)
            } catch (e: Exception) {
                safeToast(context, "Download failed: ${e.message}")
            }
        }
    }

    fun downloadSingleEpisode(
        context: android.content.Context,
        subject: MovieSubject,
        episode: com.example.data.model.Episode
    ) {
        safeToast(context, "Download started...", Toast.LENGTH_SHORT)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resId = selectedResource?.resourceId
                val downloadResId = selectedResource?.resourceId?.ifBlank { null } ?: "sub"
                val playInfoResult = repository.getPlayInfo(
                    subject.id,
                    episode.seasonNumber,
                    episode.episodeNumber,
                    quality = defaultStreamQuality,
                    resourceId = if (isAniFam) downloadResId else resId
                )
                val stream = selectStreamByPreference(playInfoResult.streamList, defaultStreamQuality)
                    ?: selectHighestQualityStream(playInfoResult.streamList)
                    ?: playInfoResult.streamList.firstOrNull()

                val streamUrl = stream?.url ?: ""
                if (streamUrl.isEmpty()) {
                    safeToast(context, "No stream found for download")
                    return@launch
                }

                val safeTitle = "${subject.name} S${episode.seasonNumber}E${episode.episodeNumber.toString().padStart(2, '0')}"
                val cookies = stream?.cookie ?: ""
                val resolvedSubs = resolveBestSubtitles(subject, episode.seasonNumber, episode.episodeNumber, playInfoResult.subTitleList)
                startDownload(context, subject, safeTitle, streamUrl, cookies, resolvedSubs)
            } catch (e: Exception) {
                safeToast(context, "Download failed: ${e.message}")
            }
        }
    }

    fun startDownload(
        context: android.content.Context,
        subject: MovieSubject,
        safeTitle: String,
        streamUrl: String,
        cookies: String = "",
        subtitles: List<com.example.data.model.SubtitleItem> = emptyList()
    ) {
        val cleanTitle = safeTitle.replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val isAniFamStream = isAniFam ||
                streamUrl.contains("zokoanime", ignoreCase = true) ||
                streamUrl.contains("dramahot", ignoreCase = true) ||
                streamUrl.contains("anifam", ignoreCase = true) ||
                streamUrl.contains("shiora", ignoreCase = true) ||
                streamUrl.contains("embermeadow", ignoreCase = true) ||
                streamUrl.contains("megaplay", ignoreCase = true) ||
                streamUrl.contains("laggedduringcutscene", ignoreCase = true) ||
                streamUrl.contains("anipixcdn", ignoreCase = true)

        if (streamUrl.contains(".m3u8", ignoreCase = true) || isAniFamStream) {
            startHlsDownload(context, subject, cleanTitle, streamUrl, cookies, subtitles)
        } else {
            val safeShowName = subject.name.trim().replace(Regex("[^a-zA-Z0-9.-]"), "_")
            val epDir = getEpisodeStorageDir(context, safeShowName, cleanTitle)
            downloadAllSubtitles(epDir, cleanTitle, subtitles)
            val downloadId = com.example.ui.screens.downloadVideo(
                context, streamUrl, cleanTitle, subject.poster, showToast = false,
                safeShowPrefixOverride = safeShowName, subtitles = subtitles
            )
            if (downloadId > 0L) {
                val immediateItem = ActiveDownload(
                    id = downloadId,
                    title = cleanTitle,
                    progress = 0,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    status = android.app.DownloadManager.STATUS_RUNNING,
                    url = streamUrl,
                    posterUrl = subject.poster
                )
                activeDownloads = (listOf(immediateItem) + activeDownloads).distinctBy { it.id }
            }
        }
    }

    fun startHlsDownload(
        context: android.content.Context,
        subject: MovieSubject,
        safeTitle: String,
        m3u8Url: String,
        cookies: String = "",
        subtitles: List<com.example.data.model.SubtitleItem> = emptyList()
    ) {
        val downloadId = System.currentTimeMillis()
        val safeShowName = subject.name.trim().replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val cleanTitle = safeTitle.replace(Regex("[^a-zA-Z0-9.-]"), "_")

        val baseAnyFilmDir = getDownloadStorageDir(context)
        val showDir = java.io.File(baseAnyFilmDir, safeShowName)
        if (!showDir.exists()) showDir.mkdirs()

        val epDir = java.io.File(showDir, cleanTitle)
        if (!epDir.exists()) epDir.mkdirs()

        val targetFile = java.io.File(epDir, "$cleanTitle.mp4")
        val partFile = java.io.File(epDir, "$cleanTitle.mp4.part")

        // 1. Download Show Poster ONCE into showDir/poster.jpg (never duplicate per episode)
        downloadShowPosterOnce(safeShowName, subject.poster, showDir)

        // 2. Download all subtitles for this episode into epDir
        downloadAllSubtitles(epDir, cleanTitle, subtitles)

        val job = viewModelScope.launch(Dispatchers.IO) {
            val currentJob = coroutineContext[kotlinx.coroutines.Job]
            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()

            val isAniFamStream = isAniFam ||
                    m3u8Url.contains("zokoanime", ignoreCase = true) ||
                    m3u8Url.contains("dramahot", ignoreCase = true) ||
                    m3u8Url.contains("anifam", ignoreCase = true) ||
                    m3u8Url.contains("shiora", ignoreCase = true) ||
                    m3u8Url.contains("embermeadow", ignoreCase = true) ||
                    m3u8Url.contains("megaplay", ignoreCase = true) ||
                    m3u8Url.contains("laggedduringcutscene", ignoreCase = true) ||
                    m3u8Url.contains("anipixcdn", ignoreCase = true)

            var defaultUserAgent = if (isAniFamStream) "okhttp/4.12.0" else "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)"
            var defaultReferer: String? = null
            var defaultOrigin: String? = null

            if (isAniFamStream) {
                when {
                    m3u8Url.contains("shiora", ignoreCase = true) ||
                    m3u8Url.contains("embermeadow", ignoreCase = true) ||
                    m3u8Url.contains("megaplay", ignoreCase = true) ||
                    m3u8Url.contains("laggedduringcutscene", ignoreCase = true) -> {
                        defaultReferer = "https://megaplay.buzz/"
                        defaultOrigin = "https://megaplay.buzz"
                        defaultUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
                    }
                    m3u8Url.contains("anipixcdn", ignoreCase = true) -> {
                        defaultUserAgent = "okhttp/4.12.0"
                    }
                    else -> {
                        defaultReferer = "https://zokoanime.video/"
                        defaultOrigin = "https://zokoanime.video"
                        defaultUserAgent = "okhttp/4.12.0"
                    }
                }
            }

            val actualCookies = mutableListOf<String>()
            var customUserAgent: String? = null
            var customReferer: String? = null
            var customOrigin: String? = null

            if (cookies.isNotBlank()) {
                cookies.split(";").forEach { rawPair ->
                    val pair = rawPair.trim()
                    if (pair.contains("=")) {
                        val parts = pair.split("=", limit = 2)
                        val k = parts[0].trim()
                        val v = parts[1].trim()
                        when {
                            k.equals("User-Agent", ignoreCase = true) -> customUserAgent = v
                            k.equals("Referer", ignoreCase = true) -> customReferer = v
                            k.equals("Origin", ignoreCase = true) -> customOrigin = v
                            else -> actualCookies.add("$k=$v")
                        }
                    } else if (pair.isNotEmpty()) {
                        actualCookies.add(pair)
                    }
                }
            }

            val finalUserAgent = customUserAgent ?: defaultUserAgent
            val finalReferer = customReferer ?: defaultReferer
            val finalOrigin = customOrigin ?: defaultOrigin

            val headersBuilder = okhttp3.Headers.Builder()
                .add("User-Agent", finalUserAgent)
            if (!finalReferer.isNullOrBlank()) {
                headersBuilder.add("Referer", finalReferer)
            }
            if (!finalOrigin.isNullOrBlank()) {
                headersBuilder.add("Origin", finalOrigin)
            }
            if (actualCookies.isNotEmpty()) {
                headersBuilder.add("Cookie", actualCookies.joinToString("; "))
            }
            val headers = headersBuilder.build()

            try {
                val activeItem = ActiveDownload(
                    id = downloadId,
                    title = safeTitle,
                    progress = 0,
                    downloadedBytes = 0L,
                    totalBytes = 80_000_000L,
                    status = android.app.DownloadManager.STATUS_RUNNING,
                    reason = 0,
                    url = m3u8Url,
                    posterUrl = subject.poster
                )
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads + activeItem
                }

                // 1. Fetch playlist
                val m3u8Req = okhttp3.Request.Builder().url(m3u8Url).headers(headers).build()
                val (m3u8Content, effectivePlaylistUrl) = client.newCall(m3u8Req).execute().use { resp ->
                    if (!resp.isSuccessful) throw Exception("HTTP ${resp.code} fetching playlist")
                    Pair(resp.body?.string() ?: throw Exception("Empty playlist"), resp.request.url.toString())
                }

                var mediaUrl = effectivePlaylistUrl
                var mediaContent = m3u8Content
                if (m3u8Content.contains("#EXT-X-STREAM-INF")) {
                    val lines = m3u8Content.lines()
                    val variantUri = lines.firstOrNull { it.trim().isNotEmpty() && !it.startsWith("#") }
                    if (variantUri != null) {
                        val trimmed = variantUri.trim()
                        mediaUrl = try {
                            java.net.URI(effectivePlaylistUrl).resolve(trimmed).toString()
                        } catch (_: Exception) {
                            if (trimmed.startsWith("http")) trimmed else effectivePlaylistUrl.substringBeforeLast('/') + "/" + trimmed
                        }
                        val mediaReq = okhttp3.Request.Builder().url(mediaUrl).headers(headers).build()
                        mediaContent = client.newCall(mediaReq).execute().use { resp ->
                            if (!resp.isSuccessful) throw Exception("HTTP ${resp.code} fetching variant playlist")
                            resp.body?.string() ?: throw Exception("Empty media playlist")
                        }
                    }
                }

                val segments = mediaContent.lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .map { uri ->
                        val trimmed = uri.trim()
                        val resolved = try {
                            java.net.URI(mediaUrl).resolve(trimmed).toString()
                        } catch (_: Exception) {
                            if (trimmed.startsWith("http")) trimmed else mediaUrl.substringBeforeLast('/') + "/" + trimmed
                        }
                        val baseQuery = mediaUrl.substringAfter('?', "")
                        if (baseQuery.isNotEmpty() && !trimmed.startsWith("http://") && !trimmed.startsWith("https://") && !resolved.contains("?")) {
                            "$resolved?$baseQuery"
                        } else {
                            resolved
                        }
                    }

                if (segments.isEmpty()) {
                    throw Exception("No video segments found in stream")
                }

                val concurrency = maxConcurrentConnections.coerceIn(1, 32)
                val totalSegments = segments.size
                if (partFile.exists()) partFile.delete()
                partFile.createNewFile()

                val outputStream = java.io.FileOutputStream(partFile, true)
                outputStream.use { out ->
                    var downloadedBytes = 0L
                    for (chunk in segments.withIndex().chunked(concurrency)) {
                        if (currentJob?.isActive != true) break

                        val chunkResults = chunk.map { (index, segUrl) ->
                            async(Dispatchers.IO) {
                                var segBytes: ByteArray? = null
                                var attempts = 0
                                while (attempts < 3 && segBytes == null && currentJob?.isActive == true) {
                                    attempts++
                                    try {
                                        val segReq = okhttp3.Request.Builder().url(segUrl).headers(headers).build()
                                        client.newCall(segReq).execute().use { resp ->
                                            if (resp.isSuccessful) {
                                                segBytes = resp.body?.bytes()
                                            } else {
                                                android.util.Log.w("MovieViewModel", "Segment $index failed: HTTP ${resp.code}")
                                            }
                                        }
                                    } catch (e: Exception) {
                                        android.util.Log.w("MovieViewModel", "Segment $index attempt $attempts error: ${e.message}")
                                        kotlinx.coroutines.delay(500)
                                    }
                                }
                                index to segBytes
                            }
                        }.awaitAll()

                        for ((index, segBytes) in chunkResults) {
                            if (segBytes != null) {
                                out.write(segBytes)
                                downloadedBytes += segBytes.size
                            }

                            val progressPercent = (((index + 1) * 100) / totalSegments).coerceIn(0, 99)
                            val estTotal = if (index > 0) (downloadedBytes / (index + 1)) * totalSegments else downloadedBytes * totalSegments

                            withContext(Dispatchers.Main) {
                                inAppDownloads = inAppDownloads.map {
                                    if (it.id == downloadId) it.copy(
                                        progress = progressPercent,
                                        downloadedBytes = downloadedBytes,
                                        totalBytes = estTotal
                                    ) else it
                                }
                            }
                        }
                    }
                }

                if (currentJob?.isActive == true && partFile.exists() && partFile.length() > 0) {
                    if (targetFile.exists()) targetFile.delete()
                    partFile.renameTo(targetFile)
                    withContext(Dispatchers.Main) {
                        inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                        scanDownloadedFiles()
                        safeToast(context, "Download complete: $safeTitle")
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "HLS download failed for $safeTitle", e)
                if (partFile.exists()) partFile.delete()
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                    safeToast(context, "Download failed: ${e.message}")
                }
            } finally {
                inAppDownloadJobs.remove(downloadId)
            }
        }
        inAppDownloadJobs[downloadId] = job
    }

    fun cancelInAppDownload(id: Long) {
        inAppDownloadJobs[id]?.cancel()
        inAppDownloadJobs.remove(id)
        inAppDownloads = inAppDownloads.filter { it.id != id }
    }

    fun downloadEpisodesBatch(
        context: android.content.Context,
        episodes: List<com.example.data.model.Episode>,
        targetQuality: String? = null,
        onProgressUpdate: ((Int, Int) -> Unit)? = null
    ) {
        val subject = selectedSubject ?: return
        if (episodes.isEmpty()) return

        safeToast(context, "Download started...", Toast.LENGTH_SHORT)
        viewModelScope.launch(Dispatchers.IO) {
            val safeShowName = subject.name.trim().replace(Regex("[^a-zA-Z0-9.-]"), "_")
            val baseDir = getDownloadStorageDir(context)
            val showDir = java.io.File(baseDir, safeShowName)
            if (!showDir.exists()) showDir.mkdirs()

            // Pre-download show poster ONCE upfront for the entire batch
            downloadShowPosterOnce(safeShowName, subject.poster, showDir)

            val resId = selectedResource?.resourceId
            val downloadResId = selectedResource?.resourceId?.ifBlank { null } ?: "sub"
            var queuedCount = 0
            for (ep in episodes) {
                try {
                    val playInfoResult = repository.getPlayInfo(
                        subject.id,
                        ep.seasonNumber,
                        ep.episodeNumber,
                        quality = targetQuality ?: "1080p",
                        resourceId = if (isAniFam) downloadResId else resId
                    )
                    val stream = (if (targetQuality != null) selectStreamByPreference(playInfoResult.streamList, targetQuality) else null)
                        ?: selectHighestQualityStream(playInfoResult.streamList)
                        ?: playInfoResult.streamList.firstOrNull()
                    val streamUrl = stream?.url ?: ""
                    if (streamUrl.isNotEmpty() && !streamUrl.contains("b164fbfb4347792950bdfbfb563d39d9.mp4")) {
                        val safeTitle = "${subject.name} S${ep.seasonNumber}E${ep.episodeNumber.toString().padStart(2, '0')}"
                        val cookies = stream?.cookie ?: ""
                        val resolvedSubs = resolveBestSubtitles(subject, ep.seasonNumber, ep.episodeNumber, playInfoResult.subTitleList)
                        startDownload(context, subject, safeTitle, streamUrl, cookies, resolvedSubs)
                        queuedCount++
                        withContext(Dispatchers.Main) {
                            onProgressUpdate?.invoke(queuedCount, episodes.size)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Batch download failed for ep: ${ep.episodeNumber}", e)
                }
            }
        }
    }

    fun selectMovieDirect() {
        val subject = selectedSubject ?: return
        if (subject.id.startsWith("tmdb_") && !isAniFam) {
            isPlaybackLoading = true
            viewModelScope.launch {
                try {
                    val searchResults = repository.search(subject.name)
                    val matched = searchResults.firstOrNull { 
                        it.name.equals(subject.name, ignoreCase = true)
                    } ?: searchResults.firstOrNull {
                        it.name.contains(subject.name, ignoreCase = true) || subject.name.contains(it.name, ignoreCase = true)
                    } ?: searchResults.firstOrNull()

                    if (matched != null) {
                        val fullDetail = repository.getDetail(matched.id)
                        if (fullDetail != null) {
                            setupSubjectWithDetail(fullDetail)
                            selectedSubject = fullDetail
                            selectMovieDirect()
                            return@launch
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Failed to resolve tmdb for direct play", e)
                } finally {
                    isPlaybackLoading = false
                }
            }
            return
        }
        isPlaybackLoading = true
        viewModelScope.launch {
            try {
                val resolvedPlayInfo = repository.getPlayInfo(
                    subject.id,
                    0,
                    0,
                    resourceId = selectedResource?.resourceId
                )
                // Fetch history before setting playInfo to prevent race condition with ExoPlayer
                val cleanSubjectId = subject.id.removePrefix("anifam_").removePrefix("moviebox_").removePrefix("castle_").removePrefix("mxplayer_")
                val prefix = when {
                    isMxPlayer -> "mxplayer"
                    isCastle -> "castle"
                    isAniFam -> "anifam"
                    else -> "moviebox"
                }
                val existingProgress = repository.getHistoryById("${prefix}_$cleanSubjectId")
                    ?: repository.getHistoryById(subject.id)
                if (existingProgress != null) {
                    playbackProgressMs = existingProgress.seeTime
                    mediaDurationMs = existingProgress.totalTime
                } else {
                    playbackProgressMs = 0L
                    mediaDurationMs = 0L
                }

                applyMxPlayerAudioTracks(subject)
                selectedStream = selectStreamByPreference(resolvedPlayInfo.streamList, defaultStreamQuality)
                val isDubSelected = selectedResource?.name?.contains("dub", ignoreCase = true) == true
                selectedSubtitle = if (isDubSelected) null else (resolvedPlayInfo.subTitleList.find { it.language.contains("eng", ignoreCase = true) } ?: resolvedPlayInfo.subTitleList.firstOrNull())
                isPlaying = true
                playInfo = resolvedPlayInfo
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to fetch movie play info", e)
            } finally {
                isPlaybackLoading = false
            }
        }
    }

    private fun applyMxPlayerAudioTracks(subject: MovieSubject) {
        if (!isMxPlayer && !subject.id.startsWith("mxplayer_")) return
        val mxAudio = com.example.data.network.MxPlayerNetworkClient.getAudioDetectors(subject.id)
        if (mxAudio.isNotEmpty()) {
            selectedSubject = subject.copy(
                resourceDetectors = mxAudio,
                dubs = mxAudio.map { it.name }
            )
            if (selectedResource == null || !selectedResource!!.resourceId.startsWith("mx_audio_")) {
                selectedResource = mxAudio.first()
            }
        }
    }

    fun selectLanguageResource(resource: com.example.data.model.ResourceDetector) {
        selectedResource = resource
        if ((isMxPlayer || selectedSubject?.id?.startsWith("mxplayer_") == true) && resource.resourceId.startsWith("mx_audio_")) {
            return
        }
        val originalSubject = originalSubjectDetail ?: selectedSubject ?: return
        isPlaybackLoading = true
        viewModelScope.launch {
            try {
                if (!isAniFam && resource.resourceId.startsWith("dub_")) {
                    val dubSubjectId = resource.resourceId.substringAfter("dub_")
                    val dubDetail = repository.getDetail(dubSubjectId)
                    if (dubDetail != null) {
                        selectedSubject = dubDetail
                        val rawSeasons = if (dubDetail.isTvShow) dubDetail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                        seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                        if (!seasonsList.contains(selectedSeason)) {
                            selectedSeason = seasonsList.firstOrNull() ?: 1
                        }
                        episodesList = repository.getEpisodes(dubSubjectId, selectedSeason)
                    }
                } else {
                    selectedSubject = originalSubject
                    val rawSeasons = if (originalSubject.isTvShow) originalSubject.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                    seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                    if (!seasonsList.contains(selectedSeason)) {
                        selectedSeason = seasonsList.firstOrNull() ?: 1
                    }
                    episodesList = repository.getEpisodes(originalSubject.id, selectedSeason)
                }

                val activeSubjectId = selectedSubject?.id ?: originalSubject.id
                val epNum = currentEpisode?.episodeNumber ?: 1
                val seNum = currentEpisode?.seasonNumber ?: 1

                val resolvedPlayInfo = if (originalSubject.isTvShow) {
                    repository.getPlayInfo(activeSubjectId, seNum, epNum, resourceId = resource.resourceId)
                } else {
                    repository.getPlayInfo(activeSubjectId, 0, 0, resourceId = resource.resourceId)
                }
                playInfo = resolvedPlayInfo
                selectedStream = selectStreamByPreference(resolvedPlayInfo.streamList, defaultStreamQuality)
                val isDubSelected = selectedResource?.name?.contains("dub", ignoreCase = true) == true
                selectedSubtitle = if (isDubSelected) null else (resolvedPlayInfo.subTitleList.find { it.language.contains("eng", ignoreCase = true) } ?: resolvedPlayInfo.subTitleList.firstOrNull())
                isPlaying = true
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to change resource", e)
            } finally {
                isPlaybackLoading = false
            }
        }
    }

    // Toggle Favorite operation directly via cloud or local cache per provider
    fun toggleFavorite(subject: MovieSubject) {
        viewModelScope.launch {
            if (isCastle) {
                val cleanId = subject.id.removePrefix("castle_")
                val currentList = _cloudFavoritesCastle.value
                val isFav = currentList.any { it.id == cleanId || it.id == subject.id || it.id == "castle_$cleanId" }
                if (isLoggedIn) {
                    val token = prefs.castleAuthToken?.takeIf { it.isNotBlank() } ?: ""
                    val uid = prefs.castleUserId?.takeIf { it.isNotBlank() } ?: currentUserProfile?.userId ?: ""
                    if (isFav) {
                        _cloudFavoritesCastle.value = currentList.filter { it.id != cleanId && it.id != subject.id && it.id != "castle_$cleanId" }
                        try {
                            CastleNetworkClient.removeFromWatchlist(cleanId, token, uid)
                        } catch (e: Exception) {
                            android.util.Log.w("MovieViewModel", "Castle removeFromWatchlist failed: ${e.message}")
                        }
                    } else {
                        val newEntity = FavoriteEntity(
                            id = "castle_$cleanId",
                            name = subject.name,
                            poster = subject.poster,
                            isTvShow = subject.isTvShow,
                            rating = subject.rating,
                            year = subject.year
                        )
                        _cloudFavoritesCastle.value = listOf(newEntity) + currentList
                        try {
                            CastleNetworkClient.addToWatchlist(cleanId, token, uid)
                        } catch (e: Exception) {
                            android.util.Log.w("MovieViewModel", "Castle addToWatchlist failed: ${e.message}")
                        }
                    }
                } else {
                    val localId = "castle_$cleanId"
                    val isLocalFav = repository.isFavoriteDirect(localId) || repository.isFavoriteDirect(subject.id) || repository.isFavoriteDirect(cleanId)
                    if (isLocalFav) {
                        repository.deleteFavorite(localId)
                        repository.deleteFavorite(subject.id)
                        repository.deleteFavorite(cleanId)
                    } else {
                        repository.insertFavorite(
                            FavoriteEntity(
                                id = localId,
                                name = subject.name,
                                poster = subject.poster,
                                isTvShow = subject.isTvShow,
                                rating = subject.rating,
                                year = subject.year
                            )
                        )
                    }
                }
            } else if (isAniFam) {
                val rawNum = subject.id.removePrefix("anifam_")
                val numId = rawNum.toIntOrNull() ?: return@launch
                val currentList = _cloudFavoritesAniFam.value
                val isFav = currentList.any { 
                    it.id == subject.id || it.id == "anifam_$numId" || it.id == rawNum || it.id.removePrefix("anifam_") == rawNum 
                }
                if (isLoggedIn) {
                    if (isFav) {
                        _cloudFavoritesAniFam.value = currentList.filter { 
                            it.id != subject.id && it.id != "anifam_$numId" && it.id != rawNum && it.id.removePrefix("anifam_") != rawNum 
                        }
                        try {
                            aniFamApi.removeFromWatchlist(numId)
                        } catch (e: Exception) {
                            android.util.Log.w("MovieViewModel", "AniFam removeFromWatchlist failed: ${e.message}")
                        }
                    } else {
                        val newEntity = FavoriteEntity(
                            id = "anifam_$numId",
                            name = subject.name,
                            poster = subject.poster,
                            isTvShow = subject.isTvShow,
                            rating = subject.rating,
                            year = subject.year
                        )
                        _cloudFavoritesAniFam.value = listOf(newEntity) + currentList
                        try {
                            aniFamApi.addToWatchlist(numId)
                        } catch (e: Exception) {
                            android.util.Log.w("MovieViewModel", "AniFam addToWatchlist failed: ${e.message}")
                        }
                    }
                } else {
                    val localId = "anifam_$numId"
                    val isLocalFav = repository.isFavoriteDirect(localId) || repository.isFavoriteDirect(subject.id) || repository.isFavoriteDirect(rawNum)
                    if (isLocalFav) {
                        repository.deleteFavorite(localId)
                        repository.deleteFavorite(subject.id)
                        repository.deleteFavorite(rawNum)
                    } else {
                        repository.insertFavorite(
                            FavoriteEntity(
                                id = localId,
                                name = subject.name,
                                poster = subject.poster,
                                isTvShow = subject.isTvShow,
                                rating = subject.rating,
                                year = subject.year
                            )
                        )
                    }
                }
            } else if (isMxPlayer || subject.id.startsWith("mxplayer_")) {
                val cleanId = subject.id.removePrefix("mxplayer_")
                val localId = "mxplayer_$cleanId"
                val isLocalFav = repository.isFavoriteDirect(localId) || repository.isFavoriteDirect(subject.id) || repository.isFavoriteDirect(cleanId)
                if (isLocalFav) {
                    repository.deleteFavorite(localId)
                    repository.deleteFavorite(subject.id)
                    repository.deleteFavorite(cleanId)
                } else {
                    repository.insertFavorite(
                        FavoriteEntity(
                            id = localId,
                            name = subject.name,
                            poster = subject.poster,
                            isTvShow = subject.isTvShow,
                            rating = subject.rating,
                            year = subject.year
                        )
                    )
                }
            } else {
                val cleanId = subject.id.removePrefix("moviebox_").removePrefix("anifam_").removePrefix("castle_").removePrefix("mxplayer_")
                if (isLoggedIn) {
                    val currentList = _cloudFavoritesMovieBox.value
                    val isFav = currentList.any { it.id == cleanId || it.id == subject.id || it.id == "moviebox_$cleanId" }
                    val nextState = !isFav
                    if (isFav) {
                        _cloudFavoritesMovieBox.value = currentList.filter { it.id != cleanId && it.id != subject.id && it.id != "moviebox_$cleanId" }
                    } else {
                        _cloudFavoritesMovieBox.value = listOf(
                            FavoriteEntity(cleanId, subject.name, subject.poster, subject.isTvShow, subject.rating, subject.year)
                        ) + currentList
                    }
                    try {
                        val api = MovieBoxRetrofitClient.getApi(prefs)
                        val action = if (nextState) 1 else 0
                        val subType = if (subject.isTvShow) 2 else 1
                        api.toggleWatchlist(com.example.data.model.WantToSeeRequest(cleanId, action, subType))
                    } catch (e: Exception) {}
                } else {
                    val isFav = repository.isFavoriteDirect(subject.id) || repository.isFavoriteDirect(cleanId)
                    if (isFav) {
                        repository.deleteFavorite(subject.id)
                        repository.deleteFavorite(cleanId)
                        repository.deleteFavorite("moviebox_$cleanId")
                    } else {
                        repository.insertFavorite(
                            FavoriteEntity(cleanId, subject.name, subject.poster, subject.isTvShow, subject.rating, subject.year)
                        )
                    }
                }
            }
        }
    }

    private suspend fun syncLocalFavoritesToCloud(api: com.example.data.network.MovieBoxApi) {
        try {
            val localFavs = repository.favorites.first().filter {
                !it.id.startsWith("anifam_") && !it.id.startsWith("castle_") && !it.id.startsWith("mxplayer_")
            }
            if (localFavs.isNotEmpty()) {
                localFavs.forEach { fav ->
                    try {
                        val cleanId = fav.id.removePrefix("moviebox_")
                        api.toggleWatchlist(com.example.data.model.WantToSeeRequest(cleanId, 1, if (fav.isTvShow) 2 else 1))
                        repository.deleteFavorite(fav.id)
                    } catch (e: Exception) {}
                }
            }
        } catch (e: Exception) {}
    }

    private fun syncLocalCastleFavoritesToCloud(token: String, uid: String) {
        viewModelScope.launch {
            try {
                val localFavs = repository.favorites.first().filter { it.id.startsWith("castle_") }
                localFavs.forEach { fav ->
                    val cleanId = fav.id.removePrefix("castle_")
                    try {
                        CastleNetworkClient.addToWatchlist(cleanId, token, uid)
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
            refreshWatchlist()
        }
    }

    fun refreshWatchlist() {
        if (isMxPlayer || !isLoggedIn) {
            return // MX Player uses local watchlist only; keep local favorites if not logged in
        }
        viewModelScope.launch {
            if (isCastle) {
                try {
                    val token = prefs.castleAuthToken?.takeIf { it.isNotBlank() } ?: ""
                    val uid = prefs.castleUserId?.takeIf { it.isNotBlank() } ?: currentUserProfile?.userId ?: ""
                    if (token.isNotBlank() && uid.isNotBlank()) {
                        val items = CastleNetworkClient.getWatchlist(token, uid, page = 1)
                        val favorites = items.map { movie ->
                            FavoriteEntity(
                                id = if (movie.id.startsWith("castle_")) movie.id else "castle_${movie.id}",
                                name = movie.name,
                                poster = movie.poster,
                                isTvShow = movie.isTvShow,
                                rating = movie.rating,
                                year = movie.year
                            )
                        }
                        _cloudFavoritesCastle.value = favorites
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Failed to refresh Castle watchlist", e)
                }
            } else if (isAniFam) {
                try {
                    val response = aniFamApi.getWatchlist(page = 1)
                    val favorites = response.data.map { item ->
                        FavoriteEntity(
                            id = "anifam_${item.id}",
                            name = item.title,
                            poster = item.fullPosterUrl,
                            isTvShow = item.type != "Movie",
                            rating = item.score?.let { if (it > 0.0) String.format("%.1f", it) else null },
                            year = item.type
                        )
                    }
                    _cloudFavoritesAniFam.value = favorites
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Failed to refresh AniFam watchlist", e)
                }
            } else {
                try {
                    val api = MovieBoxRetrofitClient.getApi(prefs)
                    val response = api.getWatchlist(page = 1, pageSize = 100)
                    if (response.code == 0) {
                        val items = response.data?.items ?: emptyList()
                        val favorites = items.mapNotNull { item ->
                            val sub = item.subject ?: return@mapNotNull null
                            FavoriteEntity(
                                id = sub.subjectId,
                                name = sub.title,
                                poster = sub.cover?.get("url") ?: "",
                                isTvShow = sub.subjectType == 2,
                                rating = sub.imdbRatingValue.takeIf { it.isNotBlank() && it != "0" && it != "0.0" },
                                year = if (sub.releaseDate.length >= 4) sub.releaseDate.take(4) else null
                            )
                        }
                        _cloudFavoritesMovieBox.value = favorites
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Failed to refresh MovieBox watchlist", e)
                }
            }
        }
    }

    fun isFavoriteFlow(id: String): Flow<Boolean> {
        val cleanId = id.removePrefix("anifam_").removePrefix("moviebox_").removePrefix("castle_").removePrefix("mxplayer_")
        return favoritesList.map { list -> 
            list.any { 
                when {
                    isMxPlayer -> it.id == id || it.id == "mxplayer_$cleanId" || it.id.removePrefix("mxplayer_") == cleanId
                    isCastle -> it.id == id || it.id == "castle_$cleanId" || it.id.removePrefix("castle_") == cleanId
                    isAniFam -> it.id == id || it.id == "anifam_$cleanId" || it.id.removePrefix("anifam_") == cleanId
                    else -> (!it.id.startsWith("castle_") && !it.id.startsWith("anifam_") && !it.id.startsWith("mxplayer_")) && (it.id == id || it.id == cleanId || it.id == "moviebox_$cleanId" || it.id.removePrefix("moviebox_") == cleanId)
                }
            } 
        }
    }

    // Save playback position tick
    fun updatePlaybackProgress(positionMs: Long, durationMs: Long) {
        if (isPlaybackLoading) return // Never record progress while switching or loading an episode
        playbackProgressMs = positionMs
        mediaDurationMs = durationMs
        
        // Never save or sync watch history when in a W2G watch party session
        if (activeW2GRoom != null) return

        val subject = selectedSubject ?: return
        val cleanSubjectId = subject.id.removePrefix("anifam_").removePrefix("moviebox_").removePrefix("castle_").removePrefix("mxplayer_")
        if (isAniFam) {
            prefs.removeDeletedAniFamAnimeId(cleanSubjectId)
        }
        val prefix = when {
            isMxPlayer || subject.id.startsWith("mxplayer_") -> "mxplayer"
            isCastle -> "castle"
            isAniFam -> "anifam"
            else -> "moviebox"
        }
        val id = if (subject.isTvShow) {
            val ep = currentEpisode ?: return
            "${prefix}_${cleanSubjectId}_S${ep.seasonNumber}_E${ep.episodeNumber}"
        } else {
            "${prefix}_${cleanSubjectId}"
        }

        viewModelScope.launch {
            repository.insertHistory(
                HistoryEntity(
                    id = id,
                    subjectId = when {
                        isMxPlayer || subject.id.startsWith("mxplayer_") -> "mxplayer_$cleanSubjectId"
                        isCastle -> "castle_$cleanSubjectId"
                        isAniFam -> "anifam_$cleanSubjectId"
                        else -> subject.id
                    },
                    name = subject.name,
                    poster = subject.poster,
                    isTvShow = subject.isTvShow,
                    season = if (subject.isTvShow) currentEpisode?.seasonNumber ?: 1 else 0,
                    episode = if (subject.isTvShow) currentEpisode?.episodeNumber ?: 1 else 0,
                    seeTime = positionMs,
                    totalTime = durationMs
                )
            )

            // Online AniFam progress sync
            if (isAniFam && isLoggedIn) {
                val epNum = currentEpisode?.episodeNumber ?: 1
                val numId = subject.id.removePrefix("anifam_").toIntOrNull()
                if (numId != null) {
                    val posSec = (positionMs / 1000).toInt()
                    val durSec = (durationMs / 1000).toInt()
                    if (posSec > 0 && durSec > 0 && (posSec % 10 == 0 || posSec == 5)) {
                        val epId = repository.getAniFamEpisodeId(numId, epNum)
                            ?: currentEpisode?.episodeId?.removePrefix("anifam_${numId}_")?.toIntOrNull()
                        if (epId != null) {
                            val track = if (selectedResource?.name?.contains("dub", ignoreCase = true) == true) "dub" else "sub"
                            repository.syncAniFamWatchProgress(epId, posSec, durSec, track)
                        }
                    }
                }
            }
        }
    }

    private var syncAniFamJob: kotlinx.coroutines.Job? = null

    fun syncAniFamHistory() {
        if (!isAniFam || !isLoggedIn) return
        syncAniFamJob?.cancel()
        syncAniFamJob = viewModelScope.launch {
            try {
                val deletedAnimeIds = prefs.getDeletedAniFamAnimeIds()

                // 1. First, upload all locally saved watch history to the AniFam cloud endpoint (excluding deleted anime)
                val localHistory = repository.getAllHistoryDirect()
                val aniFamLocal = localHistory.filter { 
                    (it.id.startsWith("anifam_") || it.subjectId.startsWith("anifam_")) &&
                    !deletedAnimeIds.contains(it.subjectId.removePrefix("anifam_").removePrefix("moviebox_"))
                }

                if (aniFamLocal.isNotEmpty()) {
                    val isoNow = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
                        timeZone = java.util.TimeZone.getTimeZone("UTC")
                    }.format(java.util.Date())

                    val progressItems = mutableListOf<AniFamProgressItem>()
                    for (item in aniFamLocal) {
                        val numId = item.subjectId.removePrefix("anifam_").removePrefix("moviebox_").toIntOrNull()
                        val posSec = (item.seeTime / 1000).toInt()
                        val durSec = (item.totalTime / 1000).toInt()
                        if (numId != null && posSec > 0 && durSec > 0 && !deletedAnimeIds.contains(numId.toString())) {
                            val epId = repository.getAniFamEpisodeId(numId, item.episode)
                            if (epId != null) {
                                progressItems.add(
                                    AniFamProgressItem(
                                        episode_id = epId,
                                        position = posSec,
                                        duration = durSec,
                                        track = "sub",
                                        client_ts = isoNow
                                    )
                                )
                            }
                        }
                    }

                    if (progressItems.isNotEmpty()) {
                        repository.syncAniFamWatchProgressBatch(progressItems)
                    }
                }

                // 2. Fetch server continue-watching list and merge latest cloud state into local database
                val continueItems = repository.getAniFamContinueWatching()
                for (item in continueItems) {
                    val anime = item.anime ?: continue
                    val animeIdStr = anime.id.toString()
                    if (deletedAnimeIds.contains(animeIdStr)) {
                        // User previously deleted this anime, ensure server has it removed and do NOT re-insert locally!
                        repository.deleteAniFamContinueWatching(anime.id)
                        continue
                    }
                    val epNum = item.epNumber
                    val historyId = "anifam_${anime.id}_S1_E${epNum}"
                    repository.insertHistory(
                        HistoryEntity(
                            id = historyId,
                            subjectId = "anifam_${anime.id}",
                            name = anime.title ?: "Anime",
                            poster = anime.fullPosterUrl,
                            isTvShow = true,
                            season = 1,
                            episode = epNum,
                            seeTime = (item.position ?: 0) * 1000L,
                            totalTime = (item.duration ?: 0) * 1000L
                        )
                    )
                }
            } catch (_: Exception) {}
        }
    }

    fun deleteHistoryItem(id: String) {
        viewModelScope.launch {
            deleteHistoryItemInternal(id)
        }
    }

    fun deleteHistoryForSubject(subjectId: String, episodesList: List<HistoryEntity>) {
        val cleanSubjectId = subjectId.removePrefix("anifam_").removePrefix("moviebox_").removePrefix("castle_").removePrefix("mxplayer_")
        if (isAniFam) {
            prefs.addDeletedAniFamAnimeId(cleanSubjectId)
        }
        viewModelScope.launch {
            // Delete from Room immediately so UI updates instantly (scoped to active provider)
            when {
                isMxPlayer || subjectId.startsWith("mxplayer_") -> {
                    repository.deleteHistoryBySubject("mxplayer_$cleanSubjectId")
                    episodesList.forEach { item ->
                        val cleanItemId = item.id.removePrefix("moviebox_").removePrefix("mxplayer_")
                        repository.deleteHistory(item.id)
                        repository.deleteHistory("mxplayer_$cleanItemId")
                        repository.deleteHistory("moviebox_mxplayer_$cleanItemId")
                    }
                }
                isCastle -> {
                    repository.deleteHistoryBySubject("castle_$cleanSubjectId")
                    episodesList.forEach { item ->
                        val cleanItemId = item.id.removePrefix("castle_")
                        repository.deleteHistory(item.id)
                        repository.deleteHistory("castle_$cleanItemId")
                    }
                }
                isAniFam -> {
                    repository.deleteHistoryBySubject("anifam_$cleanSubjectId")
                    episodesList.forEach { item ->
                        val cleanItemId = item.id.removePrefix("anifam_")
                        repository.deleteHistory(item.id)
                        repository.deleteHistory("anifam_$cleanItemId")
                    }
                }
                else -> {
                    repository.deleteHistoryBySubject(cleanSubjectId)
                    episodesList.forEach { item ->
                        val cleanItemId = item.id.removePrefix("moviebox_")
                        repository.deleteHistory(item.id)
                        repository.deleteHistory("moviebox_$cleanItemId")
                    }
                }
            }

            // Cloud delete for AniFam
            if (isAniFam) {
                val animeId = cleanSubjectId.toIntOrNull()
                if (animeId != null) {
                    // Delete anime from AniFam continue-watching (endpoint deletes by anime_id)
                    repository.deleteAniFamContinueWatching(animeId)
                }
                // Also attempt deleting by episode ID for any cached episodes
                episodesList.forEach { item ->
                    if (animeId != null) {
                        val epId = repository.getAniFamEpisodeId(animeId, item.episode)
                        if (epId != null) {
                            repository.deleteAniFamContinueWatching(epId)
                        }
                    }
                }
            }
        }
    }

    private suspend fun deleteHistoryItemInternal(id: String) {
        val clean = id.removePrefix("anifam_").removePrefix("anifam_").removePrefix("moviebox_").removePrefix("castle_").removePrefix("mxplayer_")
        repository.deleteHistory(id)
        when {
            isMxPlayer || id.startsWith("mxplayer_") || id.startsWith("moviebox_mxplayer_") -> {
                repository.deleteHistory("mxplayer_$clean")
                repository.deleteHistory("moviebox_mxplayer_$clean")
            }
            isCastle || id.startsWith("castle_") -> repository.deleteHistory("castle_$clean")
            isAniFam || id.startsWith("anifam_") -> {
                repository.deleteHistory("anifam_$clean")
                repository.deleteHistory("anifam_anifam_$clean")
            }
            else -> repository.deleteHistory("moviebox_$clean")
        }

        if (isAniFam) {
            val animeId = clean.substringBefore("_S").toIntOrNull()
            val epNum = if (clean.contains("_E")) {
                clean.substringAfterLast("_E").toIntOrNull() ?: 1
            } else {
                1
            }

            if (animeId != null) {
                // Check if any other episodes exist for this anime in local DB
                val remaining = repository.getAllHistoryDirect().filter {
                    val sId = it.subjectId.removePrefix("anifam_").removePrefix("moviebox_")
                    val iId = it.id.removePrefix("anifam_").removePrefix("moviebox_")
                    (sId == animeId.toString() || iId.startsWith("${animeId}_S")) &&
                    it.id != id && it.id != "anifam_$clean"
                }

                if (remaining.isEmpty()) {
                    prefs.addDeletedAniFamAnimeId(animeId.toString())
                    repository.deleteAniFamContinueWatching(animeId)
                }

                val epId = repository.getAniFamEpisodeId(animeId, epNum)
                if (epId != null) {
                    repository.deleteAniFamContinueWatching(epId)
                }
            }
        }
    }

    private fun parseErrorMessage(e: Exception): String {
        if (e is retrofit2.HttpException) {
            try {
                val errorBody = e.response()?.errorBody()?.string()
                if (!errorBody.isNullOrEmpty()) {
                    val moshi = com.squareup.moshi.Moshi.Builder().build()
                    val adapter = moshi.adapter(Map::class.java)
                    val parsed = adapter.fromJson(errorBody)
                    val detail = parsed?.get("detail") as? String
                    if (!detail.isNullOrEmpty()) {
                        return detail
                    }
                    val message = parsed?.get("message") as? String
                    if (!message.isNullOrEmpty()) {
                        return message
                    }
                }
            } catch (ignored: Exception) {}
        }
        return e.message ?: "Network error"
    }

    fun playNextEpisode() {
        val current = currentEpisode ?: return
        val currentIndex = episodesList.indexOfFirst { it.episodeNumber == current.episodeNumber }
        if (currentIndex != -1 && currentIndex < episodesList.size - 1) {
            selectEpisode(episodesList[currentIndex + 1])
        }
    }

    fun playPreviousEpisode() {
        val current = currentEpisode ?: return
        val currentIndex = episodesList.indexOfFirst { it.episodeNumber == current.episodeNumber }
        if (currentIndex > 0) {
            selectEpisode(episodesList[currentIndex - 1])
        }
    }

    private fun parseMaxSeasonFromName(name: String): Int? {
        val rangeRegex = Regex("""S(\d+)-S?(\d+)""", RegexOption.IGNORE_CASE)
        val rangeMatch = rangeRegex.find(name)
        if (rangeMatch != null) {
            return rangeMatch.groupValues[2].toIntOrNull()
        }
        val singleRegex = Regex("""(?:Season|S)\s*(\d+)""", RegexOption.IGNORE_CASE)
        val singleMatches = singleRegex.findAll(name).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        if (singleMatches.isNotEmpty()) {
            return singleMatches.maxOrNull()
        }
        return null
    }
}
