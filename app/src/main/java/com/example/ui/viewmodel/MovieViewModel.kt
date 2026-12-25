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

class MovieViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PreferencesManager(application)
    private val database = MovieDatabase.getDatabase(application)
    val repository = MovieRepository(
        MovieBoxRetrofitClient.getApi(prefs),
        database.movieDao(),
        prefs
    )

    val settingsViewModel = SettingsViewModel(application)
    val downloadsViewModel = DownloadsViewModel(application)
    val playerViewModel = PlayerViewModel(application)
    val homeViewModel = HomeViewModel(application)

    // Settings / Sandbox / Lockout Delegations
    var isDeveloper: Boolean
        get() = settingsViewModel.isDeveloper
        private set(value) { settingsViewModel.isDeveloper = value }

    val isEmulatorDetected: Boolean get() = settingsViewModel.isEmulatorDetected
    val isLocked: Boolean get() = settingsViewModel.isLocked

    var passwordAttempts: Int
        get() = settingsViewModel.passwordAttempts
        set(value) { settingsViewModel.passwordAttempts = value }

    var showPasswordDialog: Boolean
        get() = settingsViewModel.showPasswordDialog
        set(value) { settingsViewModel.showPasswordDialog = value }

    var showDocsScreen: Boolean
        get() = settingsViewModel.showDocsScreen
        set(value) { settingsViewModel.showDocsScreen = value }

    var customMcc: String
        get() = settingsViewModel.customMcc
        set(value) { settingsViewModel.customMcc = value }

    var customCountryIso: String
        get() = settingsViewModel.customCountryIso
        set(value) { settingsViewModel.customCountryIso = value }

    var mockHost: String
        get() = settingsViewModel.mockHost
        set(value) { settingsViewModel.mockHost = value }

    var defaultStreamQuality: String
        get() = playerViewModel.defaultStreamQuality
        set(value) { playerViewModel.defaultStreamQuality = value }

    var defaultDownloadQuality: String
        get() = downloadsViewModel.defaultDownloadQuality
        set(value) { downloadsViewModel.defaultDownloadQuality = value }

    val maxParallelDownloads: Int get() = downloadsViewModel.maxParallelDownloads
    val maxConcurrentConnections: Int get() = downloadsViewModel.maxConcurrentConnections
    val notificationsUpdateEnabled: Boolean get() = settingsViewModel.notificationsUpdateEnabled
    val notificationsRecommendationsEnabled: Boolean get() = settingsViewModel.notificationsRecommendationsEnabled

    var detectedDeviceIso: String
        get() = settingsViewModel.detectedDeviceIso
        private set(value) { settingsViewModel.detectedDeviceIso = value }

    fun hasShownMxGeoWarning(): Boolean = settingsViewModel.hasShownMxGeoWarning()
    fun markMxGeoWarningShown() = settingsViewModel.markMxGeoWarningShown()
    fun setUpdateNotificationsEnabled(enabled: Boolean) = settingsViewModel.setUpdateNotificationsEnabled(enabled)
    fun setRecommendationNotificationsEnabled(enabled: Boolean) = settingsViewModel.setRecommendationNotificationsEnabled(enabled)
    fun setParallelDownloads(value: Int) = downloadsViewModel.setParallelDownloads(value)
    fun setConcurrentConnections(value: Int) = downloadsViewModel.setConcurrentConnections(value)

    // 12-Hour Premium Provider Unlock Delegations
    val remoteAdsEnabled: Boolean get() = settingsViewModel.remoteAdsEnabled
    val isPremiumUnlocked: Boolean get() = settingsViewModel.isPremiumUnlocked

    var lastSupportAdClickTime: Long
        get() = settingsViewModel.lastSupportAdClickTime
        set(value) { settingsViewModel.lastSupportAdClickTime = value }

    var showSupportDialog: Boolean
        get() = settingsViewModel.showSupportDialog
        set(value) { settingsViewModel.showSupportDialog = value }

    var pendingProviderSwitch: String?
        get() = settingsViewModel.pendingProviderSwitch
        set(value) { settingsViewModel.pendingProviderSwitch = value }

    fun refreshPremiumUnlockStatus(): Boolean = settingsViewModel.refreshPremiumUnlockStatus()
    private fun fetchRemoteAdConfig() = settingsViewModel.fetchRemoteAdConfig()
    fun getRemainingUnlockTimeFormatted(): String = settingsViewModel.getRemainingUnlockTimeFormatted()
    fun launchSupportAd(context: android.content.Context) = settingsViewModel.launchSupportAd(context)
    fun verifySupportAd(requiredSeconds: Int = 13): Pair<Boolean, Long> = settingsViewModel.verifySupportAd(requiredSeconds)

    fun setDefaultStreamQualityPref(quality: String) = playerViewModel.setDefaultStreamQualityPref(quality)
    fun setDefaultDownloadQualityPref(quality: String) = downloadsViewModel.setDefaultDownloadQualityPref(quality)
    fun selectStreamByPreference(streamList: List<StreamItem>, preference: String): StreamItem? =
        playerViewModel.selectStreamByPreference(streamList, preference)
    fun selectHighestQualityStream(streamList: List<StreamItem>): StreamItem? =
        playerViewModel.selectHighestQualityStream(streamList)
    fun filterDownloadableStreams(streamList: List<StreamItem>): List<StreamItem> =
        downloadsViewModel.filterDownloadableStreams(streamList)

    // UI Dashboard / Detail Selection State
    var selectedCategoryTab: Int
        get() = homeViewModel.selectedCategoryTab
        set(value) { homeViewModel.selectedCategoryTab = value }

    var selectedSubject by mutableStateOf<MovieSubject?>(null)
    var originalSubjectDetail by mutableStateOf<MovieSubject?>(null)
    var maxSeasonLimitConstraint by mutableStateOf<Int?>(null)
    var selectedResource by mutableStateOf<com.example.data.model.ResourceDetector?>(null)
    var seasonsList by mutableStateOf<List<Int>>(emptyList())
    var selectedSeason by mutableStateOf(1)
    var episodesList by mutableStateOf<List<Episode>>(emptyList())
    var isLoadingEpisodes by mutableStateOf(false)
    var detailRecommendations by mutableStateOf<List<MovieSubject>>(emptyList())

    // Download Quality Picker State Delegations
    var downloadQualitiesList: List<StreamItem>
        get() = downloadsViewModel.downloadQualitiesList
        set(value) { downloadsViewModel.downloadQualitiesList = value }
    var isFetchingDownloadQualities: Boolean
        get() = downloadsViewModel.isFetchingDownloadQualities
        set(value) { downloadsViewModel.isFetchingDownloadQualities = value }
    var downloadQualityError: String?
        get() = downloadsViewModel.downloadQualityError
        set(value) { downloadsViewModel.downloadQualityError = value }

    // Player / Streaming Resolver Delegations
    var currentEpisode: Episode?
        get() = playerViewModel.currentEpisode
        set(value) { playerViewModel.currentEpisode = value }

    var playInfo: PlayInfo?
        get() = playerViewModel.playInfo
        set(value) { playerViewModel.playInfo = value }

    var selectedStream: StreamItem?
        get() = playerViewModel.selectedStream
        set(value) { playerViewModel.selectedStream = value }

    var selectedSubtitle: SubtitleItem?
        get() = playerViewModel.selectedSubtitle
        set(value) { playerViewModel.selectedSubtitle = value }

    var isPlaying: Boolean
        get() = playerViewModel.isPlaying
        set(value) { playerViewModel.isPlaying = value }

    var playbackProgressMs: Long
        get() = playerViewModel.playbackProgressMs
        set(value) { playerViewModel.playbackProgressMs = value }

    var isPlaybackLoading: Boolean
        get() = playerViewModel.isPlaybackLoading
        set(value) { playerViewModel.isPlaybackLoading = value }

    var mediaDurationMs: Long
        get() = playerViewModel.mediaDurationMs
        set(value) { playerViewModel.mediaDurationMs = value }

    // Stream refresh failure message (set by retryCurrentStream, cleared on success)
    var streamRefreshError by mutableStateOf<String?>(null)

    var isLiveTvPlaying: Boolean
        get() = playerViewModel.isLiveTvPlaying
        set(value) { playerViewModel.isLiveTvPlaying = value }

    // Home / Feed Delegations
    val trendingMovies: StateFlow<List<MovieSubject>> get() = homeViewModel.trendingMovies
    val categoryMovies: StateFlow<List<MovieSubject>> get() = homeViewModel.categoryMovies
    val categorySections: StateFlow<List<CategorySection>> get() = homeViewModel.categorySections

    private val currentProviderKey: String
        get() = if (isMxPlayer) "mxplayer" else if (isCastle) "castle" else if (isAniFam) "anifam" else "moviebox_${prefs.localIso.lowercase().ifEmpty { "in" }}"
    private val providerSelectedTab = mutableMapOf<String, Int>(
        PreferencesManager.PROVIDER_MOVIEBOX to 2,
        PreferencesManager.PROVIDER_CASTLE to 0,
        PreferencesManager.PROVIDER_ANIFAM to 0,
        PreferencesManager.PROVIDER_MXPLAYER to 0,
        PreferencesManager.PROVIDER_MUSIC to 0
    )

    val searchResults: StateFlow<List<MovieSubject>> get() = homeViewModel.searchResults
    var isSearching: Boolean
        get() = homeViewModel.isSearching
        set(value) { homeViewModel.isSearching = value }
    var isDashboardLoading: Boolean
        get() = homeViewModel.isDashboardLoading
        set(value) { homeViewModel.isDashboardLoading = value }
    var isCategoryLoading: Boolean
        get() = homeViewModel.isCategoryLoading
        set(value) { homeViewModel.isCategoryLoading = value }
    var searchQuery: String
        get() = homeViewModel.searchQuery
        set(value) { homeViewModel.searchQuery = value }
    val searchSuggestions: StateFlow<List<String>> get() = homeViewModel.searchSuggestions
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

    val isMusic: Boolean
        get() = activeProvider == PreferencesManager.PROVIDER_MUSIC

    val isMovieBox: Boolean
        get() = activeProvider == PreferencesManager.PROVIDER_MOVIEBOX

    private val aniFamApi: com.example.data.network.AniFamApi
        get() = com.example.data.network.AniFamRetrofitClient.getApi(prefs)

    val aniFamGenres: List<com.example.data.model.AniFamGenreItem> get() = homeViewModel.aniFamGenres
    val isLoadingAniFamGenres: Boolean get() = homeViewModel.isLoadingAniFamGenres

    var w2gPublicRooms by mutableStateOf<List<com.example.data.model.W2GRoomItem>>(emptyList())
        private set
    var isLoadingW2GRooms by mutableStateOf(false)
        private set
    var activeW2GRoom: com.example.data.model.W2GRoomDetail?
        get() = playerViewModel.activeW2GRoom
        set(value) { playerViewModel.activeW2GRoom = value }
    var isHostingW2G: Boolean
        get() = playerViewModel.isHostingW2G
        set(value) { playerViewModel.isHostingW2G = value }
    var isGuestWatchingOnOwn: Boolean
        get() = playerViewModel.isGuestWatchingOnOwn
        set(value) { playerViewModel.isGuestWatchingOnOwn = value }
    var activeExistingW2GRoom by mutableStateOf<com.example.data.model.W2GRoomItem?>(null)
    var showActiveRoomDialog by mutableStateOf(false)
    val w2gMessages get() = playerViewModel.w2gMessages
    var w2gSlowModeRemaining: Int
        get() = playerViewModel.w2gSlowModeRemaining
        set(value) { playerViewModel.w2gSlowModeRemaining = value }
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
        val currentUserId = currentUserProfile?.userId?.toIntOrNull()
        val currentUserName = currentUserProfile?.nickname ?: currentUserProfile?.username
        playerViewModel.startW2GPolling(roomId, currentUserId, currentUserName)
    }

    fun sendW2GMessage(text: String, onError: (String) -> Unit = {}) =
        playerViewModel.sendW2GMessage(text, onError)

    fun syncW2GPlayback(action: String, position: Int) =
        playerViewModel.syncW2GPlayback(action, position)

    fun leaveActiveW2GRoom() =
        playerViewModel.stopW2GPollingAndClear { selectedSubject = null }

    val defaultCategories: List<Pair<Int, String>> get() = homeViewModel.defaultCategories
    val activeCategories: StateFlow<List<Pair<Int, String>>> get() = homeViewModel.activeCategories

    // Download Cache Delegations
    var downloadedFiles: List<java.io.File>
        get() = downloadsViewModel.downloadedFiles
        set(value) { downloadsViewModel.downloadedFiles = value }
    var activeDownloads: List<ActiveDownload>
        get() = downloadsViewModel.activeDownloads
        set(value) { downloadsViewModel.activeDownloads = value }
    var inAppDownloads: List<ActiveDownload>
        get() = downloadsViewModel.inAppDownloads
        set(value) { downloadsViewModel.inAppDownloads = value }
    var isDownloadScanLoaded: Boolean
        get() = downloadsViewModel.isDownloadScanLoaded
        set(value) { downloadsViewModel.isDownloadScanLoaded = value }
    var playingDownloadedFile: java.io.File?
        get() = downloadsViewModel.playingDownloadedFile
        set(value) { downloadsViewModel.playingDownloadedFile = value }

    // App In-App Update Delegations
    var availableUpdateInfo: AppUpdateInfo?
        get() = settingsViewModel.availableUpdateInfo
        set(value) { settingsViewModel.availableUpdateInfo = value }
    val isCheckingUpdate: Boolean get() = settingsViewModel.isCheckingUpdate
    val isDownloadingUpdate: Boolean get() = settingsViewModel.isDownloadingUpdate
    val updateDownloadProgress: Int get() = settingsViewModel.updateDownloadProgress
    val updateStatusMessage: String get() = settingsViewModel.updateStatusMessage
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

    fun checkForUpdates(isManualCheck: Boolean = false, onComplete: ((Boolean, String) -> Unit)? = null) =
        settingsViewModel.checkForUpdates(isManualCheck, onComplete)

    fun downloadAndInstallUpdate(context: android.content.Context, downloadUrl: String) =
        settingsViewModel.downloadAndInstallUpdate(context, downloadUrl)

    fun scanDownloadedFiles() = downloadsViewModel.scanDownloadedFiles()
    fun switchProvider(provider: String) {
        if (activeProvider == provider) return
        val oldProvider = activeProvider
        providerSelectedTab[oldProvider] = selectedCategoryTab
        prefs.activeProvider = provider
        activeProvider = provider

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

        repository.clearCaches()
        homeViewModel.clearAllFeeds()

        if (provider == PreferencesManager.PROVIDER_MUSIC) {
            return
        }

        loadActiveCategories()
        val defaultTab = 0
        val targetTab = providerSelectedTab[provider] ?: defaultTab
        selectedCategoryTab = if (activeCategories.value.any { it.first == targetTab }) targetTab else (activeCategories.value.firstOrNull()?.first ?: defaultTab)

        loadDashboardContent()
        loadSearchSuggestions()
        checkUserSession()
        refreshWatchlist()
    }
    fun loadAniFamGenres() = homeViewModel.loadAniFamGenres()
    fun loadActiveCategories() = homeViewModel.loadActiveCategories(activeProvider)
    fun addCategory(id: Int, name: String) = homeViewModel.addCategory(id, name)
    fun prefetchCategory(categoryId: Int) = homeViewModel.prefetchCategory(categoryId)
    fun removeCategory(id: Int) = homeViewModel.removeCategory(id)
    fun loadSearchSuggestions(query: String? = null) = homeViewModel.loadSearchSuggestions(query)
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

    private fun checkLockoutStatus() = settingsViewModel.checkLockoutStatus()

    fun submitDeveloperPassword(password: String): Boolean {
        val ok = settingsViewModel.submitDeveloperPassword(password)
        if (ok) loadDashboardContent()
        return ok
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

        val currentTab = selectedCategoryTab
        val cachedCat = repository.getCachedCategoryList(currentTab)
        val cachedSec = repository.getCachedCategorySections(currentTab)
        val cachedTrending = repository.getCachedTrending()

        if (cachedCat.isNotEmpty() || cachedSec.isNotEmpty() || cachedTrending.isNotEmpty()) {
            homeViewModel.applyFeedSnapshot(cachedTrending, cachedCat, cachedSec)
            isDashboardLoading = false
        } else {
            isDashboardLoading = true
            homeViewModel.applyFeedSnapshot(emptyList(), emptyList(), emptyList())
        }
        // Fetch fresh content across all tabs in background
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val router = com.example.data.network.MovieBoxLocalRouter.getInstance(getApplication())
                router.preBootstrapRegionToken(iso.uppercase())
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

    fun refreshAllTabs(forceNetwork: Boolean = true) = homeViewModel.refreshAllTabs(forceNetwork)

    fun resetSandbox() {
        prefs.clearDeveloperBypass()
        isDeveloper = false
        checkLockoutStatus()
    }

    fun updateMockHost(host: String) {
        settingsViewModel.updateMockHost(host)
        loadDashboardContent(forceNetwork = true)
    }

    fun loadDashboardContent(forceNetwork: Boolean = false) = homeViewModel.loadDashboardContent(forceNetwork)
    fun loadCategoryList(categoryId: Int, forceNetwork: Boolean = false) = homeViewModel.loadCategoryList(categoryId, forceNetwork)
    suspend fun getPlaylistContentForSection(section: CategorySection): List<MovieSubject> = homeViewModel.getPlaylistContentForSection(section)
    suspend fun getGenreTopForSection(section: CategorySection): List<MovieSubject> = homeViewModel.getGenreTopForSection(section)
    suspend fun getRankingListForSection(section: CategorySection): List<MovieSubject> = homeViewModel.getRankingListForSection(section)
    suspend fun getRankingListWithCategoriesForSection(
        section: CategorySection,
        categoryTypeOverride: String? = null
    ): Pair<List<MovieSubject>, List<com.example.data.model.RankingCategory>> =
        homeViewModel.getRankingListWithCategoriesForSection(section, categoryTypeOverride)
    suspend fun getAniFamBrowseForSection(section: CategorySection, page: Int = 1): List<MovieSubject> = homeViewModel.getAniFamBrowseForSection(section, page)

    val searchPage: Int get() = homeViewModel.searchPage
    val isSearchLoadingMore: Boolean get() = homeViewModel.isSearchLoadingMore
    val canSearchLoadMore: Boolean get() = homeViewModel.canSearchLoadMore

    fun searchMovies(query: String, immediate: Boolean = false) = homeViewModel.searchMovies(query, immediate)
    fun loadMoreSearchResults() = homeViewModel.loadMoreSearchResults()
    private fun setupSubjectWithDetail(detail: MovieSubject) {
        selectedSubject = detail
        originalSubjectDetail = detail
        val activeEpSeason = currentEpisode?.seasonNumber?.takeIf { it > 0 }
        if (activeEpSeason != null && selectedSeason != activeEpSeason) {
            selectedSeason = activeEpSeason
        }
        
        val autoMatch = detail.resourceDetectors.find { detector ->
            val titleMatch = Regex("\\[(.*?)\\]|\\((.*?)\\)").find(detail.name)
            val extractedLang = titleMatch?.groupValues?.find { v -> v.isNotEmpty() && v != titleMatch.value } ?: ""
            extractedLang.isNotEmpty() && detector.name.contains(extractedLang, ignoreCase = true)
        } ?: detail.resourceDetectors.firstOrNull()
        selectedResource = manualCastleResource?.takeIf { detail.id.startsWith("castle_") } ?: autoMatch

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

    // A slow result from an earlier Castle language or episode must never replace a newer one.
    private var castleRequest = 0L
    private var manualCastleResource: com.example.data.model.ResourceDetector? = null

    fun selectSubject(subject: MovieSubject) {
        castleRequest++
        manualCastleResource = null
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
                    if (fullDetail.id.startsWith("castle_") && selectedSubject?.id != subject.id) return@launch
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
        currentEpisode = episode
        selectedStream = null
        if (playInfo == null) {
            playInfo = PlayInfo()
        }
        // Immediately reset playbackProgressMs so player never bleeds old episode position into new episode
        playbackProgressMs = 0L
        mediaDurationMs = 0L

        val activeSubjectId = if (!isAniFam && selectedResource?.resourceId?.startsWith("dub_") == true) {
            selectedResource!!.resourceId.substringAfter("dub_")
        } else {
            originalSubjectDetail?.id ?: subject.id
        }
        val needsSeasonSync = episode.seasonNumber > 0 &&
            (selectedSeason != episode.seasonNumber || episodesList.none { it.seasonNumber == episode.seasonNumber })
        if (episode.seasonNumber > 0 && selectedSeason != episode.seasonNumber) {
            selectedSeason = episode.seasonNumber
        }
        if (needsSeasonSync) {
            val cachedEps = repository.getCachedEpisodes(activeSubjectId, episode.seasonNumber)
            if (cachedEps.isNotEmpty()) {
                episodesList = cachedEps
            }
        }

        val castle = subject.id.startsWith("castle_")
        val request = if (castle) ++castleRequest else null
        if (castle) streamRefreshError = null
        viewModelScope.launch {
            if (needsSeasonSync && episodesList.none { it.seasonNumber == episode.seasonNumber }) {
                try {
                    val fetchedEps = repository.getEpisodes(activeSubjectId, episode.seasonNumber)
                    if (fetchedEps.isNotEmpty() && currentEpisode?.seasonNumber == episode.seasonNumber && selectedSeason == episode.seasonNumber) {
                        episodesList = fetchedEps
                    }
                } catch (_: Exception) {}
            }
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

                if (request != null && request != castleRequest) return@launch
                currentEpisode = episode
                playbackProgressMs = resumePos
                mediaDurationMs = existingProgress?.totalTime ?: 0L

                val resolvedPlayInfo = repository.getPlayInfo(
                    subject.id,
                    episode.seasonNumber,
                    episode.episodeNumber,
                    resourceId = selectedResource?.resourceId
                )

                if (request != null && request != castleRequest) return@launch
                applyMxPlayerAudioTracks(subject)
                selectedStream = selectStreamByPreference(resolvedPlayInfo.streamList, defaultStreamQuality)
                val isDubSelected = selectedResource?.name?.contains("dub", ignoreCase = true) == true
                selectedSubtitle = if (isDubSelected) null else (resolvedPlayInfo.subTitleList.find { it.language.contains("eng", ignoreCase = true) } ?: resolvedPlayInfo.subTitleList.firstOrNull())
                isPlaying = !castle || selectedStream != null
                if (castle && selectedStream == null) streamRefreshError = "Selected audio unavailable."
                playInfo = resolvedPlayInfo
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to fetch episode play info", e)
            } finally {
                if (request == null || request == castleRequest) isPlaybackLoading = false
            }
        }
    }

    /**
     * Re-resolves the stream for the CURRENT episode/movie without resetting playback progress.
     * Called from PlayerScreen after a playback error (e.g. expired signed URL) so the rebuilt
     * stream resumes at [resumePositionMs]. Does NOT auto-loop retries: PlayerScreen enforces
     * the once-per-source retry limit.
     */
    fun retryCurrentStream(resumePositionMs: Long, onStreamResolved: (() -> Unit)? = null) {
        val subject = selectedSubject ?: return
        val episode = currentEpisode
        android.util.Log.i("MovieViewModel", "retryCurrentStream: re-resolving stream at ${resumePositionMs}ms")
        isPlaybackLoading = true
        val castle = subject.id.startsWith("castle_")
        val request = if (castle) ++castleRequest else null
        if (castle) streamRefreshError = null
        viewModelScope.launch {
            try {
                val resolvedPlayInfo = if (episode != null && subject.isTvShow) {
                    repository.getPlayInfo(
                        subject.id,
                        episode.seasonNumber,
                        episode.episodeNumber,
                        resourceId = selectedResource?.resourceId
                    )
                } else {
                    // Single movie / no current episode: same call shape as selectMovieDirect
                    repository.getPlayInfo(subject.id, 0, 0, resourceId = selectedResource?.resourceId)
                }

                if (request != null && request != castleRequest) return@launch
                applyMxPlayerAudioTracks(subject)
                val quality = if (castle) selectedStream?.quality ?: defaultStreamQuality else defaultStreamQuality
                val newStream = selectStreamByPreference(resolvedPlayInfo.streamList, quality)
                if (newStream == null) {
                    if (castle) restorePlayingLanguage()
                    streamRefreshError = "Could not find a playable stream. Please try again."
                    return@launch
                }

                // Preserve resume position: do NOT reset playbackProgressMs to 0 here.
                // The media LaunchedEffect in PlayerScreen seeks to playbackProgressMs on rebuild.
                playbackProgressMs = resumePositionMs.coerceAtLeast(0L)
                selectedStream = newStream
                val isDubSelected = selectedResource?.name?.contains("dub", ignoreCase = true) == true
                selectedSubtitle = if (isDubSelected) {
                    null
                } else {
                    resolvedPlayInfo.subTitleList.find { it.language.contains("eng", ignoreCase = true) }
                        ?: resolvedPlayInfo.subTitleList.firstOrNull()
                }
                playInfo = resolvedPlayInfo
                isPlaying = true
                streamRefreshError = null
                // Notify the UI that a fresh source is ready (used to force a player rebuild
                // even when the re-resolved URL is identical to the expired one).
                onStreamResolved?.invoke()
            } catch (e: Exception) {
                if (request != null && request != castleRequest) return@launch
                if (castle) restorePlayingLanguage()
                android.util.Log.e("MovieViewModel", "retryCurrentStream failed", e)
                streamRefreshError = "Stream refresh failed. Please check your connection and try again."
                // Leave playbackProgressMs untouched so the user keeps their resume position.
            } finally {
                if (request == null || request == castleRequest) isPlaybackLoading = false
            }
        }
    }

    fun getDownloadStorageDir(context: android.content.Context): java.io.File =
        downloadsViewModel.getDownloadStorageDir(context)

    fun getEpisodeStorageDir(context: android.content.Context, safeShowName: String, safeEpisodeName: String): java.io.File =
        downloadsViewModel.getEpisodeStorageDir(context, safeShowName, safeEpisodeName)

    fun downloadShowPosterOnce(safeShowName: String, posterUrl: String, showDir: java.io.File) =
        downloadsViewModel.downloadShowPosterOnce(safeShowName, posterUrl, showDir)

    fun downloadAllSubtitles(
        targetEpDir: java.io.File,
        safeTitle: String,
        subtitles: List<SubtitleItem>
    ) = downloadsViewModel.downloadAllSubtitles(targetEpDir, safeTitle, subtitles)

    suspend fun prepareDownloadOptions(
        subject: MovieSubject,
        preselectedEpisode: Episode? = null
    ): com.example.download.DownloadOptions? =
        downloadsViewModel.prepareDownloadOptions(
            subject = subject,
            originalDetail = originalSubjectDetail,
            selectedSubject = selectedSubject,
            selectedResource = selectedResource,
            selectedSeason = selectedSeason,
            episodesList = episodesList,
            currentPlayInfo = playInfo,
            defaultStreamQuality = defaultStreamQuality,
            isAniFam = isAniFam,
            preselectedEpisode = preselectedEpisode
        )

    suspend fun resolveDownloadVariant(
        options: com.example.download.DownloadOptions,
        resourceId: String?,
        target: com.example.download.DownloadEpisode?
    ): PlayInfo = downloadsViewModel.resolveDownloadVariant(options, resourceId, target)

    fun downloadWithChoice(
        context: android.content.Context,
        subject: MovieSubject,
        choice: com.example.download.DownloadChoice
    ) = downloadsViewModel.downloadWithChoice(context, subject, choice)

    fun fetchMovieDownloadQualities(subject: MovieSubject) =
        downloadsViewModel.fetchMovieDownloadQualities(
            subject = subject,
            selectedSubject = selectedSubject,
            currentPlayInfo = playInfo,
            selectedResource = selectedResource,
            defaultStreamQuality = defaultStreamQuality,
            isAniFam = isAniFam
        )

    fun downloadMovieDirect(
        context: android.content.Context,
        subject: MovieSubject,
        targetQuality: String? = null
    ) = downloadsViewModel.downloadMovieDirect(
        context = context,
        subject = subject,
        selectedSubject = selectedSubject,
        currentPlayInfo = playInfo,
        selectedResource = selectedResource,
        selectedStream = selectedStream,
        defaultStreamQuality = defaultStreamQuality,
        isAniFam = isAniFam,
        targetQuality = targetQuality
    )

    fun downloadSingleEpisode(
        context: android.content.Context,
        subject: MovieSubject,
        episode: Episode
    ) = downloadsViewModel.downloadSingleEpisode(
        context = context,
        subject = subject,
        episode = episode,
        selectedResource = selectedResource,
        currentPlayInfo = playInfo,
        currentEpisode = currentEpisode,
        defaultStreamQuality = defaultStreamQuality,
        isAniFam = isAniFam
    )

    fun startDownload(
        context: android.content.Context,
        subject: MovieSubject,
        safeTitle: String,
        streamUrl: String,
        cookies: String = "",
        subtitles: List<SubtitleItem> = emptyList(),
        targetQuality: String? = null,
        castleAudio: com.example.data.castle.CastleAudio? = null
    ) = downloadsViewModel.startDownload(
        castleAudio = castleAudio,
        context = context,
        subject = subject,
        safeTitle = safeTitle,
        streamUrl = streamUrl,
        cookies = cookies,
        subtitles = subtitles,
        isAniFam = isAniFam,
        targetQuality = targetQuality
    )

    fun startHlsDownload(
        context: android.content.Context,
        subject: MovieSubject,
        safeTitle: String,
        m3u8Url: String,
        cookies: String = "",
        subtitles: List<SubtitleItem> = emptyList(),
        targetQuality: String? = null
    ) = downloadsViewModel.startHlsDownload(
        context = context,
        subject = subject,
        safeTitle = safeTitle,
        m3u8Url = m3u8Url,
        cookies = cookies,
        subtitles = subtitles,
        isAniFam = isAniFam,
        targetQuality = targetQuality
    )

    fun cancelInAppDownload(id: Long) = downloadsViewModel.cancelInAppDownload(id)
    fun cancelAnyDownload(context: android.content.Context, active: ActiveDownload) = downloadsViewModel.cancelAnyDownload(context, active)
    fun isInAppDownload(id: Long): Boolean = downloadsViewModel.isInAppDownload(id)
    fun isDownloadCancelled(id: Long): Boolean = downloadsViewModel.isDownloadCancelled(id)
    fun pauseInAppDownload(id: Long) = downloadsViewModel.pauseInAppDownload(id)
    fun resumeInAppDownload(id: Long) = downloadsViewModel.resumeInAppDownload(id)
    fun markDownloadReplaced(oldId: Long) = downloadsViewModel.markDownloadReplaced(oldId)

    fun downloadEpisodesBatch(
        context: android.content.Context,
        episodes: List<Episode>,
        targetQuality: String? = null,
        onProgressUpdate: ((Int, Int) -> Unit)? = null
    ) {
        val subject = selectedSubject ?: return
        downloadsViewModel.downloadEpisodesBatch(
            context = context,
            subject = subject,
            episodes = episodes,
            selectedResource = selectedResource,
            currentPlayInfo = playInfo,
            currentEpisode = currentEpisode,
            targetQuality = targetQuality,
            isAniFam = isAniFam,
            onProgressUpdate = onProgressUpdate
        )
    }
    fun selectMovieDirect() {
        val subject = selectedSubject ?: return
        if (subject.id.startsWith("tmdb_") && !isAniFam) {
            isPlaybackLoading = true
            selectedStream = null
            if (playInfo == null) {
                playInfo = PlayInfo()
            }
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
        selectedStream = null
        if (playInfo == null) {
            playInfo = PlayInfo()
        }
        val castle = subject.id.startsWith("castle_")
        val request = if (castle) ++castleRequest else null
        if (castle) streamRefreshError = null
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
                if (request != null && request != castleRequest) return@launch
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
                isPlaying = !castle || selectedStream != null
                if (castle && selectedStream == null) streamRefreshError = "Selected audio unavailable."
                playInfo = resolvedPlayInfo
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to fetch movie play info", e)
            } finally {
                if (request == null || request == castleRequest) isPlaybackLoading = false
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

    private fun restorePlayingLanguage() {
        val audio = selectedStream?.castleAudio ?: return
        val previous = selectedSubject?.resourceDetectors?.find { it.resourceId == audio.id } ?: return
        selectedResource = previous
        manualCastleResource = previous
    }

    fun selectLanguageResource(resource: com.example.data.model.ResourceDetector) {
        selectedResource = resource
        if (selectedSubject?.id?.startsWith("castle_") == true) {
            manualCastleResource = resource
            retryCurrentStream(playbackProgressMs)
            return
        }
        if ((isMxPlayer || selectedSubject?.id?.startsWith("mxplayer_") == true) && resource.resourceId.startsWith("mx_audio_")) {
            return
        }
        val originalSubject = originalSubjectDetail ?: selectedSubject ?: return
        isPlaybackLoading = true
        selectedStream = null
        if (playInfo == null) {
            playInfo = PlayInfo()
        }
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

                val previousSubs = playInfo?.subTitleList ?: emptyList()
                val resolvedPlayInfo = if (originalSubject.isTvShow) {
                    repository.getPlayInfo(activeSubjectId, seNum, epNum, resourceId = resource.resourceId)
                } else {
                    repository.getPlayInfo(activeSubjectId, 0, 0, resourceId = resource.resourceId)
                }
                val mergedSubs = (resolvedPlayInfo.subTitleList + previousSubs)
                    .filter { it.url.isNotBlank() }
                    .distinctBy { it.url.trim().lowercase() }
                val finalPlayInfo = resolvedPlayInfo.copy(subTitleList = mergedSubs)
                playInfo = finalPlayInfo
                selectedStream = selectStreamByPreference(finalPlayInfo.streamList, defaultStreamQuality)
                val isDubSelected = selectedResource?.name?.contains("dub", ignoreCase = true) == true
                selectedSubtitle = if (isDubSelected) null else (finalPlayInfo.subTitleList.find { it.language.contains("eng", ignoreCase = true) } ?: finalPlayInfo.subTitleList.firstOrNull())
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

    fun updatePlaybackProgress(positionMs: Long, durationMs: Long) =
        playerViewModel.updatePlaybackProgress(
            subject = selectedSubject,
            selectedResource = selectedResource,
            isAniFam = isAniFam,
            isCastle = isCastle,
            isMxPlayer = isMxPlayer,
            isLoggedIn = isLoggedIn,
            positionMs = positionMs,
            durationMs = durationMs
        )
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

    fun playNextEpisode() = playerViewModel.playNextEpisode(episodesList) { selectEpisode(it) }

    fun playPreviousEpisode() = playerViewModel.playPreviousEpisode(episodesList) { selectEpisode(it) }

    suspend fun resolveNextEpisodePreload(): Pair<String, String>? {
        val subject = selectedSubject ?: return null
        if (!subject.isTvShow) return null
        val cur = currentEpisode ?: return null
        val idx = episodesList.indexOfFirst {
            it.episodeNumber == cur.episodeNumber &&
                (it.seasonNumber <= 0 || cur.seasonNumber <= 0 || it.seasonNumber == cur.seasonNumber)
        }
        if (idx == -1 || idx >= episodesList.size - 1) return null
        val nextEp = episodesList[idx + 1]
        return try {
            val info = repository.getPlayInfo(
                subject.id,
                nextEp.seasonNumber,
                nextEp.episodeNumber,
                resourceId = selectedResource?.resourceId
            )
            val stream = selectStreamByPreference(info.streamList, defaultStreamQuality)
                ?: info.streamList.firstOrNull()
            val url = stream?.url?.takeIf { it.isNotBlank() && !it.contains("macdn.aoneroom.com") } ?: return null
            Pair(url, stream.cookie)
        } catch (_: Exception) {
            null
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

    suspend fun loadFilterItems(
        channelId: Int,
        genre: String,
        country: String,
        year: String,
        page: Int = 1
    ): List<MovieSubject> = withContext(Dispatchers.IO) {
        try {
            val qp = buildString {
                append("channelId=$channelId&page=$page")
                if (genre.isNotBlank() && !genre.equals("All", ignoreCase = true)) {
                    append("&genre=${java.net.URLEncoder.encode(genre, "UTF-8")}")
                }
                if (country.isNotBlank() && !country.equals("All", ignoreCase = true)) {
                    append("&country=${java.net.URLEncoder.encode(country, "UTF-8")}")
                }
                if (year.isNotBlank() && !year.equals("All", ignoreCase = true)) {
                    append("&year=${java.net.URLEncoder.encode(year, "UTF-8")}")
                }
            }
            val (code, json) = com.example.data.network.MovieBoxLocalRouter
                .getInstance(getApplication())
                .routeRequest("GET", "/filter", qp, "")
            if (code !in 200..299) return@withContext emptyList()
            val map = com.example.data.network.LocalServerJsonUtils.parseJsonToMap(json)
            val items = map["items"] as? List<Map<String, Any?>> ?: emptyList()
            parseSubjectsFromMaps(items)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun loadStaffProfile(
        staffId: String,
        fallbackName: String,
        fallbackAvatar: String
    ): com.example.data.model.StaffProfile = withContext(Dispatchers.IO) {
        try {
            val qp = "staffId=${java.net.URLEncoder.encode(staffId, "UTF-8")}"
            val (code, json) = com.example.data.network.MovieBoxLocalRouter
                .getInstance(getApplication())
                .routeRequest("GET", "/staff", qp, "")
            if (code !in 200..299) {
                return@withContext com.example.data.model.StaffProfile(staffId, fallbackName, "Actor", fallbackAvatar)
            }
            val map = com.example.data.network.LocalServerJsonUtils.parseJsonToMap(json)
            val filmography = parseSubjectsFromMaps(map["filmography"] as? List<Map<String, Any?>> ?: emptyList())
            com.example.data.model.StaffProfile(
                staffId = staffId,
                name = map["name"]?.toString()?.takeIf { it.isNotBlank() } ?: fallbackName,
                role = map["role"]?.toString()?.takeIf { it.isNotBlank() } ?: "Actor",
                avatar = map["avatar"]?.toString()?.takeIf { it.isNotBlank() } ?: fallbackAvatar,
                bio = map["bio"]?.toString() ?: "",
                filmography = filmography
            )
        } catch (_: Exception) {
            com.example.data.model.StaffProfile(staffId, fallbackName, "Actor", fallbackAvatar)
        }
    }

    suspend fun loadCollectionDetail(
        id: String,
        kind: String,
        title: String,
        fallbackBanner: String
    ): com.example.data.model.CollectionDetail = withContext(Dispatchers.IO) {
        try {
            val qp = "id=${java.net.URLEncoder.encode(id, "UTF-8")}&kind=${java.net.URLEncoder.encode(kind, "UTF-8")}&title=${java.net.URLEncoder.encode(title, "UTF-8")}"
            val (code, json) = com.example.data.network.MovieBoxLocalRouter
                .getInstance(getApplication())
                .routeRequest("GET", "/collection", qp, "")
            if (code !in 200..299) {
                return@withContext com.example.data.model.CollectionDetail(title, fallbackBanner, emptyList())
            }
            val map = com.example.data.network.LocalServerJsonUtils.parseJsonToMap(json)
            val items = parseSubjectsFromMaps(map["items"] as? List<Map<String, Any?>> ?: emptyList())
            com.example.data.model.CollectionDetail(
                title = map["title"]?.toString()?.takeIf { it.isNotBlank() } ?: title,
                bannerUrl = map["bannerUrl"]?.toString()?.takeIf { it.isNotBlank() } ?: fallbackBanner,
                items = items
            )
        } catch (_: Exception) {
            com.example.data.model.CollectionDetail(title, fallbackBanner, emptyList())
        }
    }

    private fun parseSubjectsFromMaps(rawList: List<Map<String, Any?>>): List<MovieSubject> {
        return rawList.mapNotNull { m ->
            val id = m["id"]?.toString() ?: return@mapNotNull null
            val name = m["name"]?.toString() ?: return@mapNotNull null
            val genresRaw = (m["genres"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            val dubsRaw = (m["dubs"] as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            MovieSubject(
                id = id,
                name = name,
                poster = m["poster"]?.toString() ?: "",
                description = m["description"]?.toString() ?: "",
                rating = m["rating"]?.toString(),
                year = m["year"]?.toString(),
                genres = genresRaw,
                isTvShow = m["isTvShow"] as? Boolean ?: false,
                totalSeasons = (m["totalSeasons"] as? Number)?.toInt() ?: 1,
                duration = m["duration"]?.toString(),
                dubs = dubsRaw,
                backdrop = m["backdrop"]?.toString(),
                deepLink = m["deepLink"]?.toString() ?: "",
                itemType = m["itemType"]?.toString() ?: "SUBJECT"
            )
        }
    }
}
