package com.example.ui.viewmodel

import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.MovieDatabase
import com.example.data.model.Episode
import com.example.data.model.MovieSubject
import com.example.data.model.PlayInfo
import com.example.data.model.ResourceDetector
import com.example.data.model.StreamItem
import com.example.data.model.SubtitleItem
import com.example.data.network.MovieBoxRetrofitClient
import com.example.data.preferences.PreferencesManager
import com.example.data.repository.MovieRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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

class DownloadsViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PreferencesManager(application)
    private val database = MovieDatabase.getDatabase(application)
    private val repository = MovieRepository(
        MovieBoxRetrofitClient.getApi(prefs),
        database.movieDao(),
        prefs
    )

    var downloadedFiles by mutableStateOf<List<File>>(emptyList())
    var activeDownloads by mutableStateOf<List<ActiveDownload>>(emptyList())
    var inAppDownloads by mutableStateOf<List<ActiveDownload>>(emptyList())
    private val inAppDownloadJobs = ConcurrentHashMap<Long, Job>()
    private val pausedInAppDownloads = ConcurrentHashMap<Long, Boolean>()
    private val inAppPartFiles = ConcurrentHashMap<Long, File>()
    private val cancelledDownloadIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    private val nextInAppDownloadId = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
    var isDownloadScanLoaded by mutableStateOf(false)
    var playingDownloadedFile by mutableStateOf<File?>(null)
    var downloadQualitiesList by mutableStateOf<List<StreamItem>>(emptyList())
    var isFetchingDownloadQualities by mutableStateOf(false)
    var downloadQualityError by mutableStateOf<String?>(null)
    private var fetchDownloadQualitiesJob: Job? = null

    var maxParallelDownloads by mutableStateOf(prefs.maxParallelDownloads)
        private set

    var maxConcurrentConnections by mutableStateOf(prefs.maxConcurrentConnections)
        private set

    var defaultDownloadQuality by mutableStateOf(prefs.defaultDownloadQuality)

    fun setParallelDownloads(value: Int) {
        val clamped = value.coerceIn(1, 10)
        maxParallelDownloads = clamped
        prefs.maxParallelDownloads = clamped
    }

    fun setConcurrentConnections(value: Int) {
        val clamped = value.coerceIn(1, 32)
        maxConcurrentConnections = clamped
        prefs.maxConcurrentConnections = clamped
    }

    fun setDefaultDownloadQualityPref(quality: String) {
        defaultDownloadQuality = quality
        prefs.defaultDownloadQuality = quality
    }

    private fun safeToast(context: Context, msg: String, duration: Int = Toast.LENGTH_SHORT) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                Toast.makeText(context, msg, duration).show()
            } catch (_: Throwable) {}
        }
    }

    fun scanDownloadedFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<Application>()
                val candidateDirs = getAllDownloadCandidateDirs(app)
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
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isDownloadScanLoaded = true
                }
            }
        }
    }

    fun getAllDownloadCandidateDirs(context: Context): List<File> {
        val dirs = mutableListOf<File>()
        dirs.add(File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES), "AnyFilm"))
        try {
            context.getExternalFilesDirs(android.os.Environment.DIRECTORY_MOVIES)?.forEach { extDir ->
                if (extDir != null) {
                    dirs.add(File(extDir, "AnyFilm"))
                }
            }
        } catch (_: Throwable) {}
        dirs.add(File(context.filesDir, "AnyFilm"))
        dirs.add(File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES), "Genga World"))
        return dirs.distinctBy { it.absolutePath }
    }

    fun getSdCardAnyFilmDir(context: Context): File? {
        return try {
            val extDirs = context.getExternalFilesDirs(android.os.Environment.DIRECTORY_MOVIES)
            if (extDirs != null && extDirs.size > 1) {
                for (i in 1 until extDirs.size) {
                    val sdRoot = extDirs[i] ?: continue
                    val state = android.os.Environment.getExternalStorageState(sdRoot)
                    if (state == android.os.Environment.MEDIA_MOUNTED) {
                        val sdDir = File(sdRoot, "AnyFilm")
                        if (sdDir.exists() || sdDir.mkdirs()) {
                            return sdDir
                        }
                    }
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    fun getDownloadStorageDir(context: Context): File {
        if (prefs.downloadStorageMode == "sdcard") {
            val sdDir = getSdCardAnyFilmDir(context)
            if (sdDir != null) {
                try {
                    val test = File(sdDir, ".test_${System.currentTimeMillis()}")
                    if (test.createNewFile()) {
                        test.delete()
                        return sdDir
                    }
                } catch (_: Throwable) {}
            }
        }

        try {
            val pubBase = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES)
            val pubDir = File(pubBase, "AnyFilm")
            if (pubDir.exists() || pubDir.mkdirs()) {
                val test = File(pubDir, ".test_${System.currentTimeMillis()}")
                if (test.createNewFile()) {
                    test.delete()
                    return pubDir
                }
            }
        } catch (_: Throwable) {}

        try {
            val appExt = context.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES)
            if (appExt != null) {
                val appDir = File(appExt, "AnyFilm")
                if (appDir.exists() || appDir.mkdirs()) {
                    return appDir
                }
            }
        } catch (_: Throwable) {}

        val internalDir = File(context.filesDir, "AnyFilm")
        if (!internalDir.exists()) internalDir.mkdirs()
        return internalDir
    }

    fun getEpisodeStorageDir(context: Context, safeShowName: String, safeEpisodeName: String): File {
        val baseDir = getDownloadStorageDir(context)
        val showDir = File(baseDir, safeShowName)
        if (!showDir.exists()) showDir.mkdirs()
        val epDir = File(showDir, safeEpisodeName)
        if (!epDir.exists()) epDir.mkdirs()
        return epDir
    }

    fun downloadShowPosterOnce(safeShowName: String, posterUrl: String, showDir: File) {
        if (posterUrl.isBlank()) return
        val showPoster = File(showDir, "poster.jpg")
        val namedPoster = File(showDir, "$safeShowName.jpg")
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
                android.util.Log.e("DownloadsViewModel", "Failed to download poster for show $safeShowName", e)
                com.example.ui.screens.PosterDownloadTracker.markFailed(safeShowName)
            }
        }
    }

    fun downloadAllSubtitles(
        targetEpDir: File,
        safeTitle: String,
        subtitles: List<SubtitleItem>
    ) {
        if (subtitles.isEmpty()) return
        if (!targetEpDir.exists()) targetEpDir.mkdirs()
        viewModelScope.launch(Dispatchers.IO) {
            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
                .followRedirects(true)
                .build()

            val uniqueSubs = mutableListOf<SubtitleItem>()
            val seenUrls = mutableSetOf<String>()

            for (sub in subtitles) {
                val cleanUrl = sub.url.trim()
                if (cleanUrl.isEmpty()) continue
                if (seenUrls.add(cleanUrl.lowercase())) {
                    uniqueSubs.add(sub.copy(url = cleanUrl))
                }
            }

            val subArray = org.json.JSONArray()
            val usedFileNames = mutableSetOf<String>()
            val jobs = mutableListOf<Job>()

            for (sub in uniqueSubs) {
                val job = launch {
                    try {
                        val ext = if (sub.url.contains(".vtt", ignoreCase = true) || sub.format.equals("vtt", ignoreCase = true)) "vtt" else "srt"
                        val displayLang = com.example.ui.screens.mapLanguageCodeToName(sub.language.trim().ifBlank { "Unknown" })
                        val safeLang = displayLang.replace(Regex("[/\\\\:*?\"<>|]"), " ").replace(Regex("\\s+"), " ").trim().ifBlank { "Track" }

                        var finalLangLabel = displayLang
                        var fileName = "$safeLang.$ext"
                        synchronized(usedFileNames) {
                            var suffix = 2
                            while (!usedFileNames.add(fileName.lowercase())) {
                                finalLangLabel = "$displayLang ($suffix)"
                                fileName = "$safeLang ($suffix).$ext"
                                suffix++
                            }
                        }

                        val subFile = File(targetEpDir, fileName)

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
                                item.put("language", finalLangLabel)
                                item.put("fileName", fileName)
                                subArray.put(item)
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("DownloadsViewModel", "Subtitle download failed for ${sub.language}: ${e.message}")
                    }
                }
                jobs.add(job)
            }

            jobs.forEach { it.join() }

            if (subArray.length() > 0) {
                try {
                    val jsonFile = File(targetEpDir, "subtitles.json")
                    jsonFile.writeText(subArray.toString())
                } catch (_: Exception) {}
            }
        }
    }

    private fun resolveBestSubtitles(
        seasonNumber: Int = 0,
        episodeNumber: Int = 0,
        primarySubs: List<SubtitleItem>,
        currentPlayInfo: PlayInfo?,
        currentEpisode: Episode?
    ): List<SubtitleItem> {
        val canMergeCurrent = currentPlayInfo?.subTitleList?.isNotEmpty() == true &&
            (currentEpisode == null || (currentEpisode.seasonNumber == seasonNumber && currentEpisode.episodeNumber == episodeNumber))
        val combined = if (canMergeCurrent) {
            primarySubs + (currentPlayInfo?.subTitleList ?: emptyList())
        } else {
            primarySubs
        }
        return combined
            .filter { it.url.isNotBlank() }
            .distinctBy { it.url.trim().lowercase() }
    }

    fun selectStreamByPreference(streamList: List<StreamItem>, preference: String): StreamItem? {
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
                    kotlin.math.abs(q - prefDigits)
                }
            }
        }
        return streamList.firstOrNull()
    }

    private fun streamQualityRank(quality: String): Int {
        val q = quality.lowercase()
        return when {
            q.contains("4k") || q.contains("2160") -> 2160
            q.contains("1080") -> 1080
            q.contains("720") -> 720
            q.contains("480") -> 480
            q.contains("360") -> 360
            else -> q.filter { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    fun filterDownloadableStreams(streamList: List<StreamItem>): List<StreamItem> {
        val usable = streamList.filter { isUsableStreamUrl(it.url) }
        val explicit = usable
            .filter { !it.quality.equals("Auto", ignoreCase = true) }
            .distinctBy { it.quality.trim().lowercase() }
            .sortedByDescending { streamQualityRank(it.quality) }
        return explicit.ifEmpty {
            usable.distinctBy { it.quality.trim().lowercase() }
        }
    }

    fun selectHighestQualityStream(streamList: List<StreamItem>): StreamItem? {
        if (streamList.isEmpty()) return null
        return streamList.maxByOrNull { stream ->
            streamQualityRank(stream.quality)
        } ?: streamList.firstOrNull()
    }

    private fun isUsableStreamUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return !lower.contains("b164fbfb4347792950bdfbfb563d39d9") &&
            !lower.contains("macdn.aoneroom.com") &&
            !lower.contains("please_update") &&
            !lower.contains("update_app")
    }

    private suspend fun resolveTargetSubjectForDownload(subject: MovieSubject, isAniFam: Boolean): MovieSubject {
        if (!subject.id.startsWith("tmdb_") || isAniFam) return subject
        val searchResults = repository.search(subject.name)
        val matched = searchResults.firstOrNull {
            it.name.equals(subject.name, ignoreCase = true)
        } ?: searchResults.firstOrNull {
            it.name.contains(subject.name, ignoreCase = true) || subject.name.contains(it.name, ignoreCase = true)
        } ?: searchResults.firstOrNull()
        if (matched != null) {
            return repository.getDetail(matched.id) ?: matched
        }
        return subject
    }

    private suspend fun fetchDownloadPlayInfo(
        subjectId: String,
        season: Int,
        episode: Int,
        quality: String,
        resourceId: String?,
        isAniFam: Boolean
    ): PlayInfo {
        val downloadResId = resourceId?.ifBlank { null } ?: "sub"
        val effectiveResId = if (isAniFam) downloadResId else resourceId?.ifBlank { null }
        val primary = repository.getPlayInfo(subjectId, season, episode, quality = quality, resourceId = effectiveResId)
        if (primary.streamList.any { isUsableStreamUrl(it.url) } || effectiveResId == null) {
            return primary
        }
        // Fallback: retry without resourceId if a specific resource/server returned no usable streams
        val fallback = repository.getPlayInfo(subjectId, season, episode, quality = quality, resourceId = null)
        return if (fallback.streamList.any { isUsableStreamUrl(it.url) }) fallback else primary
    }

    private suspend fun resolveMoviePlayInfoForDownload(
        subject: MovieSubject,
        selectedSubject: MovieSubject?,
        currentPlayInfo: PlayInfo?,
        selectedResource: ResourceDetector?,
        defaultStreamQuality: String,
        isAniFam: Boolean
    ): PlayInfo {
        val existingPlayInfo = if (
            selectedSubject?.id == subject.id &&
            currentPlayInfo != null &&
            currentPlayInfo.streamList.any { isUsableStreamUrl(it.url) }
        ) currentPlayInfo else null

        if (existingPlayInfo != null) return existingPlayInfo

        val targetSubject = resolveTargetSubjectForDownload(subject, isAniFam)
        val resId = if (selectedSubject?.id == subject.id) selectedResource?.resourceId else null
        return fetchDownloadPlayInfo(
            subjectId = targetSubject.id,
            season = 0,
            episode = 0,
            quality = defaultStreamQuality,
            resourceId = resId,
            isAniFam = isAniFam
        )
    }

    fun fetchMovieDownloadQualities(
        subject: MovieSubject,
        selectedSubject: MovieSubject?,
        currentPlayInfo: PlayInfo?,
        selectedResource: ResourceDetector?,
        defaultStreamQuality: String,
        isAniFam: Boolean
    ) {
        fetchDownloadQualitiesJob?.cancel()
        downloadQualitiesList = emptyList()
        downloadQualityError = null
        isFetchingDownloadQualities = true

        fetchDownloadQualitiesJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val playInfoResult = resolveMoviePlayInfoForDownload(
                    subject = subject,
                    selectedSubject = selectedSubject,
                    currentPlayInfo = currentPlayInfo,
                    selectedResource = selectedResource,
                    defaultStreamQuality = defaultStreamQuality,
                    isAniFam = isAniFam
                )
                val filtered = filterDownloadableStreams(playInfoResult.streamList)
                withContext(Dispatchers.Main) {
                    downloadQualitiesList = filtered
                    downloadQualityError = if (filtered.isEmpty()) "No downloadable streams found" else null
                    isFetchingDownloadQualities = false
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    downloadQualitiesList = emptyList()
                    downloadQualityError = "Failed to fetch qualities: ${e.message}"
                    isFetchingDownloadQualities = false
                }
            }
        }
    }

    fun downloadMovieDirect(
        context: Context,
        subject: MovieSubject,
        selectedSubject: MovieSubject?,
        currentPlayInfo: PlayInfo?,
        selectedResource: ResourceDetector?,
        selectedStream: StreamItem?,
        defaultStreamQuality: String,
        isAniFam: Boolean,
        targetQuality: String? = null
    ) {
        safeToast(context, "Download started...", Toast.LENGTH_SHORT)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val playInfoResult = resolveMoviePlayInfoForDownload(
                    subject = subject,
                    selectedSubject = selectedSubject,
                    currentPlayInfo = currentPlayInfo,
                    selectedResource = selectedResource,
                    defaultStreamQuality = defaultStreamQuality,
                    isAniFam = isAniFam
                )

                val usableStreams = playInfoResult.streamList.filter { isUsableStreamUrl(it.url) }
                val bestStream = selectHighestQualityStream(usableStreams)
                val usableSelected = selectedStream?.takeIf { selectedSubject?.id == subject.id && isUsableStreamUrl(it.url) }
                val targetStream = if (targetQuality != null) {
                    selectStreamByPreference(usableStreams, targetQuality) ?: bestStream
                } else if (isAniFam) {
                    usableSelected ?: bestStream
                } else {
                    bestStream ?: usableSelected
                } ?: usableStreams.firstOrNull()
                val dlUrl = targetStream?.url?.takeIf { isUsableStreamUrl(it) } ?: ""

                if (dlUrl.isEmpty()) {
                    safeToast(context, "No stream found for download")
                    return@launch
                }

                val cookies = targetStream?.cookie ?: ""
                val resolvedSubs = resolveBestSubtitles(0, 0, playInfoResult.subTitleList, currentPlayInfo, null)
                startDownload(context, subject, subject.name, dlUrl, cookies, resolvedSubs, isAniFam, targetQuality = targetQuality)
            } catch (e: Exception) {
                safeToast(context, "Download failed: ${e.message}")
            }
        }
    }

    fun downloadSingleEpisode(
        context: Context,
        subject: MovieSubject,
        episode: Episode,
        selectedResource: ResourceDetector?,
        currentPlayInfo: PlayInfo?,
        currentEpisode: Episode?,
        defaultStreamQuality: String,
        isAniFam: Boolean
    ) {
        safeToast(context, "Download started...", Toast.LENGTH_SHORT)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val targetSubject = resolveTargetSubjectForDownload(subject, isAniFam)
                val playInfoResult = fetchDownloadPlayInfo(
                    subjectId = targetSubject.id,
                    season = episode.seasonNumber,
                    episode = episode.episodeNumber,
                    quality = defaultStreamQuality,
                    resourceId = selectedResource?.resourceId,
                    isAniFam = isAniFam
                )
                val usableStreams = playInfoResult.streamList.filter { isUsableStreamUrl(it.url) }
                val stream = selectStreamByPreference(usableStreams, defaultStreamQuality)
                    ?: selectHighestQualityStream(usableStreams)
                    ?: usableStreams.firstOrNull()

                val streamUrl = stream?.url?.takeIf { isUsableStreamUrl(it) } ?: ""
                if (streamUrl.isEmpty()) {
                    safeToast(context, "No stream found for download")
                    return@launch
                }

                val safeTitle = "${subject.name} S${episode.seasonNumber}E${episode.episodeNumber.toString().padStart(2, '0')}"
                val cookies = stream?.cookie ?: ""
                val resolvedSubs = resolveBestSubtitles(episode.seasonNumber, episode.episodeNumber, playInfoResult.subTitleList, currentPlayInfo, currentEpisode)
                startDownload(context, subject, safeTitle, streamUrl, cookies, resolvedSubs, isAniFam)
            } catch (e: Exception) {
                safeToast(context, "Download failed: ${e.message}")
            }
        }
    }

    fun startDownload(
        context: Context,
        subject: MovieSubject,
        safeTitle: String,
        streamUrl: String,
        cookies: String = "",
        subtitles: List<SubtitleItem> = emptyList(),
        isAniFam: Boolean = prefs.isAniFam,
        targetQuality: String? = null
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

        if (streamUrl.contains(".mpd", ignoreCase = true)) {
            startDashDownload(context, subject, cleanTitle, streamUrl, cookies, subtitles, targetQuality = targetQuality)
        } else if (streamUrl.contains(".m3u8", ignoreCase = true) || isAniFamStream) {
            startHlsDownload(context, subject, cleanTitle, streamUrl, cookies, subtitles, isAniFam, targetQuality = targetQuality)
        } else {
            startDirectMp4Download(context, subject, cleanTitle, streamUrl, cookies, subtitles)
        }
    }

    private fun buildFastDownloadClient(): okhttp3.OkHttpClient {
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 48
            maxRequestsPerHost = 24
        }
        return okhttp3.OkHttpClient.Builder()
            .dns(com.example.data.network.AppDohDns)
            .dispatcher(dispatcher)
            .connectionPool(okhttp3.ConnectionPool(24, 5, java.util.concurrent.TimeUnit.MINUTES))
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun startDirectMp4Download(
        context: Context,
        subject: MovieSubject,
        safeTitle: String,
        streamUrl: String,
        cookies: String = "",
        subtitles: List<SubtitleItem> = emptyList()
    ) {
        val downloadId = nextInAppDownloadId.incrementAndGet()
        val safeShowName = subject.name.trim().replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val cleanTitle = safeTitle.replace(Regex("[^a-zA-Z0-9.-]"), "_")

        val baseAnyFilmDir = getDownloadStorageDir(context)
        val showDir = File(baseAnyFilmDir, safeShowName)
        if (!showDir.exists()) showDir.mkdirs()
        val epDir = getEpisodeStorageDir(context, safeShowName, cleanTitle)
        val targetFile = File(epDir, "$cleanTitle.mp4")
        val partFile = File(epDir, "$cleanTitle.mp4.part")
        inAppPartFiles[downloadId] = partFile

        downloadShowPosterOnce(safeShowName, subject.poster, showDir)
        downloadAllSubtitles(epDir, cleanTitle, subtitles)

        val job = viewModelScope.launch(Dispatchers.IO) {
            val currentJob = coroutineContext[Job]
            val client = buildFastDownloadClient()

            val headersBuilder = okhttp3.Headers.Builder()
                .add("User-Agent", "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)")
                .add("Accept", "*/*")
                .add("Accept-Encoding", "identity")
            if (cookies.isNotBlank()) {
                val actualCookies = mutableListOf<String>()
                cookies.split(";").forEach { rawPair ->
                    val pair = rawPair.trim()
                    if (pair.isNotEmpty()) {
                        val lower = pair.lowercase()
                        when {
                            lower.startsWith("user-agent=") -> headersBuilder.set("User-Agent", pair.substringAfter("=").trim())
                            lower.startsWith("referer=") -> headersBuilder.set("Referer", pair.substringAfter("=").trim())
                            lower.startsWith("origin=") -> headersBuilder.set("Origin", pair.substringAfter("=").trim())
                            else -> actualCookies.add(pair)
                        }
                    }
                }
                if (actualCookies.isNotEmpty()) headersBuilder.add("Cookie", actualCookies.joinToString("; "))
            }
            val baseHeaders = headersBuilder.build()

            var redirectedToHlsUrl: String? = null
            var redirectedToDashUrl: String? = null
            try {
                val activeItem = ActiveDownload(
                    id = downloadId,
                    title = safeTitle,
                    progress = 0,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    status = android.app.DownloadManager.STATUS_RUNNING,
                    reason = 0,
                    url = streamUrl,
                    posterUrl = subject.poster
                )
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads + activeItem
                }

                var completed = false
                var lastUiUpdateMs = 0L
                var prematureEofRetries = 0

                while (!completed && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                    while (pausedInAppDownloads[downloadId] == true && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                        kotlinx.coroutines.delay(250)
                    }
                    if (currentJob?.isActive != true || isDownloadCancelled(downloadId)) break

                    val existingBytes = if (partFile.exists()) partFile.length() else 0L
                    val reqBuilder = okhttp3.Request.Builder()
                        .url(streamUrl)
                        .headers(baseHeaders)
                    if (existingBytes > 0L) {
                        reqBuilder.header("Range", "bytes=$existingBytes-")
                    }

                    var pausedDuringStream = false
                    var retryPrematureEof = false
                    var parallelTargetUrl: String? = null
                    var parallelTotalBytes = 0L
                    client.newCall(reqBuilder.build()).execute().use { resp ->
                        if (resp.code == 416 && existingBytes > 0L) {
                            completed = true
                            return@use
                        }
                        if (!resp.isSuccessful) {
                            throw Exception("HTTP ${resp.code} downloading video")
                        }

                        val finalUrl = resp.request.url.toString()
                        val contentType = resp.header("Content-Type")?.lowercase() ?: ""
                        if (finalUrl.contains(".mpd", ignoreCase = true) ||
                            contentType.contains("dash+xml")
                        ) {
                            redirectedToDashUrl = finalUrl
                            return@use
                        }
                        if (finalUrl.contains(".m3u8", ignoreCase = true) ||
                            contentType.contains("mpegurl") ||
                            contentType.contains("m3u8")
                        ) {
                            redirectedToHlsUrl = finalUrl
                            return@use
                        }
                        if (contentType.startsWith("text/") ||
                            contentType.contains("html") ||
                            contentType.contains("json") ||
                            contentType.contains("xml")
                        ) {
                            throw Exception("Server returned non-video response ($contentType)")
                        }

                        val isPartial = resp.code == 206
                        val body = resp.body ?: throw Exception("Empty response body")
                        val contentLen = body.contentLength()
                        val startOffset = if (isPartial) existingBytes else 0L
                        val totalBytes = if (contentLen > 0L) startOffset + contentLen else 0L

                        if (totalBytes >= 4L * 1024L * 1024L &&
                            resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                        ) {
                            parallelTargetUrl = finalUrl
                            parallelTotalBytes = totalBytes
                            return@use
                        }

                        if (!isPartial && partFile.exists()) {
                            partFile.delete()
                        }
                        if (!partFile.exists()) {
                            partFile.createNewFile()
                        }

                        var downloadedBytes = startOffset
                        body.byteStream().use { input ->
                            java.io.BufferedOutputStream(java.io.FileOutputStream(partFile, isPartial), 256 * 1024).use { out ->
                                val buffer = ByteArray(256 * 1024)
                                var checkedMagic = startOffset > 0L
                                while (currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                                    if (pausedInAppDownloads[downloadId] == true) {
                                        pausedDuringStream = true
                                        break
                                    }
                                    val read = input.read(buffer)
                                    if (read == -1) {
                                        if (totalBytes > 0L && downloadedBytes < totalBytes) {
                                            if (prematureEofRetries < 5) {
                                                prematureEofRetries++
                                                retryPrematureEof = true
                                            } else {
                                                throw Exception("Download truncated at ${downloadedBytes / 1024}KB / ${totalBytes / 1024}KB")
                                            }
                                        } else {
                                            completed = true
                                        }
                                        break
                                    }
                                    if (!checkedMagic && read > 0) {
                                        checkedMagic = true
                                        val head = String(buffer, 0, minOf(read, 256), Charsets.UTF_8).trimStart()
                                        if (head.contains("<MPD", ignoreCase = true)) {
                                            redirectedToDashUrl = finalUrl
                                            break
                                        }
                                        if (head.startsWith("#EXTM3U", ignoreCase = true)) {
                                            redirectedToHlsUrl = finalUrl
                                            break
                                        }
                                        if (head.startsWith("<!DOCTYPE", ignoreCase = true) ||
                                            head.startsWith("<html", ignoreCase = true) ||
                                            head.startsWith("{")
                                        ) {
                                            throw Exception("Server returned error page instead of video")
                                        }
                                    }
                                    out.write(buffer, 0, read)
                                    downloadedBytes += read

                                    val now = System.currentTimeMillis()
                                    if (now - lastUiUpdateMs >= 350L) {
                                        lastUiUpdateMs = now
                                        val progress = if (totalBytes > 0L) {
                                            ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                        } else 0
                                        withContext(Dispatchers.Main) {
                                            inAppDownloads = inAppDownloads.map {
                                                if (it.id == downloadId) {
                                                    it.copy(
                                                        progress = progress,
                                                        downloadedBytes = downloadedBytes,
                                                        totalBytes = totalBytes
                                                    )
                                                } else it
                                            }
                                        }
                                    }
                                }
                                out.flush()
                            }
                        }
                    }

                    if (parallelTargetUrl != null && parallelTotalBytes > 0L) {
                        val pUrl = parallelTargetUrl!!
                        val pTotal = parallelTotalBytes
                        val startOffset = existingBytes.coerceAtMost(pTotal)
                        if (!partFile.exists()) partFile.createNewFile()
                        val hostLower = try { java.net.URL(pUrl).host.lowercase() } catch (_: Exception) { "" }
                        val isPacedCdn = hostLower.contains("hakunaymatata.com") && hostLower != "sacdn.hakunaymatata.com"
                        val chunkSize = if (isPacedCdn) 512L * 1024L else 1024L * 1024L
                        val workerCount = if (isPacedCdn) 10 else 8
                        val maxBufferedChunks = if (isPacedCdn) 32 else 16
                        val remainingBytes = (pTotal - startOffset).coerceAtLeast(0L)
                        val totalChunks = if (remainingBytes > 0L) ((remainingBytes + chunkSize - 1L) / chunkSize).toInt() else 0
                        val nextIdx = java.util.concurrent.atomic.AtomicInteger(0)
                        val writeIdxRef = java.util.concurrent.atomic.AtomicInteger(0)
                        val readyMap = java.util.concurrent.ConcurrentHashMap<Int, ByteArray>()
                        var downloadedBytes = startOffset
                        var checkedMagic = startOffset > 0L

                        java.io.BufferedOutputStream(java.io.FileOutputStream(partFile, startOffset > 0L), 256 * 1024).use { out ->
                            kotlinx.coroutines.coroutineScope {
                                val workers = (0 until minOf(workerCount, totalChunks.coerceAtLeast(1))).map {
                                    this.launch(Dispatchers.IO) {
                                        while (currentJob?.isActive == true && !isDownloadCancelled(downloadId) &&
                                            pausedInAppDownloads[downloadId] != true
                                        ) {
                                            while (nextIdx.get() - writeIdxRef.get() >= maxBufferedChunks &&
                                                currentJob?.isActive == true && !isDownloadCancelled(downloadId) &&
                                                pausedInAppDownloads[downloadId] != true
                                            ) {
                                                kotlinx.coroutines.delay(15)
                                            }
                                            if (currentJob?.isActive != true || isDownloadCancelled(downloadId) || pausedInAppDownloads[downloadId] == true) break
                                            val idx = nextIdx.getAndIncrement()
                                            if (idx >= totalChunks) break
                                            val s = startOffset + idx.toLong() * chunkSize
                                            val e = minOf(s + chunkSize - 1L, pTotal - 1L)
                                            var bytes: ByteArray? = null
                                            var lastErr: Exception? = null
                                            for (attempt in 1..5) {
                                                try {
                                                    val rReq = okhttp3.Request.Builder()
                                                        .url(pUrl)
                                                        .headers(baseHeaders)
                                                        .header("Range", "bytes=$s-$e")
                                                        .build()
                                                    client.newCall(rReq).execute().use { rResp ->
                                                        if (rResp.code != 206 && rResp.code != 200) {
                                                            throw Exception("HTTP ${rResp.code}")
                                                        }
                                                        bytes = rResp.body?.bytes() ?: throw Exception("Empty chunk")
                                                    }
                                                    break
                                                } catch (ex: Exception) {
                                                    lastErr = ex
                                                    if (attempt < 5) kotlinx.coroutines.delay(300L * attempt)
                                                }
                                            }
                                            readyMap[idx] = bytes ?: throw (lastErr ?: Exception("Chunk download failed"))
                                        }
                                    }
                                }
                                var writeIdx = 0
                                while (writeIdx < totalChunks && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                                    if (pausedInAppDownloads[downloadId] == true) {
                                        pausedDuringStream = true
                                        break
                                    }
                                    val bytes = readyMap.remove(writeIdx)
                                    if (bytes == null) {
                                        if (workers.all { it.isCompleted }) break
                                        kotlinx.coroutines.delay(10)
                                        continue
                                    }
                                    if (!checkedMagic && bytes.isNotEmpty()) {
                                        checkedMagic = true
                                        val head = String(bytes, 0, minOf(bytes.size, 256), Charsets.UTF_8).trimStart()
                                        if (head.contains("<MPD", ignoreCase = true)) {
                                            redirectedToDashUrl = pUrl
                                            break
                                        }
                                        if (head.startsWith("#EXTM3U", ignoreCase = true)) {
                                            redirectedToHlsUrl = pUrl
                                            break
                                        }
                                    }
                                    out.write(bytes)
                                    downloadedBytes += bytes.size
                                    writeIdx++
                                    writeIdxRef.set(writeIdx)
                                    val now = System.currentTimeMillis()
                                    if (now - lastUiUpdateMs >= 250L || writeIdx == totalChunks) {
                                        lastUiUpdateMs = now
                                        val progress = ((downloadedBytes * 100L) / pTotal).toInt().coerceIn(0, 99)
                                        withContext(Dispatchers.Main) {
                                            inAppDownloads = inAppDownloads.map {
                                                if (it.id == downloadId) {
                                                    it.copy(
                                                        progress = progress,
                                                        downloadedBytes = downloadedBytes,
                                                        totalBytes = pTotal
                                                    )
                                                } else it
                                            }
                                        }
                                    }
                                }
                                workers.forEach { it.cancel() }
                            }
                            out.flush()
                        }
                        if (!pausedDuringStream && redirectedToDashUrl == null && redirectedToHlsUrl == null && downloadedBytes >= pTotal) {
                            completed = true
                        }
                    }

                    if (redirectedToHlsUrl != null || redirectedToDashUrl != null) {
                        break
                    }
                    if (pausedDuringStream || retryPrematureEof) {
                        if (retryPrematureEof) kotlinx.coroutines.delay(500)
                        continue
                    }
                }

                val dashUrl = redirectedToDashUrl
                if (dashUrl != null && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                    if (partFile.exists()) partFile.delete()
                    withContext(Dispatchers.Main) {
                        inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                    }
                    startDashDownload(context, subject, safeTitle, dashUrl, cookies, subtitles)
                    return@launch
                }

                val hlsUrl = redirectedToHlsUrl
                if (hlsUrl != null && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                    if (partFile.exists()) partFile.delete()
                    withContext(Dispatchers.Main) {
                        inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                    }
                    startHlsDownload(context, subject, safeTitle, hlsUrl, cookies, subtitles)
                    return@launch
                }

                if (completed && currentJob?.isActive == true && !isDownloadCancelled(downloadId) && partFile.exists()) {
                    if (partFile.length() < 64L * 1024L) {
                        android.util.Log.w("DownloadsViewModel", "OkHttp produced ${partFile.length()} bytes for $streamUrl; retrying via HttpURLConnection")
                        partFile.delete()
                        downloadViaHttpUrlConnection(
                            streamUrl = streamUrl,
                            baseHeaders = baseHeaders,
                            partFile = partFile,
                            downloadId = downloadId,
                            currentJob = currentJob,
                            onProgress = { progress, downloadedBytes, totalBytes ->
                                val now = System.currentTimeMillis()
                                if (now - lastUiUpdateMs >= 350L) {
                                    lastUiUpdateMs = now
                                    withContext(Dispatchers.Main) {
                                        inAppDownloads = inAppDownloads.map {
                                            if (it.id == downloadId) {
                                                it.copy(
                                                    progress = progress,
                                                    downloadedBytes = downloadedBytes,
                                                    totalBytes = totalBytes
                                                )
                                            } else it
                                        }
                                    }
                                }
                            }
                        )
                    }
                    val actualBytes = if (partFile.exists()) partFile.length() else 0L
                    if (actualBytes < 64L * 1024L) {
                        if (partFile.exists()) partFile.delete()
                        throw Exception("Downloaded file is empty or invalid ($actualBytes bytes)")
                    }
                    if (targetFile.exists()) targetFile.delete()
                    partFile.renameTo(targetFile)
                    withContext(Dispatchers.Main) {
                        inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                        scanDownloadedFiles()
                        safeToast(context, "Download complete: $safeTitle")
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                if (partFile.exists()) partFile.delete()
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                }
            } catch (e: Exception) {
                android.util.Log.e("DownloadsViewModel", "Direct MP4 download failed for $safeTitle", e)
                if (partFile.exists()) partFile.delete()
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                    safeToast(context, "Download failed: ${e.message}")
                }
            } finally {
                inAppDownloadJobs.remove(downloadId)
                pausedInAppDownloads.remove(downloadId)
                inAppPartFiles.remove(downloadId)
            }
        }
        inAppDownloadJobs[downloadId] = job
    }

    private suspend fun downloadViaHttpUrlConnection(
        streamUrl: String,
        baseHeaders: okhttp3.Headers,
        partFile: File,
        downloadId: Long,
        currentJob: Job?,
        onProgress: suspend (progress: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ) {
        var currentUrl = streamUrl
        var redirects = 0
        var conn: java.net.HttpURLConnection? = null
        while (redirects < 5) {
            val c = (java.net.URL(currentUrl).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 45_000
                instanceFollowRedirects = false
                for (i in 0 until baseHeaders.size) {
                    setRequestProperty(baseHeaders.name(i), baseHeaders.value(i))
                }
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc.isNullOrBlank()) throw Exception("Redirect with empty Location (HTTP $code)")
                currentUrl = java.net.URL(java.net.URL(currentUrl), loc).toString()
                redirects++
                continue
            }
            conn = c
            break
        }
        val activeConn = conn ?: throw Exception("Too many redirects downloading video")
        try {
            val code = activeConn.responseCode
            if (code !in 200..299) {
                throw Exception("HTTP $code downloading video")
            }
            val contentType = activeConn.contentType?.lowercase() ?: ""
            if (contentType.startsWith("text/") ||
                contentType.contains("html") ||
                contentType.contains("json") ||
                contentType.contains("xml")
            ) {
                throw Exception("Server returned non-video response ($contentType)")
            }
            val totalBytes = activeConn.contentLengthLong.takeIf { it > 0L } ?: 0L
            if (!partFile.exists()) partFile.createNewFile()
            var downloadedBytes = 0L
            activeConn.inputStream.use { input ->
                java.io.FileOutputStream(partFile, false).use { out ->
                    val buffer = ByteArray(32 * 1024)
                    while (currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                        while (pausedInAppDownloads[downloadId] == true && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                            kotlinx.coroutines.delay(250)
                        }
                        if (currentJob?.isActive != true || isDownloadCancelled(downloadId)) break
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        downloadedBytes += read
                        val progress = if (totalBytes > 0L) {
                            ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                        } else 0
                        onProgress(progress, downloadedBytes, totalBytes)
                    }
                    out.flush()
                }
            }
        } finally {
            activeConn.disconnect()
        }
    }

    fun startDashDownload(
        context: Context,
        subject: MovieSubject,
        safeTitle: String,
        mpdUrl: String,
        cookies: String = "",
        subtitles: List<SubtitleItem> = emptyList(),
        targetQuality: String? = null
    ) {
        val downloadId = nextInAppDownloadId.incrementAndGet()
        val safeShowName = subject.name.trim().replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val cleanTitle = safeTitle.replace(Regex("[^a-zA-Z0-9.-]"), "_")

        val baseAnyFilmDir = getDownloadStorageDir(context)
        val showDir = File(baseAnyFilmDir, safeShowName)
        if (!showDir.exists()) showDir.mkdirs()
        val epDir = getEpisodeStorageDir(context, safeShowName, cleanTitle)
        val targetFile = File(epDir, "$cleanTitle.mp4")
        val partFile = File(epDir, "$cleanTitle.mp4.part")
        val videoTmpFile = File(epDir, "$cleanTitle.video.m4s.tmp")
        val audioTmpFile = File(epDir, "$cleanTitle.audio.m4s.tmp")
        inAppPartFiles[downloadId] = partFile

        downloadShowPosterOnce(safeShowName, subject.poster, showDir)
        downloadAllSubtitles(epDir, cleanTitle, subtitles)

        val job = viewModelScope.launch(Dispatchers.IO) {
            val currentJob = coroutineContext[Job]
            val client = buildFastDownloadClient()

            val headersBuilder = okhttp3.Headers.Builder()
                .add("User-Agent", "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)")
                .add("Accept", "*/*")
                .add("Accept-Encoding", "identity")
            if (cookies.isNotBlank()) {
                val actualCookies = mutableListOf<String>()
                cookies.split(";").forEach { rawPair ->
                    val pair = rawPair.trim()
                    if (pair.isNotEmpty()) {
                        val lower = pair.lowercase()
                        when {
                            lower.startsWith("user-agent=") -> headersBuilder.set("User-Agent", pair.substringAfter("=").trim())
                            lower.startsWith("referer=") -> headersBuilder.set("Referer", pair.substringAfter("=").trim())
                            lower.startsWith("origin=") -> headersBuilder.set("Origin", pair.substringAfter("=").trim())
                            else -> actualCookies.add(pair)
                        }
                    }
                }
                if (actualCookies.isNotEmpty()) headersBuilder.add("Cookie", actualCookies.joinToString("; "))
            }
            val baseHeaders = headersBuilder.build()

            try {
                val activeItem = ActiveDownload(
                    id = downloadId,
                    title = safeTitle,
                    progress = 0,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    status = android.app.DownloadManager.STATUS_RUNNING,
                    reason = 0,
                    url = mpdUrl,
                    posterUrl = subject.poster
                )
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads + activeItem
                }

                val mpdResp = client.newCall(
                    okhttp3.Request.Builder().url(mpdUrl).headers(baseHeaders).build()
                ).execute()
                val mpdXml = mpdResp.use { r ->
                    if (!r.isSuccessful) throw Exception("HTTP ${r.code} fetching MPD manifest")
                    r.body?.string() ?: throw Exception("Empty MPD manifest")
                }
                val finalMpdUrl = mpdResp.request.url.toString()

                val parsed = parseMpdManifest(mpdXml, finalMpdUrl, targetQuality)
                if (parsed.videoSegments.isEmpty() && parsed.singleFileVideoUrl != null && parsed.audioSegments.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                    }
                    startDirectMp4Download(context, subject, safeTitle, parsed.singleFileVideoUrl, cookies, subtitles)
                    return@launch
                }
                if (parsed.videoSegments.isEmpty()) {
                    throw Exception("No downloadable video segments found in MPD")
                }

                val totalSegments = parsed.videoSegments.size + parsed.audioSegments.size
                var completedSegments = 0
                var downloadedBytes = 0L
                var lastUiUpdateMs = 0L

                suspend fun downloadTrackSegments(urls: List<String>, outFile: File) {
                    if (outFile.exists()) outFile.delete()
                    outFile.createNewFile()
                    java.io.BufferedOutputStream(java.io.FileOutputStream(outFile, false), 256 * 1024).use { out ->
                        val nextIdx = java.util.concurrent.atomic.AtomicInteger(0)
                        val writeIdxRef = java.util.concurrent.atomic.AtomicInteger(0)
                        val readyMap = java.util.concurrent.ConcurrentHashMap<Int, ByteArray>()
                        kotlinx.coroutines.coroutineScope {
                            val workers = (0 until minOf(12, urls.size)).map {
                                this.launch(Dispatchers.IO) {
                                    while (currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                                        while (pausedInAppDownloads[downloadId] == true && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                                            kotlinx.coroutines.delay(250)
                                        }
                                        while (nextIdx.get() - writeIdxRef.get() >= 24 &&
                                            currentJob?.isActive == true && !isDownloadCancelled(downloadId)
                                        ) {
                                            kotlinx.coroutines.delay(15)
                                        }
                                        if (currentJob?.isActive != true || isDownloadCancelled(downloadId)) break
                                        val idx = nextIdx.getAndIncrement()
                                        if (idx >= urls.size) break
                                        val segUrl = urls[idx]
                                        var segBytes: ByteArray? = null
                                        var lastErr: Exception? = null
                                        for (attempt in 1..3) {
                                            try {
                                                client.newCall(
                                                    okhttp3.Request.Builder().url(segUrl).headers(baseHeaders).build()
                                                ).execute().use { segResp ->
                                                    if (!segResp.isSuccessful) throw Exception("HTTP ${segResp.code} segment")
                                                    segBytes = segResp.body?.bytes() ?: throw Exception("Empty segment")
                                                }
                                                break
                                            } catch (e: Exception) {
                                                lastErr = e
                                                if (attempt < 3) kotlinx.coroutines.delay(300L * attempt)
                                            }
                                        }
                                        readyMap[idx] = segBytes ?: throw (lastErr ?: Exception("Failed to download DASH segment"))
                                    }
                                }
                            }
                            var writeIdx = 0
                            while (writeIdx < urls.size && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                                val bytes = readyMap.remove(writeIdx)
                                if (bytes == null) {
                                    if (workers.all { it.isCompleted }) break
                                    kotlinx.coroutines.delay(15)
                                    continue
                                }
                                out.write(bytes)
                                downloadedBytes += bytes.size
                                completedSegments++
                                writeIdx++
                                writeIdxRef.set(writeIdx)

                                val now = System.currentTimeMillis()
                                if (now - lastUiUpdateMs >= 250L || completedSegments == totalSegments) {
                                    lastUiUpdateMs = now
                                    val progress = ((completedSegments * 94L) / totalSegments.coerceAtLeast(1)).toInt().coerceIn(0, 94)
                                    val estTotal = if (completedSegments > 0) (downloadedBytes * totalSegments) / completedSegments else 0L
                                    withContext(Dispatchers.Main) {
                                        inAppDownloads = inAppDownloads.map {
                                            if (it.id == downloadId) {
                                                it.copy(
                                                    progress = progress,
                                                    downloadedBytes = downloadedBytes,
                                                    totalBytes = estTotal
                                                )
                                            } else it
                                        }
                                    }
                                }
                            }
                            workers.forEach { it.cancel() }
                        }
                        out.flush()
                    }
                }

                downloadTrackSegments(parsed.videoSegments, videoTmpFile)
                if (parsed.audioSegments.isNotEmpty() && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                    downloadTrackSegments(parsed.audioSegments, audioTmpFile)
                }

                if (currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                    withContext(Dispatchers.Main) {
                        inAppDownloads = inAppDownloads.map {
                            if (it.id == downloadId) it.copy(progress = 96) else it
                        }
                    }
                    if (partFile.exists()) partFile.delete()
                    muxDashTracksToMp4(
                        videoFile = videoTmpFile,
                        audioFile = audioTmpFile.takeIf { parsed.audioSegments.isNotEmpty() && it.exists() && it.length() > 0L },
                        outputFile = partFile
                    )

                    val actualBytes = if (partFile.exists()) partFile.length() else 0L
                    if (actualBytes < 64L * 1024L) {
                        if (partFile.exists()) partFile.delete()
                        throw Exception("Downloaded file is empty or invalid ($actualBytes bytes)")
                    }
                    if (targetFile.exists()) targetFile.delete()
                    partFile.renameTo(targetFile)
                    withContext(Dispatchers.Main) {
                        inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                        scanDownloadedFiles()
                        safeToast(context, "Download complete: $safeTitle")
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                if (partFile.exists()) partFile.delete()
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                }
            } catch (e: Exception) {
                android.util.Log.e("DownloadsViewModel", "DASH download failed for $safeTitle", e)
                if (partFile.exists()) partFile.delete()
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                    safeToast(context, "Download failed: ${e.message}")
                }
            } finally {
                if (videoTmpFile.exists()) videoTmpFile.delete()
                if (audioTmpFile.exists()) audioTmpFile.delete()
                inAppDownloadJobs.remove(downloadId)
                pausedInAppDownloads.remove(downloadId)
                inAppPartFiles.remove(downloadId)
            }
        }
        inAppDownloadJobs[downloadId] = job
    }

    private data class ParsedDashTracks(
        val videoSegments: List<String>,
        val audioSegments: List<String>,
        val singleFileVideoUrl: String? = null
    )

    private data class DashRepCandidate(
        val id: String,
        val bandwidth: Long,
        val height: Int,
        val isVideo: Boolean,
        val isAudio: Boolean,
        val baseUrl: String,
        val segmentTemplate: org.w3c.dom.Element?,
        val segmentList: org.w3c.dom.Element?
    )

    private fun parseMpdManifest(mpdXml: String, mpdUrl: String, targetQuality: String?): ParsedDashTracks {
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        val doc = factory.newDocumentBuilder().parse(java.io.ByteArrayInputStream(mpdXml.toByteArray(Charsets.UTF_8)))
        val mpdEl = doc.documentElement
        val mpdDurationSec = parseIso8601DurationSeconds(mpdEl.getAttribute("mediaPresentationDuration"))

        fun resolveBase(parentUrl: String, container: org.w3c.dom.Element): String {
            var res = parentUrl
            val children = container.childNodes
            for (i in 0 until children.length) {
                val n = children.item(i)
                if (n is org.w3c.dom.Element && n.tagName.endsWith("BaseURL")) {
                    val txt = n.textContent?.trim().orEmpty()
                    if (txt.isNotEmpty()) {
                        res = java.net.URL(java.net.URL(res), txt).toString()
                    }
                    break
                }
            }
            return res
        }

        fun directChild(container: org.w3c.dom.Element, name: String): org.w3c.dom.Element? {
            val children = container.childNodes
            for (i in 0 until children.length) {
                val n = children.item(i)
                if (n is org.w3c.dom.Element && (n.tagName == name || n.tagName.endsWith(":$name"))) {
                    return n
                }
            }
            return null
        }

        val mpdBase = resolveBase(mpdUrl, mpdEl)
        val candidates = mutableListOf<DashRepCandidate>()
        var periodDurationSec = mpdDurationSec

        val periodNodes = mpdEl.getElementsByTagName("Period")
        if (periodNodes.length > 0) {
            val periodEl = periodNodes.item(0) as org.w3c.dom.Element
            val pDur = parseIso8601DurationSeconds(periodEl.getAttribute("duration"))
            if (pDur > 0.0) periodDurationSec = pDur
            val periodBase = resolveBase(mpdBase, periodEl)
            val periodSegTpl = directChild(periodEl, "SegmentTemplate")

            val adaptNodes = periodEl.getElementsByTagName("AdaptationSet")
            for (aIdx in 0 until adaptNodes.length) {
                val adaptEl = adaptNodes.item(aIdx) as org.w3c.dom.Element
                val adaptBase = resolveBase(periodBase, adaptEl)
                val adaptMime = adaptEl.getAttribute("mimeType").lowercase()
                val adaptContent = adaptEl.getAttribute("contentType").lowercase()
                val adaptSegTpl = directChild(adaptEl, "SegmentTemplate") ?: periodSegTpl
                val adaptSegList = directChild(adaptEl, "SegmentList")

                val repNodes = adaptEl.getElementsByTagName("Representation")
                for (rIdx in 0 until repNodes.length) {
                    val repEl = repNodes.item(rIdx) as org.w3c.dom.Element
                    val repBase = resolveBase(adaptBase, repEl)
                    val repMime = repEl.getAttribute("mimeType").lowercase().ifEmpty { adaptMime }
                    val codecs = repEl.getAttribute("codecs").lowercase().ifEmpty { adaptEl.getAttribute("codecs").lowercase() }
                    val height = repEl.getAttribute("height").toIntOrNull()
                        ?: adaptEl.getAttribute("height").toIntOrNull() ?: 0
                    val bandwidth = repEl.getAttribute("bandwidth").toLongOrNull() ?: 0L
                    val repId = repEl.getAttribute("id")

                    val isVideo = repMime.startsWith("video/") || adaptContent == "video" || height > 0 ||
                        codecs.startsWith("avc") || codecs.startsWith("hev") || codecs.startsWith("hvc") || codecs.startsWith("vp9") || codecs.startsWith("av01")
                    val isAudio = !isVideo && (repMime.startsWith("audio/") || adaptContent == "audio" ||
                        codecs.startsWith("mp4a") || codecs.startsWith("opus") || codecs.startsWith("ec-3") || codecs.startsWith("ac-3"))

                    candidates.add(
                        DashRepCandidate(
                            id = repId,
                            bandwidth = bandwidth,
                            height = height,
                            isVideo = isVideo,
                            isAudio = isAudio,
                            baseUrl = repBase,
                            segmentTemplate = directChild(repEl, "SegmentTemplate") ?: adaptSegTpl,
                            segmentList = directChild(repEl, "SegmentList") ?: adaptSegList
                        )
                    )
                }
            }
        }

        val targetHeight = targetQuality?.filter { it.isDigit() }?.toIntOrNull()
        val videoReps = candidates.filter { it.isVideo }
        val selectedVideo = if (targetHeight != null) {
            videoReps.minByOrNull { kotlin.math.abs(it.height - targetHeight) * 10_000_000L - it.bandwidth }
        } else {
            videoReps.maxByOrNull { it.height * 10_000_000L + it.bandwidth }
        }
        val selectedAudio = candidates.filter { it.isAudio }.maxByOrNull { it.bandwidth }

        fun buildSegments(rep: DashRepCandidate?): Pair<List<String>, String?> {
            if (rep == null) return emptyList<String>() to null
            val tpl = rep.segmentTemplate
            if (tpl != null) {
                val urls = mutableListOf<String>()
                val initAttr = tpl.getAttribute("initialization")
                if (initAttr.isNotEmpty()) {
                    urls.add(java.net.URL(java.net.URL(rep.baseUrl), expandDashTemplate(initAttr, rep.id, rep.bandwidth, 0L, 0L)).toString())
                }
                val mediaAttr = tpl.getAttribute("media")
                val timescale = tpl.getAttribute("timescale").toLongOrNull()?.coerceAtLeast(1L) ?: 1L
                val startNum = tpl.getAttribute("startNumber").toLongOrNull() ?: 1L
                val timeline = directChild(tpl, "SegmentTimeline")
                if (timeline != null && mediaAttr.isNotEmpty()) {
                    var currentTime = 0L
                    var currentNum = startNum
                    val sNodes = timeline.getElementsByTagName("S")
                    for (i in 0 until sNodes.length) {
                        val sEl = sNodes.item(i) as org.w3c.dom.Element
                        val tAttr = sEl.getAttribute("t").toLongOrNull()
                        if (tAttr != null) currentTime = tAttr
                        val dAttr = sEl.getAttribute("d").toLongOrNull() ?: 0L
                        val rAttr = sEl.getAttribute("r").toLongOrNull() ?: 0L
                        val repeat = rAttr.coerceAtLeast(0L)
                        for (repIdx in 0..repeat) {
                            urls.add(java.net.URL(java.net.URL(rep.baseUrl), expandDashTemplate(mediaAttr, rep.id, rep.bandwidth, currentNum, currentTime)).toString())
                            currentTime += dAttr
                            currentNum++
                        }
                    }
                    return urls to null
                }
                val segDur = tpl.getAttribute("duration").toLongOrNull() ?: 0L
                if (segDur > 0L && periodDurationSec > 0.0 && mediaAttr.isNotEmpty()) {
                    val count = kotlin.math.ceil((periodDurationSec * timescale) / segDur.toDouble()).toLong().coerceAtLeast(1L)
                    for (idx in 0 until count) {
                        val num = startNum + idx
                        val timeVal = idx * segDur
                        urls.add(java.net.URL(java.net.URL(rep.baseUrl), expandDashTemplate(mediaAttr, rep.id, rep.bandwidth, num, timeVal)).toString())
                    }
                    return urls to null
                }
            }
            val sList = rep.segmentList
            if (sList != null) {
                val urls = mutableListOf<String>()
                val initEl = directChild(sList, "Initialization")
                val initSrc = initEl?.getAttribute("sourceURL").orEmpty()
                if (initSrc.isNotEmpty()) {
                    urls.add(java.net.URL(java.net.URL(rep.baseUrl), initSrc).toString())
                }
                val segUrlNodes = sList.getElementsByTagName("SegmentURL")
                for (i in 0 until segUrlNodes.length) {
                    val el = segUrlNodes.item(i) as org.w3c.dom.Element
                    val m = el.getAttribute("media")
                    if (m.isNotEmpty()) {
                        urls.add(java.net.URL(java.net.URL(rep.baseUrl), m).toString())
                    }
                }
                return urls to null
            }
            if (rep.baseUrl != mpdUrl) {
                return emptyList<String>() to rep.baseUrl
            }
            return emptyList<String>() to null
        }

        val (vSegs, singleUrl) = buildSegments(selectedVideo)
        val (aSegs, _) = buildSegments(selectedAudio)
        return ParsedDashTracks(vSegs, aSegs, singleUrl)
    }

    private fun expandDashTemplate(template: String, repId: String, bandwidth: Long, number: Long, time: Long): String {
        var out = template
            .replace("\$RepresentationID\$", repId)
            .replace("\$Bandwidth\$", bandwidth.toString())
            .replace("\$Number\$", number.toString())
            .replace("\$Time\$", time.toString())
        val fmtRegex = Regex("""[$]Number%0(\d+)d[$]""")
        out = fmtRegex.replace(out) { m ->
            val width = m.groupValues[1].toIntOrNull() ?: 1
            String.format(java.util.Locale.US, "%0${width}d", number)
        }
        return out
    }

    private fun parseIso8601DurationSeconds(raw: String?): Double {
        if (raw.isNullOrBlank()) return 0.0
        val regex = Regex("""^PT(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?$""")
        val m = regex.find(raw.trim()) ?: return 0.0
        val h = m.groupValues[1].toDoubleOrNull() ?: 0.0
        val min = m.groupValues[2].toDoubleOrNull() ?: 0.0
        val s = m.groupValues[3].toDoubleOrNull() ?: 0.0
        return h * 3600.0 + min * 60.0 + s
    }

    private fun muxDashTracksToMp4(videoFile: File, audioFile: File?, outputFile: File) {
        val videoExtractor = android.media.MediaExtractor()
        val audioExtractor = if (audioFile != null) android.media.MediaExtractor() else null
        var muxer: android.media.MediaMuxer? = null
        var muxerStarted = false
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            var vSrcTrack = -1
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                val mime = fmt.getString(android.media.MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/")) {
                    vSrcTrack = i
                    break
                }
            }
            if (vSrcTrack == -1 && videoExtractor.trackCount > 0) vSrcTrack = 0
            if (vSrcTrack == -1) throw Exception("No video track found in DASH stream")
            videoExtractor.selectTrack(vSrcTrack)

            var aSrcTrack = -1
            if (audioExtractor != null && audioFile != null) {
                audioExtractor.setDataSource(audioFile.absolutePath)
                for (i in 0 until audioExtractor.trackCount) {
                    val fmt = audioExtractor.getTrackFormat(i)
                    val mime = fmt.getString(android.media.MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        aSrcTrack = i
                        break
                    }
                }
                if (aSrcTrack == -1 && audioExtractor.trackCount > 0) aSrcTrack = 0
                if (aSrcTrack != -1) audioExtractor.selectTrack(aSrcTrack)
            }

            muxer = android.media.MediaMuxer(outputFile.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val vMuxTrack = muxer.addTrack(videoExtractor.getTrackFormat(vSrcTrack))
            val aMuxTrack = if (audioExtractor != null && aSrcTrack != -1) {
                muxer.addTrack(audioExtractor.getTrackFormat(aSrcTrack))
            } else -1
            muxer.start()
            muxerStarted = true

            val buffer = java.nio.ByteBuffer.allocateDirect(1024 * 1024)
            val info = android.media.MediaCodec.BufferInfo()

            fun copyTrack(extractor: android.media.MediaExtractor, muxTrack: Int) {
                var lastPts = -1L
                while (true) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.offset = 0
                    info.size = size
                    val rawPts = extractor.sampleTime
                    info.presentationTimeUs = if (rawPts <= lastPts) lastPts + 1L else rawPts
                    lastPts = info.presentationTimeUs
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxTrack, buffer, info)
                    extractor.advance()
                }
            }

            copyTrack(videoExtractor, vMuxTrack)
            if (audioExtractor != null && aMuxTrack != -1) {
                copyTrack(audioExtractor, aMuxTrack)
            }
        } finally {
            try { videoExtractor.release() } catch (_: Throwable) {}
            try { audioExtractor?.release() } catch (_: Throwable) {}
            try { if (muxerStarted) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
        }
    }

    fun startHlsDownload(
        context: Context,
        subject: MovieSubject,
        safeTitle: String,
        m3u8Url: String,
        cookies: String = "",
        subtitles: List<SubtitleItem> = emptyList(),
        isAniFam: Boolean = prefs.isAniFam,
        targetQuality: String? = null
    ) {
        val downloadId = nextInAppDownloadId.incrementAndGet()
        val safeShowName = subject.name.trim().replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val cleanTitle = safeTitle.replace(Regex("[^a-zA-Z0-9.-]"), "_")

        val baseAnyFilmDir = getDownloadStorageDir(context)
        val showDir = File(baseAnyFilmDir, safeShowName)
        if (!showDir.exists()) showDir.mkdirs()

        val epDir = File(showDir, cleanTitle)
        if (!epDir.exists()) epDir.mkdirs()

        val targetFile = File(epDir, "$cleanTitle.mp4")
        val partFile = File(epDir, "$cleanTitle.mp4.part")
        inAppPartFiles[downloadId] = partFile

        downloadShowPosterOnce(safeShowName, subject.poster, showDir)
        downloadAllSubtitles(epDir, cleanTitle, subtitles)

        val job = viewModelScope.launch(Dispatchers.IO) {
            val currentJob = coroutineContext[Job]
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
            if (!finalReferer.isNullOrBlank()) headersBuilder.add("Referer", finalReferer)
            if (!finalOrigin.isNullOrBlank()) headersBuilder.add("Origin", finalOrigin)
            if (actualCookies.isNotEmpty()) headersBuilder.add("Cookie", actualCookies.joinToString("; "))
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

                val m3u8Req = okhttp3.Request.Builder().url(m3u8Url).headers(headers).build()
                val (m3u8Content, effectivePlaylistUrl) = client.newCall(m3u8Req).execute().use { resp ->
                    if (!resp.isSuccessful) throw Exception("HTTP ${resp.code} fetching playlist")
                    Pair(resp.body?.string() ?: throw Exception("Empty playlist"), resp.request.url.toString())
                }

                var mediaUrl = effectivePlaylistUrl
                var mediaContent = m3u8Content
                if (m3u8Content.contains("#EXT-X-STREAM-INF")) {
                    val lines = m3u8Content.lines()
                    data class HlsVariant(val height: Int?, val uri: String)
                    val variants = mutableListOf<HlsVariant>()
                    val resRegex = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE)
                    var i = 0
                    while (i < lines.size) {
                        val line = lines[i].trim()
                        if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                            val height = resRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
                            var j = i + 1
                            var variantUri: String? = null
                            while (j < lines.size) {
                                val nextLine = lines[j].trim()
                                if (nextLine.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) break
                                if (nextLine.isNotEmpty() && !nextLine.startsWith("#")) {
                                    variantUri = nextLine
                                    break
                                }
                                j++
                            }
                            if (variantUri != null) {
                                variants.add(HlsVariant(height, variantUri))
                            }
                            i = j
                        } else {
                            i++
                        }
                    }

                    val targetHeight = targetQuality
                        ?.let { streamQualityRank(it) }
                        ?.takeIf { it >= 144 }
                    val selectedVariant = when {
                        targetHeight != null && variants.any { it.height != null } -> {
                            variants.firstOrNull { it.height == targetHeight }
                                ?: variants.filter { it.height != null }
                                    .minByOrNull { kotlin.math.abs((it.height ?: 0) - targetHeight) }
                        }
                        targetQuality.equals("Highest", ignoreCase = true) && variants.any { it.height != null } -> {
                            variants.maxByOrNull { it.height ?: 0 }
                        }
                        else -> variants.firstOrNull()
                    }
                    val variantUri = selectedVariant?.uri ?: lines.firstOrNull { it.trim().isNotEmpty() && !it.startsWith("#") }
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

                if (segments.isEmpty()) throw Exception("No video segments found in stream")

                val initMapMatch = Regex("""#EXT-X-MAP:[^\n]*URI="([^"]+)"""", RegexOption.IGNORE_CASE).find(mediaContent)
                val initMapUrl = initMapMatch?.groupValues?.getOrNull(1)?.trim()?.let { rawInit ->
                    val resolved = try {
                        java.net.URI(mediaUrl).resolve(rawInit).toString()
                    } catch (_: Exception) {
                        if (rawInit.startsWith("http")) rawInit else mediaUrl.substringBeforeLast('/') + "/" + rawInit
                    }
                    val baseQuery = mediaUrl.substringAfter('?', "")
                    if (baseQuery.isNotEmpty() && !rawInit.startsWith("http://") && !rawInit.startsWith("https://") && !resolved.contains("?")) {
                        "$resolved?$baseQuery"
                    } else {
                        resolved
                    }
                }

                val concurrency = maxConcurrentConnections.coerceIn(1, 32)
                val totalSegments = segments.size
                if (partFile.exists()) partFile.delete()
                partFile.createNewFile()

                var succeededSegments = 0
                var failedSegments = 0
                java.io.FileOutputStream(partFile, true).use { out ->
                    var downloadedBytes = 0L
                    if (initMapUrl != null) {
                        try {
                            val initReq = okhttp3.Request.Builder().url(initMapUrl).headers(headers).build()
                            client.newCall(initReq).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    val initBytes = resp.body?.bytes()
                                    if (initBytes != null && initBytes.isNotEmpty()) {
                                        out.write(initBytes)
                                        downloadedBytes += initBytes.size
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                    }
                    for (chunk in segments.withIndex().chunked(concurrency)) {
                        while (pausedInAppDownloads[downloadId] == true && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                            kotlinx.coroutines.delay(300)
                        }
                        if (currentJob?.isActive != true || isDownloadCancelled(downloadId)) break

                        val chunkResults = chunk.map { (index, segUrl) ->
                            async(Dispatchers.IO) {
                                while (pausedInAppDownloads[downloadId] == true && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                                    kotlinx.coroutines.delay(250)
                                }
                                var segBytes: ByteArray? = null
                                var attempts = 0
                                while (attempts < 3 && segBytes == null && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                                    while (pausedInAppDownloads[downloadId] == true && currentJob?.isActive == true && !isDownloadCancelled(downloadId)) {
                                        kotlinx.coroutines.delay(250)
                                    }
                                    attempts++
                                    try {
                                        val segReq = okhttp3.Request.Builder().url(segUrl).headers(headers).build()
                                        client.newCall(segReq).execute().use { resp ->
                                            if (resp.isSuccessful) {
                                                val bytes = resp.body?.bytes()
                                                if (bytes != null && bytes.isNotEmpty()) {
                                                    segBytes = bytes
                                                }
                                            }
                                        }
                                    } catch (_: Exception) {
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
                                succeededSegments++
                            } else {
                                failedSegments++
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

                if (currentJob?.isActive == true && !isDownloadCancelled(downloadId) && partFile.exists()) {
                    if (succeededSegments == 0 || (succeededSegments * 100 / totalSegments < 80) || partFile.length() < 64L * 1024L) {
                        partFile.delete()
                        throw Exception("HLS download incomplete ($succeededSegments/$totalSegments segments downloaded)")
                    }
                    if (targetFile.exists()) targetFile.delete()
                    partFile.renameTo(targetFile)
                    withContext(Dispatchers.Main) {
                        inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                        scanDownloadedFiles()
                        safeToast(context, "Download complete: $safeTitle")
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                if (partFile.exists()) partFile.delete()
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                }
            } catch (e: Exception) {
                android.util.Log.e("DownloadsViewModel", "HLS download failed for $safeTitle", e)
                if (partFile.exists()) partFile.delete()
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.filter { it.id != downloadId }
                    safeToast(context, "Download failed: ${e.message}")
                }
            } finally {
                inAppDownloadJobs.remove(downloadId)
                pausedInAppDownloads.remove(downloadId)
                inAppPartFiles.remove(downloadId)
            }
        }
        inAppDownloadJobs[downloadId] = job
    }

    fun isInAppDownload(id: Long): Boolean =
        inAppDownloadJobs.containsKey(id) || inAppDownloads.any { it.id == id }

    fun isDownloadCancelled(id: Long): Boolean = cancelledDownloadIds.contains(id)

    fun pauseInAppDownload(id: Long) {
        pausedInAppDownloads[id] = true
        inAppDownloads = inAppDownloads.map {
            if (it.id == id) it.copy(status = android.app.DownloadManager.STATUS_PAUSED, reason = 0) else it
        }
    }

    fun resumeInAppDownload(id: Long) {
        pausedInAppDownloads.remove(id)
        inAppDownloads = inAppDownloads.map {
            if (it.id == id) it.copy(status = android.app.DownloadManager.STATUS_RUNNING, reason = 0) else it
        }
    }

    fun markDownloadReplaced(oldId: Long) {
        cancelledDownloadIds.add(oldId)
        activeDownloads = activeDownloads.filter { it.id != oldId }
    }

    fun cancelInAppDownload(id: Long) {
        cancelledDownloadIds.add(id)
        pausedInAppDownloads.remove(id)
        inAppDownloadJobs[id]?.cancel()
        inAppDownloadJobs.remove(id)
        try { inAppPartFiles.remove(id)?.delete() } catch (_: Exception) {}
        inAppDownloads = inAppDownloads.filter { it.id != id }
        activeDownloads = activeDownloads.filter { it.id != id }
    }

    fun cancelAnyDownload(context: Context, active: ActiveDownload) {
        val id = active.id
        cancelledDownloadIds.add(id)
        pausedInAppDownloads.remove(id)
        inAppDownloadJobs[id]?.cancel()
        inAppDownloadJobs.remove(id)
        try { inAppPartFiles.remove(id)?.delete() } catch (_: Exception) {}
        inAppDownloads = inAppDownloads.filter { it.id != id }
        activeDownloads = activeDownloads.filter { it.id != id }
        if (id > 0L) {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? android.app.DownloadManager
                    manager?.remove(id)
                } catch (_: Exception) {}
            }
        }
    }

    fun downloadEpisodesBatch(
        context: Context,
        subject: MovieSubject,
        episodes: List<Episode>,
        selectedResource: ResourceDetector?,
        currentPlayInfo: PlayInfo?,
        currentEpisode: Episode?,
        targetQuality: String? = null,
        isAniFam: Boolean = prefs.isAniFam,
        onProgressUpdate: ((Int, Int) -> Unit)? = null
    ) {
        if (episodes.isEmpty()) return

        safeToast(context, "Download started...", Toast.LENGTH_SHORT)
        viewModelScope.launch(Dispatchers.IO) {
            val safeShowName = subject.name.trim().replace(Regex("[^a-zA-Z0-9.-]"), "_")
            val baseDir = getDownloadStorageDir(context)
            val showDir = File(baseDir, safeShowName)
            if (!showDir.exists()) showDir.mkdirs()

            downloadShowPosterOnce(safeShowName, subject.poster, showDir)

            val targetSubject = resolveTargetSubjectForDownload(subject, isAniFam)
            var queuedCount = 0
            for (ep in episodes) {
                try {
                    val playInfoResult = fetchDownloadPlayInfo(
                        subjectId = targetSubject.id,
                        season = ep.seasonNumber,
                        episode = ep.episodeNumber,
                        quality = targetQuality ?: "1080p",
                        resourceId = selectedResource?.resourceId,
                        isAniFam = isAniFam
                    )
                    val usableStreams = playInfoResult.streamList.filter { isUsableStreamUrl(it.url) }
                    val stream = (if (targetQuality != null) selectStreamByPreference(usableStreams, targetQuality) else null)
                        ?: selectHighestQualityStream(usableStreams)
                        ?: usableStreams.firstOrNull()
                    val streamUrl = stream?.url?.takeIf { isUsableStreamUrl(it) } ?: ""
                    if (streamUrl.isNotEmpty()) {
                        val safeTitle = "${subject.name} S${ep.seasonNumber}E${ep.episodeNumber.toString().padStart(2, '0')}"
                        val cookies = stream?.cookie ?: ""
                        val resolvedSubs = resolveBestSubtitles(ep.seasonNumber, ep.episodeNumber, playInfoResult.subTitleList, currentPlayInfo, currentEpisode)
                        startDownload(context, subject, safeTitle, streamUrl, cookies, resolvedSubs, isAniFam, targetQuality = targetQuality)
                        queuedCount++
                        withContext(Dispatchers.Main) {
                            onProgressUpdate?.invoke(queuedCount, episodes.size)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("DownloadsViewModel", "Batch download failed for ep: ${ep.episodeNumber}", e)
                }
            }
        }
    }
}
