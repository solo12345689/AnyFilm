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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.download.DirectCheckpointStore
import com.example.download.DirectDownloadEngine
import com.example.download.DirectResult
import com.example.download.DownloadJobStore
import com.example.data.castle.CastleAudio
import com.example.download.finishCastleDownload
import com.example.download.HlsCheckpointStore
import com.example.download.HlsDownloadEngine
import com.example.download.HlsPlaylistParser
import com.example.download.OkHttpFetcher
import com.example.download.SharedPreferencesStore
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
    val posterUrl: String = "",
    val cookie: String = ""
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
    private val resumePendingIds = ConcurrentHashMap.newKeySet<Long>()
    private val inAppPartFiles = ConcurrentHashMap<Long, File>()
    private val cancelledDownloadIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    private val nextInAppDownloadId = java.util.concurrent.atomic.AtomicLong(
        // Seed past persisted row ids so restored jobs never collide with new downloads.
        System.currentTimeMillis() + 10_000L
    )
    var isDownloadScanLoaded by mutableStateOf(false)
    var playingDownloadedFile by mutableStateOf<File?>(null)
    var downloadQualitiesList by mutableStateOf<List<StreamItem>>(emptyList())
    var isFetchingDownloadQualities by mutableStateOf(false)
    var downloadQualityError by mutableStateOf<String?>(null)
    private var fetchDownloadQualitiesJob: Job? = null

    /** Durable job rows so RUNNING/PAUSED/FAILED downloads survive process death. */
    private val jobStore = DownloadJobStore(
        SharedPreferencesStore(
            application.getSharedPreferences(DownloadJobStore.PREFS_NAME, Context.MODE_PRIVATE)
        )
    )

    init {
        restorePersistedDownloadJobs()
    }

    /**
     * Re-list unfinished (RUNNING/PAUSED/FAILED) persisted jobs as PAUSED ActiveDownloads so
     * the UI offers them for resume after process death. No network work is auto-started;
     * the user resumes from the Downloads screen, which relaunches the engine with resume=true.
     * Cancelled jobs were removed from the store at cancel time, so absence == cancelled.
     */
    private fun restorePersistedDownloadJobs() {
        try {
            val resumable = jobStore.all().filter {
                it.state == "RUNNING" || it.state == "PAUSED" || it.state == "FAILED"
            }
            if (resumable.isEmpty()) return
            val restored = resumable.map { row ->
                val partFile = File(row.partFile)
                val committed = if (partFile.exists()) partFile.length() else 0L
                ActiveDownload(
                    id = row.id,
                    title = row.title,
                    progress = 0,
                    downloadedBytes = committed,
                    totalBytes = 0L,
                    status = android.app.DownloadManager.STATUS_PAUSED,
                    reason = 0,
                    url = row.url,
                    posterUrl = row.posterUrl
                )
            }
            inAppDownloads = (restored + inAppDownloads).distinctBy { it.id }
        } catch (_: Exception) {
            // Persistence restore must never block ViewModel construction.
        }
    }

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

    /** Shared UA/Referer/Cookie header map for engine-driven downloads. */
    private fun buildBaseHeaderMap(cookies: String, defaultUserAgent: String): MutableMap<String, String> =
        com.example.download.DownloadHeaders.build(cookies, defaultUserAgent)

    private fun defaultDownloadUserAgent(streamUrl: String): String =
        com.example.download.DownloadHeaders.defaultUserAgent(streamUrl)

    /**
     * Triggers Android's standard runtime storage/media permission popup once if not granted yet,
     * never opening system Settings. Downloads proceed immediately into the writable directory.
     */
    private fun ensureStorageAccess(context: Context): Boolean {
        if (prefs.downloadStorageMode == "sdcard") return true
        if (!com.example.download.DownloadStorageAccess.needsPublicStorageAccess(context)) return true
        if (!prefs.downloadStorageAccessAsked) {
            prefs.downloadStorageAccessAsked = true
            com.example.download.DownloadStorageAccess.requestPublicStorageAccess(context)
        }
        return true
    }

    // ---- Job row persistence helpers -----------------------------------------------

    private fun persistJobRow(
        downloadId: Long,
        title: String,
        url: String,
        headers: Map<String, String>,
        targetFile: File,
        partFile: File,
        kind: String,
        state: String,
        downloadedBytes: Long,
        quality: String,
        posterUrl: String,
        castleAudio: CastleAudio?
    ) {
        try {
            jobStore.upsert(
                DownloadJobStore.JobRow(
                    id = downloadId,
                    title = title,
                    url = url,
                    castleAudio = castleAudio,
                    headersJson = org.json.JSONObject(headers.toMap()).toString(),
                    targetFile = targetFile.absolutePath,
                    partFile = partFile.absolutePath,
                    kind = kind,
                    state = state,
                    downloadedBytes = downloadedBytes,
                    quality = quality,
                    posterUrl = posterUrl,
                    createdAt = jobStore.find(downloadId)?.createdAt ?: System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                )
            )
        } catch (_: Exception) {}
    }

    private fun updateJobState(downloadId: Long, state: String, downloadedBytes: Long) {
        try {
            val row = jobStore.find(downloadId) ?: return
            jobStore.upsert(row.copy(state = state, downloadedBytes = downloadedBytes, updatedAt = System.currentTimeMillis()))
        } catch (_: Exception) {}
    }

    private fun removeJobRow(downloadId: Long) {
        try { jobStore.remove(downloadId) } catch (_: Exception) {}
    }

    /** Decode the persisted header JSON back into a request header map. */
    private fun decodeHeaders(headersJson: String): Map<String, String> = try {
        val o = org.json.JSONObject(headersJson)
        val map = mutableMapOf<String, String>()
        for (key in o.keys()) map[key] = o.optString(key, "")
        map
    } catch (_: Exception) {
        emptyMap()
    }

    private fun pauseJobRow(downloadId: Long) = updateJobState(downloadId, "PAUSED", pausedBytesFor(downloadId))

    private fun pausedBytesFor(downloadId: Long): Long {
        val row = jobStore.find(downloadId) ?: return 0L
        val part = File(row.partFile)
        return if (part.exists()) part.length() else row.downloadedBytes
    }

    /** Mark a job FAILED but keep the row (and the part file) so it stays resumable. */
    private fun failJobRow(downloadId: Long, downloadedBytes: Long) =
        updateJobState(downloadId, "FAILED", downloadedBytes)

    /**
     * Cancel-time cleanup: remove the persisted row plus the part file and its checkpoint
     * sidecars (`.idx` for HLS, `.direct` for direct downloads).
     */
    private fun cleanupCancelArtifacts(partFile: File?) {
        if (partFile == null) return
        try {
            HlsCheckpointStore.delete(partFile)
        } catch (_: Exception) {}
        try {
            DirectCheckpointStore.delete(partFile)
        } catch (_: Exception) {}
        try { partFile.delete() } catch (_: Exception) {}
    }

    private fun removeInAppRow(downloadId: Long) {
        inAppDownloads = inAppDownloads.filter { it.id != downloadId }
    }

    private fun relaunchRestoredDownload(context: Context, row: DownloadJobStore.JobRow) {
        val partFile = File(row.partFile)
        inAppPartFiles[row.id] = partFile
        val headers = decodeHeaders(row.headersJson)
        if (row.kind == "hls") {
            launchHlsWork(
                context = context,
                downloadId = row.id,
                castleAudio = row.castleAudio,
                title = row.title,
                m3u8Url = row.url,
                headers = headers,
                targetFile = File(row.targetFile),
                partFile = partFile,
                posterUrl = row.posterUrl,
                quality = row.quality
            )
        } else {
            launchDirectWork(
                context = context,
                downloadId = row.id,
                castleAudio = row.castleAudio,
                title = row.title,
                url = row.url,
                headers = headers,
                targetFile = File(row.targetFile),
                partFile = partFile,
                posterUrl = row.posterUrl
            )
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

    fun getDownloadStorageDir(context: Context): File =
        com.example.download.DownloadStorageAccess.directory(context, prefs.downloadStorageMode)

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
        val effectiveResId = if (isAniFam && !repository.isCastleSubject(subjectId)) downloadResId else resourceId?.ifBlank { null }
        val primary = repository.getPlayInfo(subjectId, season, episode, quality = quality, resourceId = effectiveResId)
        if (primary.streamList.any { isUsableStreamUrl(it.url) } || effectiveResId == null || repository.isCastleSubject(subjectId)) {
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
            !repository.isCastleSubject(subject.id) &&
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

    suspend fun prepareDownloadOptions(
        subject: MovieSubject,
        originalDetail: MovieSubject?,
        selectedSubject: MovieSubject?,
        selectedResource: ResourceDetector?,
        selectedSeason: Int,
        episodesList: List<Episode>,
        currentPlayInfo: PlayInfo?,
        defaultStreamQuality: String,
        isAniFam: Boolean,
        preselectedEpisode: Episode? = null
    ): com.example.download.DownloadOptions? = withContext(Dispatchers.IO) {
        val targetSubject = resolveTargetSubjectForDownload(subject, isAniFam)
        val base = when {
            originalDetail != null && selectedSubject?.id == subject.id && originalDetail.resourceDetectors.isNotEmpty() -> originalDetail
            targetSubject.resourceDetectors.isNotEmpty() -> targetSubject
            else -> originalDetail?.takeIf { selectedSubject?.id == subject.id } ?: targetSubject
        }
        val resources = (base.resourceDetectors + listOfNotNull(
            selectedResource?.takeIf { selectedSubject?.id == subject.id && repository.isCastleSubject(subject.id) }
        )).distinctBy { it.resourceId }
        val activeResId = if (selectedSubject?.id == subject.id) selectedResource?.resourceId else null
        val resourceId = activeResId?.takeIf { id -> resources.isEmpty() || resources.any { it.resourceId == id } }
            ?: resources.firstOrNull()?.resourceId
        val isSeries = targetSubject.isTvShow
        val declaredSeasons = targetSubject.seasonList.map { it.season }.filter { it > 0 }.distinct().sorted()
        val activeSeason = preselectedEpisode?.seasonNumber
            ?: selectedSeason.takeIf { it in declaredSeasons }
            ?: declaredSeasons.firstOrNull()
            ?: 1
        val allEpisodes = linkedMapOf<String, com.example.download.DownloadEpisode>()
        if (isSeries) {
            for (seasonNumber in declaredSeasons.ifEmpty { listOf(activeSeason) }) {
                val list = if (seasonNumber == selectedSeason && episodesList.isNotEmpty() && subject.id == selectedSubject?.id) {
                    episodesList
                } else {
                    runCatching { repository.getEpisodes(targetSubject.id, seasonNumber) }.getOrDefault(emptyList())
                }
                list.forEach { ep ->
                    allEpisodes["${ep.seasonNumber}:${ep.episodeNumber}"] = com.example.download.DownloadEpisode(
                        season = ep.seasonNumber,
                        number = ep.episodeNumber,
                        title = ep.title
                    )
                }
            }
        }
        val ordered = allEpisodes.values.sortedWith(compareBy({ it.season }, { it.number }))
        val probeSeason = preselectedEpisode?.seasonNumber ?: activeSeason
        val probeNumber = preselectedEpisode?.episodeNumber
            ?: ordered.firstOrNull { it.season == activeSeason }?.number
            ?: 0

        val info = if (
            !isSeries &&
            selectedSubject?.id == subject.id &&
            !repository.isCastleSubject(subject.id) &&
            currentPlayInfo != null &&
            currentPlayInfo.streamList.any { isUsableStreamUrl(it.url) } &&
            resourceId == selectedResource?.resourceId
        ) {
            currentPlayInfo
        } else {
            runCatching {
                fetchDownloadPlayInfo(
                    subjectId = base.id,
                    season = if (isSeries) probeSeason else 0,
                    episode = if (isSeries) probeNumber else 0,
                    quality = defaultStreamQuality,
                    resourceId = resourceId,
                    isAniFam = isAniFam
                )
            }.getOrNull()
        } ?: return@withContext null

        val usable = filterDownloadableStreams(info.streamList)
        val qualities = usable.map { it.quality }
            .filter(String::isNotBlank)
            .distinctBy { it.lowercase(java.util.Locale.ROOT) }
            .sortedByDescending { com.example.download.DownloadOptionsHelper.qualityRank(it) }
        val qualitySizes = usable.associate { it.quality.lowercase(java.util.Locale.ROOT) to it.size }
        val subtitleLanguages = info.subTitleList
            .map { com.example.ui.screens.mapLanguageCodeToName(it.language.trim().ifBlank { "Track" }) }
            .filter(String::isNotBlank)
            .distinctBy { it.lowercase(java.util.Locale.ROOT) }

        if (qualities.isEmpty() && resources.isEmpty()) return@withContext null

        com.example.download.DownloadOptions(
            subjectTitle = targetSubject.name,
            poster = targetSubject.poster,
            isSeries = isSeries,
            seasons = ordered.map { it.season }.distinct().sorted(),
            episodes = ordered,
            qualities = qualities,
            qualitySizes = qualitySizes,
            audios = resources,
            subject = targetSubject,
            sourceId = base.id,
            isAniFam = isAniFam,
            selectedResourceId = resourceId,
            durationMinutes = com.example.download.DownloadOptionsHelper.parseDurationMinutes(targetSubject.duration),
            subtitleLanguages = subtitleLanguages,
            defaultQuality = defaultStreamQuality,
            preselectedSeason = activeSeason,
            preselectedEpisode = preselectedEpisode?.episodeNumber
        )
    }

    suspend fun resolveDownloadVariant(
        options: com.example.download.DownloadOptions,
        resourceId: String?,
        target: com.example.download.DownloadEpisode?
    ): PlayInfo = withContext(Dispatchers.IO) {
        val raw = fetchDownloadPlayInfo(
            subjectId = options.sourceId,
            season = if (options.isSeries) (target?.season ?: options.preselectedSeason) else 0,
            episode = if (options.isSeries) (target?.number ?: 1) else 0,
            quality = options.defaultQuality,
            resourceId = resourceId,
            isAniFam = options.isAniFam
        )
        val filteredStreams = filterDownloadableStreams(raw.streamList)
        val normalizedSubs = raw.subTitleList
            .filter { it.url.isNotBlank() }
            .map { it.copy(language = com.example.ui.screens.mapLanguageCodeToName(it.language.trim().ifBlank { "Track" })) }
        raw.copy(streamList = filteredStreams, subTitleList = normalizedSubs)
    }

    fun downloadWithChoice(
        context: Context,
        subject: MovieSubject,
        choice: com.example.download.DownloadChoice
    ) {
        if (!ensureStorageAccess(context)) return
        if (subject.isTvShow && choice.episodes.isEmpty()) {
            safeToast(context, "Select at least one episode")
            return
        }
        safeToast(context, "Download started...", Toast.LENGTH_SHORT)
        viewModelScope.launch(Dispatchers.IO) {
            if (!subject.isTvShow) {
                try {
                    val info = fetchDownloadPlayInfo(
                        subjectId = choice.sourceId,
                        season = 0,
                        episode = 0,
                        quality = choice.quality,
                        resourceId = choice.resourceId,
                        isAniFam = choice.isAniFam
                    )
                    val usable = info.streamList.filter { isUsableStreamUrl(it.url) }
                    val targetStream = com.example.download.DownloadOptionsHelper.selectStream(
                        streams = usable,
                        quality = choice.quality,
                        fallback = choice.fallback
                    ) ?: usable.firstOrNull()
                    val dlUrl = targetStream?.url?.takeIf { isUsableStreamUrl(it) }.orEmpty()
                    if (dlUrl.isEmpty()) {
                        safeToast(context, "No downloadable stream found")
                        return@launch
                    }
                    val filteredSubs = filterSelectedSubtitles(info.subTitleList, choice.subtitleLanguages)
                    startDownload(
                        context = context,
                        subject = subject,
                        safeTitle = subject.name,
                        streamUrl = dlUrl,
                        cookies = targetStream?.cookie.orEmpty(),
                        subtitles = filteredSubs,
                        isAniFam = choice.isAniFam,
                        castleAudio = targetStream?.castleAudio,
                        targetQuality = targetStream?.quality ?: choice.quality
                    )
                } catch (e: Exception) {
                    safeToast(context, "Download failed: ${e.message}")
                }
            } else {
                val safeShowName = subject.name.trim().replace(Regex("[^a-zA-Z0-9.-]"), "_")
                val showDir = File(getDownloadStorageDir(context), safeShowName)
                if (!showDir.exists()) showDir.mkdirs()
                downloadShowPosterOnce(safeShowName, subject.poster, showDir)

                for (ep in choice.episodes) {
                    try {
                        val info = fetchDownloadPlayInfo(
                            subjectId = choice.sourceId,
                            season = ep.season,
                            episode = ep.number,
                            quality = choice.quality,
                            resourceId = choice.resourceId,
                            isAniFam = choice.isAniFam
                        )
                        val usable = info.streamList.filter { isUsableStreamUrl(it.url) }
                        val targetStream = com.example.download.DownloadOptionsHelper.selectStream(
                            streams = usable,
                            quality = choice.quality,
                            fallback = choice.fallback
                        ) ?: usable.firstOrNull()
                        val dlUrl = targetStream?.url?.takeIf { isUsableStreamUrl(it) }.orEmpty()
                        if (dlUrl.isNotEmpty()) {
                            val safeTitle = "${subject.name} S${ep.season}E${ep.number.toString().padStart(2, '0')}"
                            val filteredSubs = filterSelectedSubtitles(info.subTitleList, choice.subtitleLanguages)
                            startDownload(
                                context = context,
                                subject = subject,
                                safeTitle = safeTitle,
                                streamUrl = dlUrl,
                                cookies = targetStream?.cookie.orEmpty(),
                                subtitles = filteredSubs,
                                isAniFam = choice.isAniFam,
                                castleAudio = targetStream?.castleAudio,
                                targetQuality = targetStream?.quality ?: choice.quality
                            )
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("DownloadsViewModel", "Download failed for S${ep.season}E${ep.number}", e)
                    }
                }
            }
        }
    }

    private fun filterSelectedSubtitles(
        subtitles: List<SubtitleItem>,
        selectedLanguages: Set<String>
    ): List<SubtitleItem> {
        if (selectedLanguages.isEmpty()) return emptyList()
        return subtitles
            .filter { it.url.isNotBlank() }
            .distinctBy { it.url.trim().lowercase(java.util.Locale.ROOT) }
            .filter { sub ->
                val mapped = com.example.ui.screens.mapLanguageCodeToName(sub.language.trim().ifBlank { "Track" })
                com.example.download.DownloadOptionsHelper.matchesSubtitleLanguage(mapped, selectedLanguages) ||
                    com.example.download.DownloadOptionsHelper.matchesSubtitleLanguage(sub.language, selectedLanguages)
            }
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
        if (!ensureStorageAccess(context)) return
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
                val usableSelected = selectedStream?.takeIf { !repository.isCastleSubject(subject.id) && selectedSubject?.id == subject.id && isUsableStreamUrl(it.url) }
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
                startDownload(context, subject, subject.name, dlUrl, cookies, resolvedSubs, isAniFam, targetQuality, targetStream?.castleAudio)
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
        if (!ensureStorageAccess(context)) return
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
                startDownload(context, subject, safeTitle, streamUrl, cookies, resolvedSubs, isAniFam, castleAudio = stream?.castleAudio)
            } catch (e: Exception) {
                safeToast(context, "Download failed: ${e.message}")
            }
        }
    }

    private fun finalizeDownload(
        id: Long, part: File, target: File, headers: Map<String, String>, audio: CastleAudio?
    ) {
        if (audio != null) {
            finishCastleDownload(audio, part, target, headers) { isDownloadCancelled(id) }
        } else {
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) throw java.io.IOException("Could not finalize ${target.name}")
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
        targetQuality: String? = null,
        castleAudio: CastleAudio? = null
    ) {
        if (!ensureStorageAccess(context)) return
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
            startHlsDownload(context, subject, cleanTitle, streamUrl, cookies, subtitles, isAniFam, targetQuality, castleAudio)
        } else {
            startDirectMp4Download(context, subject, cleanTitle, streamUrl, cookies, subtitles, castleAudio)
        }
    }

    fun startDirectMp4Download(
        context: Context,
        subject: MovieSubject,
        safeTitle: String,
        streamUrl: String,
        cookies: String = "",
        subtitles: List<SubtitleItem> = emptyList(),
        castleAudio: CastleAudio? = null
    ) {
        if (!ensureStorageAccess(context)) return
        val downloadId = nextInAppDownloadId.incrementAndGet()
        val safeShowName = subject.name.trim().replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val cleanTitle = safeTitle.replace(Regex("[^a-zA-Z0-9.-]"), "_") +
            (castleAudio?.let { "_${it.language ?: it.id.filter(Char::isDigit)}" } ?: "")

        val baseAnyFilmDir = getDownloadStorageDir(context)
        val showDir = File(baseAnyFilmDir, safeShowName)
        if (!showDir.exists()) showDir.mkdirs()
        val epDir = getEpisodeStorageDir(context, safeShowName, cleanTitle)
        val targetFile = File(epDir, "$cleanTitle.mp4")
        val partFile = File(epDir, "$cleanTitle.mp4.part")
        inAppPartFiles[downloadId] = partFile

        downloadShowPosterOnce(safeShowName, subject.poster, showDir)
        downloadAllSubtitles(epDir, cleanTitle, subtitles)

        val headers = buildBaseHeaderMap(cookies, defaultDownloadUserAgent(streamUrl))
        persistJobRow(
            castleAudio = castleAudio,
            downloadId = downloadId,
            title = safeTitle,
            url = streamUrl,
            headers = headers,
            targetFile = targetFile,
            partFile = partFile,
            kind = "direct",
            state = "RUNNING",
            downloadedBytes = if (partFile.exists()) partFile.length() else 0L,
            quality = "",
            posterUrl = subject.poster
        )

        launchDirectWork(
            castleAudio = castleAudio,
            context = context,
            downloadId = downloadId,
            title = safeTitle,
            url = streamUrl,
            headers = headers,
            targetFile = targetFile,
            partFile = partFile,
            posterUrl = subject.poster
        )
    }

    /**
     * Engine-driven direct MP4 transfer. Runs inside an IO coroutine; the engine blocks on
     * fetcher I/O and parks itself on pause, so the coroutine only relays UI updates.
     */
    private fun launchDirectWork(
        context: Context,
        downloadId: Long,
        title: String,
        url: String,
        headers: Map<String, String>,
        targetFile: File,
        partFile: File,
        posterUrl: String,
        castleAudio: CastleAudio?
    ) {
        var shouldRelaunch = false
        val job = viewModelScope.launch(Dispatchers.IO) {
            try {
                withContext(Dispatchers.Main) {
                    val existing = inAppDownloads.firstOrNull { it.id == downloadId }
                    inAppDownloads = inAppDownloads.filter { it.id != downloadId } + ActiveDownload(
                        id = downloadId,
                        title = title,
                        progress = existing?.progress ?: 0,
                        downloadedBytes = if (partFile.exists()) partFile.length() else (existing?.downloadedBytes ?: 0L),
                        totalBytes = existing?.totalBytes ?: 0L,
                        status = android.app.DownloadManager.STATUS_RUNNING,
                        reason = 0,
                        url = url,
                        posterUrl = posterUrl
                    )
                }
                updateJobState(downloadId, "RUNNING", if (partFile.exists()) partFile.length() else 0L)

                val engine = DirectDownloadEngine(
                    fetcher = OkHttpFetcher(connectTimeoutMs = 20_000, readTimeoutMs = 45_000),
                    maxRetries = 3,
                    retryBackoffMs = 1_000L
                )
                val resume = partFile.exists() && DirectCheckpointStore.read(partFile) != null
                var lastUiUpdateMs = 0L
                val result = engine.download(
                    url = url,
                    headers = headers,
                    partFile = partFile,
                    resume = resume,
                    isCancelled = { isDownloadCancelled(downloadId) },
                    isPaused = { pausedInAppDownloads[downloadId] == true },
                    onProgress = { progress ->
                        val now = System.currentTimeMillis()
                        if (now - lastUiUpdateMs >= 350L) {
                            lastUiUpdateMs = now
                            inAppDownloads = inAppDownloads.map {
                                if (it.id == downloadId) {
                                    it.copy(
                                        progress = progress.progressPercent,
                                        downloadedBytes = progress.downloadedBytes,
                                        totalBytes = progress.totalBytes
                                    )
                                } else it
                            }
                        }
                    }
                )

                when (result) {
                    is DirectResult.Completed -> {
                        finalizeDownload(downloadId, partFile, targetFile, headers, castleAudio)
                        removeJobRow(downloadId)
                        withContext(Dispatchers.Main) {
                            removeInAppRow(downloadId)
                            scanDownloadedFiles()
                            safeToast(context, "Download complete: $title")
                        }
                    }
                    is DirectResult.Paused -> {
                        if (resumePendingIds.remove(downloadId) && !isDownloadCancelled(downloadId)) {
                            shouldRelaunch = true
                        } else {
                            updateJobState(downloadId, "PAUSED", result.downloadedBytes)
                            withContext(Dispatchers.Main) {
                                inAppDownloads = inAppDownloads.map {
                                    if (it.id == downloadId) {
                                        it.copy(status = android.app.DownloadManager.STATUS_PAUSED, downloadedBytes = result.downloadedBytes)
                                    } else it
                                }
                            }
                        }
                    }
                    is DirectResult.Cancelled -> {
                        // User cancel already removed the row + artifacts; just drop the UI row.
                        removeJobRow(downloadId)
                        withContext(Dispatchers.Main) { removeInAppRow(downloadId) }
                    }
                    is DirectResult.Failed -> {
                        // KEEP part + checkpoint: the download stays resumable.
                        failJobRow(downloadId, result.downloadedBytes)
                        android.util.Log.e("DownloadsViewModel", "Direct download failed for $title: ${result.reason}")
                        withContext(Dispatchers.Main) {
                            inAppDownloads = inAppDownloads.map {
                                if (it.id == downloadId) {
                                    it.copy(status = android.app.DownloadManager.STATUS_FAILED, reason = 0, downloadedBytes = result.downloadedBytes)
                                } else it
                            }
                            safeToast(context, "Download failed: ${result.reason}")
                        }
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                updateJobState(downloadId, "PAUSED", pausedBytesFor(downloadId))
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.map {
                        if (it.id == downloadId) it.copy(status = android.app.DownloadManager.STATUS_PAUSED) else it
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("DownloadsViewModel", "Direct MP4 download failed for $title", e)
                failJobRow(downloadId, pausedBytesFor(downloadId))
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.map {
                        if (it.id == downloadId) it.copy(status = android.app.DownloadManager.STATUS_FAILED) else it
                    }
                    safeToast(context, "Download failed: ${e.message}")
                }
            } finally {
                inAppDownloadJobs.remove(downloadId)
                pausedInAppDownloads.remove(downloadId)
                if (shouldRelaunch && !isDownloadCancelled(downloadId)) {
                    launchDirectWork(context, downloadId, title, url, headers, targetFile, partFile, posterUrl, castleAudio)
                }
            }
        }
        inAppDownloadJobs[downloadId] = job
    }

    fun startHlsDownload(
        context: Context,
        subject: MovieSubject,
        safeTitle: String,
        m3u8Url: String,
        cookies: String = "",
        subtitles: List<SubtitleItem> = emptyList(),
        isAniFam: Boolean = prefs.isAniFam,
        targetQuality: String? = null,
        castleAudio: CastleAudio? = null
    ) {
        if (!ensureStorageAccess(context)) return
        val downloadId = nextInAppDownloadId.incrementAndGet()
        val safeShowName = subject.name.trim().replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val cleanTitle = safeTitle.replace(Regex("[^a-zA-Z0-9.-]"), "_") +
            (castleAudio?.let { "_${it.language ?: it.id.filter(Char::isDigit)}" } ?: "")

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

        val headers = buildHlsHeaderMap(m3u8Url, cookies, isAniFam)
        persistJobRow(
            castleAudio = castleAudio,
            downloadId = downloadId,
            title = safeTitle,
            url = m3u8Url,
            headers = headers,
            targetFile = targetFile,
            partFile = partFile,
            kind = "hls",
            state = "RUNNING",
            downloadedBytes = if (partFile.exists()) partFile.length() else 0L,
            quality = targetQuality ?: "",
            posterUrl = subject.poster
        )

        launchHlsWork(
            castleAudio = castleAudio,
            context = context,
            downloadId = downloadId,
            title = safeTitle,
            m3u8Url = m3u8Url,
            headers = headers,
            targetFile = targetFile,
            partFile = partFile,
            posterUrl = subject.poster,
            quality = targetQuality
        )
    }

    /** Keep the original per-host UA/Referer/Origin defaults for HLS streams. */
    private fun buildHlsHeaderMap(m3u8Url: String, cookies: String, isAniFam: Boolean): Map<String, String> {
        val isAniFamStream = isAniFam ||
                m3u8Url.contains("zokoanime", ignoreCase = true) ||
                m3u8Url.contains("dramahot", ignoreCase = true) ||
                m3u8Url.contains("anifam", ignoreCase = true) ||
                m3u8Url.contains("shiora", ignoreCase = true) ||
                m3u8Url.contains("embermeadow", ignoreCase = true) ||
                m3u8Url.contains("megaplay", ignoreCase = true) ||
                m3u8Url.contains("laggedduringcutscene", ignoreCase = true) ||
                m3u8Url.contains("anipixcdn", ignoreCase = true)

        var defaultUserAgent = com.example.download.DownloadHeaders.defaultUserAgent(m3u8Url)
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

        val headers = linkedMapOf("User-Agent" to finalUserAgent)
        if (!finalReferer.isNullOrBlank()) headers["Referer"] = finalReferer
        if (!finalOrigin.isNullOrBlank()) headers["Origin"] = finalOrigin
        if (actualCookies.isNotEmpty()) headers["Cookie"] = actualCookies.joinToString("; ")
        return headers
    }

    private fun resolveSegmentUri(mediaUrl: String, trimmed: String): String {
        val resolved = try {
            java.net.URI(mediaUrl).resolve(trimmed).toString()
        } catch (_: Exception) {
            if (trimmed.startsWith("http")) trimmed else mediaUrl.substringBeforeLast('/') + "/" + trimmed
        }
        val baseQuery = mediaUrl.substringAfter('?', "")
        return if (baseQuery.isNotEmpty() && !trimmed.startsWith("http://") && !trimmed.startsWith("https://") && !resolved.contains("?")) {
            "$resolved?$baseQuery"
        } else {
            resolved
        }
    }

    /**
     * HLS pipeline: playlist + variant selection stay here (they need streamQualityRank),
     * the byte transfer is delegated to [HlsDownloadEngine] with checkpointed resume.
     */
    private fun launchHlsWork(
        context: Context,
        downloadId: Long,
        title: String,
        m3u8Url: String,
        headers: Map<String, String>,
        targetFile: File,
        partFile: File,
        posterUrl: String,
        quality: String?,
        castleAudio: CastleAudio?
    ) {
        var shouldRelaunch = false
        val job = viewModelScope.launch(Dispatchers.IO) {
            try {
                withContext(Dispatchers.Main) {
                    val existing = inAppDownloads.firstOrNull { it.id == downloadId }
                    inAppDownloads = inAppDownloads.filter { it.id != downloadId } + ActiveDownload(
                        id = downloadId,
                        title = title,
                        progress = existing?.progress ?: 0,
                        downloadedBytes = if (partFile.exists()) partFile.length() else (existing?.downloadedBytes ?: 0L),
                        totalBytes = existing?.totalBytes ?: 0L,
                        status = android.app.DownloadManager.STATUS_RUNNING,
                        reason = 0,
                        url = m3u8Url,
                        posterUrl = posterUrl
                    )
                }
                updateJobState(downloadId, "RUNNING", if (partFile.exists()) partFile.length() else 0L)

                val fetcher = OkHttpFetcher(connectTimeoutMs = 15_000, readTimeoutMs = 30_000)

                // 1. Fetch the (master) playlist.
                val m3u8Response = fetcher.get(m3u8Url, headers)
                val m3u8Content = m3u8Response.body?.let { String(it, Charsets.UTF_8) }
                    ?: throw java.io.IOException("Empty playlist")
                val effectivePlaylistUrl = m3u8Url

                // 2. Variant selection (kept here: needs streamQualityRank).
                var mediaUrl = effectivePlaylistUrl
                var mediaContent = m3u8Content
                if (HlsPlaylistParser.isMasterPlaylist(m3u8Content)) {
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

                    val targetHeight = quality
                        ?.let { streamQualityRank(it) }
                        ?.takeIf { it >= 144 }
                    val selectedVariant = when {
                        targetHeight != null && variants.any { it.height != null } -> {
                            variants.firstOrNull { it.height == targetHeight }
                                ?: variants.filter { it.height != null }
                                    .minByOrNull { kotlin.math.abs((it.height ?: 0) - targetHeight) }
                        }
                        quality.equals("Highest", ignoreCase = true) && variants.any { it.height != null } -> {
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
                        val mediaResponse = fetcher.get(mediaUrl, headers)
                        mediaContent = mediaResponse.body?.let { String(it, Charsets.UTF_8) }
                            ?: throw java.io.IOException("Empty media playlist")
                    }
                }

                // 3. Resolve every segment to an absolute URL (base query forwarding kept).
                val segments = HlsPlaylistParser.parseSegments(mediaContent).map { resolveSegmentUri(mediaUrl, it) }
                if (segments.isEmpty()) throw java.io.IOException("No video segments found in stream")

                // 4. Transfer via the checkpointed engine. Never deletes the part file on entry.
                val engine = HlsDownloadEngine(fetcher)
                var lastUiUpdateMs = 0L
                val result = engine.download(
                    mediaPlaylistUrl = mediaUrl,
                    segmentUrls = segments,
                    headers = headers,
                    partFile = partFile,
                    startFromCheckpoint = true,
                    isCancelled = { isDownloadCancelled(downloadId) },
                    isPaused = { pausedInAppDownloads[downloadId] == true },
                    onProgress = { progress ->
                        val now = System.currentTimeMillis()
                        if (now - lastUiUpdateMs >= 350L) {
                            lastUiUpdateMs = now
                            inAppDownloads = inAppDownloads.map {
                                if (it.id == downloadId) {
                                    it.copy(
                                        progress = progress.progressPercent,
                                        downloadedBytes = progress.downloadedBytes,
                                        totalBytes = progress.totalBytes
                                    )
                                } else it
                            }
                        }
                    }
                )

                when (result) {
                    is HlsDownloadEngine.Result.Completed -> {
                        finalizeDownload(downloadId, partFile, targetFile, headers, castleAudio)
                        removeJobRow(downloadId)
                        withContext(Dispatchers.Main) {
                            removeInAppRow(downloadId)
                            scanDownloadedFiles()
                            safeToast(context, "Download complete: $title")
                        }
                    }
                    is HlsDownloadEngine.Result.Paused -> {
                        if (resumePendingIds.remove(downloadId) && !isDownloadCancelled(downloadId)) {
                            shouldRelaunch = true
                        } else {
                            updateJobState(downloadId, "PAUSED", result.downloadedBytes)
                            withContext(Dispatchers.Main) {
                                inAppDownloads = inAppDownloads.map {
                                    if (it.id == downloadId) {
                                        it.copy(status = android.app.DownloadManager.STATUS_PAUSED, downloadedBytes = result.downloadedBytes)
                                    } else it
                                }
                            }
                        }
                    }
                    is HlsDownloadEngine.Result.Cancelled -> {
                        removeJobRow(downloadId)
                        withContext(Dispatchers.Main) { removeInAppRow(downloadId) }
                    }
                    is HlsDownloadEngine.Result.Failed -> {
                        // KEEP part + checkpoint: the download stays resumable.
                        failJobRow(downloadId, result.downloadedBytes)
                        android.util.Log.e("DownloadsViewModel", "HLS download failed for $title: ${result.reason}")
                        withContext(Dispatchers.Main) {
                            inAppDownloads = inAppDownloads.map {
                                if (it.id == downloadId) {
                                    it.copy(status = android.app.DownloadManager.STATUS_FAILED, reason = 0, downloadedBytes = result.downloadedBytes)
                                } else it
                            }
                            safeToast(context, "Download failed: ${result.reason}")
                        }
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                updateJobState(downloadId, "PAUSED", pausedBytesFor(downloadId))
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.map {
                        if (it.id == downloadId) it.copy(status = android.app.DownloadManager.STATUS_PAUSED) else it
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("DownloadsViewModel", "HLS download failed for $title", e)
                failJobRow(downloadId, pausedBytesFor(downloadId))
                withContext(Dispatchers.Main) {
                    inAppDownloads = inAppDownloads.map {
                        if (it.id == downloadId) it.copy(status = android.app.DownloadManager.STATUS_FAILED) else it
                    }
                    safeToast(context, "Download failed: ${e.message}")
                }
            } finally {
                inAppDownloadJobs.remove(downloadId)
                pausedInAppDownloads.remove(downloadId)
                if (shouldRelaunch && !isDownloadCancelled(downloadId)) {
                    launchHlsWork(context, downloadId, title, m3u8Url, headers, targetFile, partFile, posterUrl, quality, castleAudio)
                }
            }
        }
        inAppDownloadJobs[downloadId] = job
    }

    fun isInAppDownload(id: Long): Boolean =
        inAppDownloadJobs.containsKey(id) || inAppDownloads.any { it.id == id }

    fun isDownloadCancelled(id: Long): Boolean = cancelledDownloadIds.contains(id)

    fun pauseInAppDownload(id: Long) {
        resumePendingIds.remove(id)
        pausedInAppDownloads[id] = true
        pauseJobRow(id)
        inAppDownloads = inAppDownloads.map {
            if (it.id == id) it.copy(status = android.app.DownloadManager.STATUS_PAUSED, reason = 0) else it
        }
    }

    fun resumeInAppDownload(id: Long) {
        pausedInAppDownloads.remove(id)
        inAppDownloads = inAppDownloads.map {
            if (it.id == id) it.copy(status = android.app.DownloadManager.STATUS_RUNNING, reason = 0) else it
        }
        val row = jobStore.find(id)
        if (inAppDownloadJobs[id] != null) {
            // If the user resumed while the previous paused coroutine is still unwinding,
            // relaunch from the checkpoint once it exits instead of flipping back to PAUSED.
            resumePendingIds.add(id)
        } else if (row != null) {
            // Restored or stopped after pause/process death: relaunch from checkpoint.
            try {
                val context = getApplication<Application>()
                relaunchRestoredDownload(context, row)
            } catch (e: Exception) {
                android.util.Log.e("DownloadsViewModel", "Failed to resume download $id", e)
            }
        }
    }

    fun markDownloadReplaced(oldId: Long) {
        cancelledDownloadIds.add(oldId)
        activeDownloads = activeDownloads.filter { it.id != oldId }
    }

    fun cancelInAppDownload(id: Long) {
        cancelledDownloadIds.add(id)
        pausedInAppDownloads.remove(id)
        resumePendingIds.remove(id)
        inAppDownloadJobs[id]?.cancel()
        inAppDownloadJobs.remove(id)
        val partFile = inAppPartFiles.remove(id)
        removeJobRow(id)
        if (partFile != null) cleanupCancelArtifacts(partFile)
        inAppDownloads = inAppDownloads.filter { it.id != id }
        activeDownloads = activeDownloads.filter { it.id != id }
    }

    fun cancelAnyDownload(context: Context, active: ActiveDownload) {
        val id = active.id
        cancelledDownloadIds.add(id)
        pausedInAppDownloads.remove(id)
        resumePendingIds.remove(id)
        inAppDownloadJobs[id]?.cancel()
        inAppDownloadJobs.remove(id)
        val partFile = inAppPartFiles.remove(id)
        removeJobRow(id)
        if (partFile != null) cleanupCancelArtifacts(partFile)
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
        if (!ensureStorageAccess(context)) return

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
                        startDownload(context, subject, safeTitle, streamUrl, cookies, resolvedSubs, isAniFam, targetQuality, stream?.castleAudio)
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
