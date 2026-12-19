package com.example.ui.viewmodel

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.HistoryEntity
import com.example.data.local.MovieDatabase
import com.example.data.model.Episode
import com.example.data.model.MovieSubject
import com.example.data.model.PlayInfo
import com.example.data.model.ResourceDetector
import com.example.data.model.StreamItem
import com.example.data.model.SubtitleItem
import com.example.data.model.W2GMessage
import com.example.data.model.W2GRoomDetail
import com.example.data.network.MovieBoxRetrofitClient
import com.example.data.preferences.PreferencesManager
import com.example.data.repository.MovieRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class PlayerViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PreferencesManager(application)
    private val database = MovieDatabase.getDatabase(application)
    private val repository = MovieRepository(
        MovieBoxRetrofitClient.getApi(prefs),
        database.movieDao(),
        prefs
    )

    var currentEpisode by mutableStateOf<Episode?>(null)
    var playInfo by mutableStateOf<PlayInfo?>(null)
    var selectedStream by mutableStateOf<StreamItem?>(null)
    var selectedSubtitle by mutableStateOf<SubtitleItem?>(null)
    var isPlaying by mutableStateOf(false)
    var playbackProgressMs by mutableStateOf(0L)
    var isPlaybackLoading by mutableStateOf(false)
    var mediaDurationMs by mutableStateOf(0L)
    var isLiveTvPlaying by mutableStateOf(false)
    var defaultStreamQuality by mutableStateOf(prefs.defaultStreamQuality)

    // Watch2Gether State
    var activeW2GRoom by mutableStateOf<W2GRoomDetail?>(null)
    var isHostingW2G by mutableStateOf(false)
    var isGuestWatchingOnOwn by mutableStateOf(false)
    val w2gMessages = mutableStateListOf<W2GMessage>()
    var w2gSlowModeRemaining by mutableStateOf(0)
    private var w2gPollingJob: Job? = null
    private var w2gSlowModeJob: Job? = null

    fun setDefaultStreamQualityPref(quality: String) {
        defaultStreamQuality = quality
        prefs.defaultStreamQuality = quality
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

    fun selectHighestQualityStream(streamList: List<StreamItem>): StreamItem? {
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

    fun updatePlaybackProgress(
        subject: MovieSubject?,
        selectedResource: ResourceDetector?,
        isAniFam: Boolean,
        isCastle: Boolean,
        isMxPlayer: Boolean,
        isLoggedIn: Boolean,
        positionMs: Long,
        durationMs: Long
    ) {
        if (isPlaybackLoading) return
        playbackProgressMs = positionMs
        mediaDurationMs = durationMs

        if (activeW2GRoom != null) return
        val targetSubject = subject ?: return

        val cleanSubjectId = targetSubject.id
            .removePrefix("anifam_")
            .removePrefix("moviebox_")
            .removePrefix("castle_")
            .removePrefix("mxplayer_")
        if (isAniFam) {
            prefs.removeDeletedAniFamAnimeId(cleanSubjectId)
        }
        val prefix = when {
            isMxPlayer || targetSubject.id.startsWith("mxplayer_") -> "mxplayer"
            isCastle -> "castle"
            isAniFam -> "anifam"
            else -> "moviebox"
        }
        val id = if (targetSubject.isTvShow) {
            val ep = currentEpisode ?: return
            "${prefix}_${cleanSubjectId}_S${ep.seasonNumber}_E${ep.episodeNumber}"
        } else {
            "${prefix}_${cleanSubjectId}"
        }

        viewModelScope.launch {
            try {
                repository.insertHistory(
                    HistoryEntity(
                        id = id,
                        subjectId = when {
                            isMxPlayer || targetSubject.id.startsWith("mxplayer_") -> "mxplayer_$cleanSubjectId"
                            isCastle -> "castle_$cleanSubjectId"
                            isAniFam -> "anifam_$cleanSubjectId"
                            else -> targetSubject.id
                        },
                        name = targetSubject.name,
                        poster = targetSubject.poster,
                        isTvShow = targetSubject.isTvShow,
                        season = if (targetSubject.isTvShow) currentEpisode?.seasonNumber ?: 1 else 0,
                        episode = if (targetSubject.isTvShow) currentEpisode?.episodeNumber ?: 1 else 0,
                        seeTime = positionMs,
                        totalTime = durationMs
                    )
                )

                if (isAniFam && isLoggedIn) {
                    val epNum = currentEpisode?.episodeNumber ?: 1
                    val numId = targetSubject.id.removePrefix("anifam_").toIntOrNull()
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
            } catch (_: Exception) {}
        }
    }

    fun playNextEpisode(episodesList: List<Episode>, onSelectEpisode: (Episode) -> Unit) {
        val current = currentEpisode ?: return
        val currentIndex = episodesList.indexOfFirst {
            it.episodeNumber == current.episodeNumber &&
                (it.seasonNumber <= 0 || current.seasonNumber <= 0 || it.seasonNumber == current.seasonNumber)
        }
        if (currentIndex != -1 && currentIndex < episodesList.size - 1) {
            onSelectEpisode(episodesList[currentIndex + 1])
        }
    }

    fun playPreviousEpisode(episodesList: List<Episode>, onSelectEpisode: (Episode) -> Unit) {
        val current = currentEpisode ?: return
        val currentIndex = episodesList.indexOfFirst {
            it.episodeNumber == current.episodeNumber &&
                (it.seasonNumber <= 0 || current.seasonNumber <= 0 || it.seasonNumber == current.seasonNumber)
        }
        if (currentIndex > 0) {
            onSelectEpisode(episodesList[currentIndex - 1])
        }
    }

    fun startW2GPolling(roomId: String, currentUserId: Int?, currentUserName: String?) {
        w2gPollingJob?.cancel()
        w2gPollingJob = viewModelScope.launch {
            while (isActive && activeW2GRoom != null) {
                delay(2000)
                try {
                    val updated = repository.getW2GRoomDetail(roomId)
                    if (updated != null) {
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
                delay(1000)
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

    fun stopW2GPollingAndClear(onCleared: () -> Unit = {}) {
        val room = activeW2GRoom ?: return
        val roomId = room.public_id
        val wasHost = isHostingW2G
        activeW2GRoom = null
        isGuestWatchingOnOwn = false
        w2gPollingJob?.cancel()
        w2gSlowModeJob?.cancel()
        w2gMessages.clear()
        playInfo = null
        onCleared()
        viewModelScope.launch {
            if (wasHost) {
                repository.endW2GRoom(roomId)
            } else {
                repository.leaveW2GRoom(roomId)
            }
        }
    }
}
