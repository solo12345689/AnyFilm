package com.example.music

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.example.data.local.MovieDatabase
import com.example.data.local.MusicHistoryEntity
import com.example.data.local.MusicLikedTrackEntity
import com.example.data.local.MusicPlaylistEntity
import com.example.data.local.MusicPlaylistTrackEntity
import com.example.data.model.MusicLyrics
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.data.network.GaanaNetworkClient
import com.example.data.network.JioSaavnNetworkClient
import com.example.data.network.KaraMoeNetworkClient
import com.example.data.network.LrcLibClient
import com.example.data.network.YtMusicNetworkClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class RepeatMode { OFF, ALL, ONE }

object MusicPlayerController {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var appContext: Context? = null
    private var exoPlayer: ExoPlayer? = null
    private var mediaControllerStarted = false
    private var progressJob: Job? = null
    private var resolveJob: Job? = null

    private val _currentTrack = MutableStateFlow<MusicTrack?>(null)
    val currentTrack: StateFlow<MusicTrack?> = _currentTrack.asStateFlow()

    private val _queue = MutableStateFlow<List<MusicTrack>>(emptyList())
    val queue: StateFlow<List<MusicTrack>> = _queue.asStateFlow()

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _playingFromLabel = MutableStateFlow("Music")
    val playingFromLabel: StateFlow<String> = _playingFromLabel.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _shuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(RepeatMode.OFF)
    val repeatMode: StateFlow<RepeatMode> = _repeatMode.asStateFlow()

    private val _lyrics = MutableStateFlow<MusicLyrics?>(null)
    val lyrics: StateFlow<MusicLyrics?> = _lyrics.asStateFlow()

    private val _isLyricsLoading = MutableStateFlow(false)
    val isLyricsLoading: StateFlow<Boolean> = _isLyricsLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun getOrCreatePlayer(context: Context): ExoPlayer = ensurePlayer(context)

    private fun ensureMediaSessionBound(context: Context) {
        if (mediaControllerStarted) return
        mediaControllerStarted = true
        try {
            val sessionToken = SessionToken(context.applicationContext, ComponentName(context.applicationContext, MusicPlaybackService::class.java))
            val future = MediaController.Builder(context.applicationContext, sessionToken).buildAsync()
            future.addListener({
                try {
                    future.get()
                } catch (_: Exception) {
                    mediaControllerStarted = false
                }
            }, MoreExecutors.directExecutor())
        } catch (_: Exception) {
            mediaControllerStarted = false
        }
    }

    private fun ensurePlayer(context: Context): ExoPlayer {
        appContext = context.applicationContext
        ensureMediaSessionBound(context.applicationContext)
        exoPlayer?.let { return it }

        val dataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
            .setAllowCrossProtocolRedirects(true)

        return ExoPlayer.Builder(context.applicationContext)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .also { player ->
                player.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(playing: Boolean) {
                        _isPlaying.value = playing
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        _isBuffering.value = playbackState == Player.STATE_BUFFERING
                        if (playbackState == Player.STATE_READY && player.duration > 0) {
                            _durationMs.value = player.duration
                        }
                        if (playbackState == Player.STATE_ENDED) {
                            handleTrackEnded()
                        }
                    }
                })
                exoPlayer = player
                startProgressLoop()
            }
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                exoPlayer?.let { p ->
                    _positionMs.value = p.currentPosition.coerceAtLeast(0L)
                    if (p.duration > 0) _durationMs.value = p.duration
                }
                delay(400)
            }
        }
    }

    fun playTrack(
        context: Context,
        track: MusicTrack,
        queueList: List<MusicTrack> = listOf(track),
        fromLabel: String = "${track.title} Radio"
    ) {
        val ctx = context.applicationContext
        ensurePlayer(ctx)
        val normalizedQueue = if (queueList.any { it.id == track.id }) queueList else listOf(track) + queueList
        val idx = normalizedQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        _queue.value = normalizedQueue
        _currentIndex.value = idx
        _playingFromLabel.value = fromLabel
        startPlayingIndex(ctx, idx)
    }

    fun addToQueue(track: MusicTrack) {
        val list = _queue.value.toMutableList()
        if (list.none { it.id == track.id }) {
            list.add(track)
            _queue.value = list
        }
    }

    fun playNext(context: Context, track: MusicTrack) {
        if (_currentTrack.value == null) {
            playTrack(context, track)
            return
        }
        val list = _queue.value.toMutableList()
        list.removeAll { it.id == track.id }
        val insertAt = (_currentIndex.value + 1).coerceAtMost(list.size)
        list.add(insertAt, track)
        _queue.value = list
    }

    private fun startPlayingIndex(context: Context, index: Int) {
        val list = _queue.value
        if (index !in list.indices) return
        val track = list[index]
        _currentIndex.value = index
        _currentTrack.value = track
        _positionMs.value = 0L
        _durationMs.value = track.durationSec * 1000L
        _errorMessage.value = null
        _isBuffering.value = true

        resolveJob?.cancel()
        resolveJob = scope.launch {
            // Record listening history in Room
            launch(Dispatchers.IO) {
                try {
                    MovieDatabase.getDatabase(context).musicDao().recordHistory(
                        MusicHistoryEntity(
                            trackId = "${track.source.id}_${track.id}",
                            source = track.source.id,
                            title = track.title,
                            artist = track.artist,
                            album = track.album,
                            artworkUrl = track.artworkUrl,
                            durationSec = track.durationSec
                        )
                    )
                } catch (_: Exception) {
                }
            }

            // Fetch lyrics in parallel (LRCLIB primary, native fallback)
            launch { loadLyricsForTrack(track) }

            // Auto-populate Up Next if queue only has 1 track
            if (_queue.value.size <= 1) {
                launch {
                    val related = when (track.source) {
                        MusicSource.YTMUSIC -> YtMusicNetworkClient.getUpNextAndLyricsId(track.id).first
                        MusicSource.JIOSAAVN -> JioSaavnNetworkClient.getUpNext(track.id)
                        else -> emptyList()
                    }
                    if (related.isNotEmpty() && _currentTrack.value?.id == track.id) {
                        val merged = (_queue.value + related).distinctBy { it.id }
                        _queue.value = merged
                    }
                }
            }

            val streamUrl = resolveStreamWithFallback(track)

            if (streamUrl.isNullOrBlank()) {
                _isBuffering.value = false
                _errorMessage.value = "Unable to load audio stream for ${track.title}"
                return@launch
            }

            val player = ensurePlayer(context)
            val metadataBuilder = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setAlbumTitle(track.album.ifBlank { _playingFromLabel.value })
            if (track.artworkUrl.isNotBlank()) {
                metadataBuilder.setArtworkUri(Uri.parse(track.artworkUrl))
            }
            val mediaItem = MediaItem.Builder()
                .setUri(streamUrl)
                .setMediaId("${track.source.id}_${track.id}")
                .setMediaMetadata(metadataBuilder.build())
                .build()
            player.setMediaItem(mediaItem)
            player.prepare()
            player.playWhenReady = true
        }
    }

    private suspend fun resolveStreamWithFallback(track: MusicTrack): String? {
        track.streamUrl?.takeIf { it.isNotBlank() }?.let { return it }

        val primary = when (track.source) {
            MusicSource.YTMUSIC -> YtMusicNetworkClient.resolveStreamUrl(track.id)
            MusicSource.JIOSAAVN -> JioSaavnNetworkClient.resolveStreamUrl(track.id)
            MusicSource.GAANA -> GaanaNetworkClient.resolveStreamUrl(track.id)
            MusicSource.KARAMOE -> KaraMoeNetworkClient.resolveStreamUrl(track.id)
        }
        if (!primary.isNullOrBlank()) return primary

        // Cross-provider fallback so mixed-provider playlists & history always play
        val query = "${track.title} ${track.artist.substringBefore("•").substringBefore(",")}".trim()
        if (query.isBlank()) return null

        if (track.source != MusicSource.JIOSAAVN) {
            val jioHit = JioSaavnNetworkClient.searchSongs(query, limit = 3).firstOrNull { !it.streamUrl.isNullOrBlank() }
            if (jioHit?.streamUrl != null) return jioHit.streamUrl
        }
        if (track.source != MusicSource.YTMUSIC) {
            val (ytHits, _) = YtMusicNetworkClient.search(query)
            val ytFirst = ytHits.firstOrNull()
            if (ytFirst != null) {
                YtMusicNetworkClient.resolveStreamUrl(ytFirst.id)?.let { return it }
            }
        }
        return null
    }

    private suspend fun loadLyricsForTrack(track: MusicTrack) {
        _isLyricsLoading.value = true
        _lyrics.value = null
        var result = LrcLibClient.fetchLyrics(track.title, track.artist)
        if (result == null) {
            result = when (track.source) {
                MusicSource.JIOSAAVN -> track.lyricsId?.let { JioSaavnNetworkClient.getLyrics(it) }
                MusicSource.YTMUSIC -> {
                    val lyricsId = YtMusicNetworkClient.getUpNextAndLyricsId(track.id).second
                    lyricsId?.let { YtMusicNetworkClient.getLyrics(it) }
                }
                else -> null
            }
        }
        if (_currentTrack.value?.id == track.id) {
            _lyrics.value = result
            _isLyricsLoading.value = false
        }
    }

    fun togglePlayPause(context: Context) {
        val player = exoPlayer ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            player.play()
        }
    }

    fun seekTo(ms: Long) {
        exoPlayer?.seekTo(ms.coerceAtLeast(0L))
        _positionMs.value = ms.coerceAtLeast(0L)
    }

    fun seekBy(deltaMs: Long) {
        val p = exoPlayer ?: return
        val target = (p.currentPosition + deltaMs).coerceIn(0L, p.duration.coerceAtLeast(0L))
        p.seekTo(target)
        _positionMs.value = target
    }

    fun skipNext(context: Context) {
        val list = _queue.value
        if (list.isEmpty()) return
        val nextIndex = if (_shuffleEnabled.value && list.size > 1) {
            (list.indices - _currentIndex.value).random()
        } else {
            val next = _currentIndex.value + 1
            if (next < list.size) next else if (_repeatMode.value == RepeatMode.ALL) 0 else return
        }
        startPlayingIndex(context, nextIndex)
    }

    fun skipPrevious(context: Context) {
        val p = exoPlayer
        if (p != null && p.currentPosition > 3_000L) {
            p.seekTo(0L)
            return
        }
        val prev = (_currentIndex.value - 1).coerceAtLeast(0)
        startPlayingIndex(context, prev)
    }

    private fun handleTrackEnded() {
        val ctx = appContext ?: return
        when (_repeatMode.value) {
            RepeatMode.ONE -> {
                exoPlayer?.seekTo(0L)
                exoPlayer?.play()
            }
            RepeatMode.ALL -> skipNext(ctx)
            RepeatMode.OFF -> {
                if (_currentIndex.value + 1 < _queue.value.size) {
                    skipNext(ctx)
                } else {
                    _isPlaying.value = false
                }
            }
        }
    }

    fun toggleShuffle() {
        _shuffleEnabled.value = !_shuffleEnabled.value
    }

    fun cycleRepeatMode() {
        _repeatMode.value = when (_repeatMode.value) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
    }

    fun stop(context: Context) {
        resolveJob?.cancel()
        exoPlayer?.pause()
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        _isPlaying.value = false
        _isBuffering.value = false
        _currentTrack.value = null
    }

    fun toggleLike(context: Context, track: MusicTrack, currentlyLiked: Boolean) {
        scope.launch(Dispatchers.IO) {
            val dao = MovieDatabase.getDatabase(context).musicDao()
            val dbId = "${track.source.id}_${track.id}"
            if (currentlyLiked) {
                dao.unlikeTrack(dbId)
            } else {
                dao.likeTrack(
                    MusicLikedTrackEntity(
                        trackId = dbId,
                        source = track.source.id,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        artworkUrl = track.artworkUrl,
                        durationSec = track.durationSec
                    )
                )
            }
        }
    }

    fun createPlaylist(context: Context, name: String, initialTrack: MusicTrack? = null) {
        if (name.isBlank()) return
        scope.launch(Dispatchers.IO) {
            val dao = MovieDatabase.getDatabase(context).musicDao()
            val id = dao.insertPlaylist(MusicPlaylistEntity(name = name.trim()))
            if (initialTrack != null) {
                dao.insertTrackIntoPlaylist(
                    MusicPlaylistTrackEntity(
                        playlistId = id,
                        trackId = "${initialTrack.source.id}_${initialTrack.id}",
                        source = initialTrack.source.id,
                        title = initialTrack.title,
                        artist = initialTrack.artist,
                        album = initialTrack.album,
                        artworkUrl = initialTrack.artworkUrl,
                        durationSec = initialTrack.durationSec
                    )
                )
            }
        }
    }

    fun toggleTrackInPlaylist(context: Context, playlistId: Long, track: MusicTrack, alreadyIn: Boolean) {
        scope.launch(Dispatchers.IO) {
            val dao = MovieDatabase.getDatabase(context).musicDao()
            val dbId = "${track.source.id}_${track.id}"
            if (alreadyIn) {
                dao.removeTrackFromPlaylist(playlistId, dbId)
            } else {
                dao.insertTrackIntoPlaylist(
                    MusicPlaylistTrackEntity(
                        playlistId = playlistId,
                        trackId = dbId,
                        source = track.source.id,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        artworkUrl = track.artworkUrl,
                        durationSec = track.durationSec
                    )
                )
            }
        }
    }

    fun renamePlaylist(context: Context, playlistId: Long, newName: String) {
        if (newName.isBlank()) return
        scope.launch(Dispatchers.IO) {
            MovieDatabase.getDatabase(context).musicDao().renamePlaylist(playlistId, newName.trim())
        }
    }

    fun deletePlaylist(context: Context, playlistId: Long) {
        scope.launch(Dispatchers.IO) {
            val dao = MovieDatabase.getDatabase(context).musicDao()
            dao.deleteAllTracksFromPlaylist(playlistId)
            dao.deletePlaylist(playlistId)
        }
    }

    fun removeFromHistory(context: Context, track: MusicTrack) {
        scope.launch(Dispatchers.IO) {
            val dbId = "${track.source.id}_${track.id}"
            MovieDatabase.getDatabase(context).musicDao().removeFromHistory(dbId)
        }
    }

    fun clearHistory(context: Context) {
        scope.launch(Dispatchers.IO) {
            MovieDatabase.getDatabase(context).musicDao().clearHistory()
        }
    }
}
