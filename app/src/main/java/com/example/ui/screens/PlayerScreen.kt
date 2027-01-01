package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.local.FavoriteEntity
import com.example.data.local.HistoryEntity
import com.example.data.model.Episode
import com.example.data.model.MovieSubject
import com.example.data.model.StreamItem
import com.example.data.model.SubtitleItem
import com.example.ui.theme.*
import com.example.ui.components.DownloadQualityPickerSheet
import com.example.ui.components.SupportUnlockDialog
import com.example.ui.viewmodel.MovieViewModel
import com.example.ui.viewmodel.ActiveDownload
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import android.net.Uri
import android.content.Intent
import com.example.R
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.input.PasswordVisualTransformation
import android.widget.Toast
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.roundToInt


import com.example.ui.player.*

fun loadMediaOnCast(
    castSession: com.google.android.gms.cast.framework.CastSession?,
    streamUrl: String,
    subject: MovieSubject,
    viewModel: com.example.ui.viewmodel.MovieViewModel,
    context: android.content.Context? = null
) {
    if (castSession == null || !castSession.isConnected || streamUrl.isEmpty()) return
    try {
        val remoteMediaClient = castSession.remoteMediaClient ?: return

        val isAniFam = viewModel.isAniFam ||
                streamUrl.contains("zokoanime", ignoreCase = true) ||
                streamUrl.contains("dramahot", ignoreCase = true) ||
                streamUrl.contains("megaplay", ignoreCase = true) ||
                streamUrl.contains("shiora", ignoreCase = true) ||
                streamUrl.contains("embermeadow", ignoreCase = true) ||
                streamUrl.contains("laggedduringcutscene", ignoreCase = true) ||
                streamUrl.contains("anipixcdn", ignoreCase = true)

        val streamToCast = if (isAniFam) {
            viewModel.selectedStream ?: viewModel.playInfo?.streamList?.firstOrNull()
        } else {
            val availableStreams = viewModel.playInfo?.streamList ?: emptyList()
            availableStreams.find { s ->
                val u = s.url.lowercase()
                u.isNotEmpty() && !u.contains("b164fbfb43477929") && !u.contains("/h265/") && !u.contains("h265") && !u.contains("hevc")
            } ?: viewModel.selectedStream
        }

        val rawTargetUrl = streamToCast?.url?.ifEmpty { streamUrl } ?: streamUrl
        val targetCookie = streamToCast?.cookie ?: viewModel.selectedStream?.cookie ?: ""

        val effectiveIsAniFam = isAniFam ||
                rawTargetUrl.contains("zokoanime", ignoreCase = true) ||
                rawTargetUrl.contains("dramahot", ignoreCase = true) ||
                rawTargetUrl.contains("megaplay", ignoreCase = true) ||
                rawTargetUrl.contains("shiora", ignoreCase = true) ||
                rawTargetUrl.contains("embermeadow", ignoreCase = true) ||
                rawTargetUrl.contains("laggedduringcutscene", ignoreCase = true) ||
                rawTargetUrl.contains("anipixcdn", ignoreCase = true)

        val isCastle = viewModel.isCastle ||
                rawTargetUrl.contains("fcxmb.com", ignoreCase = true) ||
                rawTargetUrl.contains("hwnou.com", ignoreCase = true)

        // Resolve phone's LAN IP address for Cast receiver
        val wifiIp = com.example.cast.CastForegroundService.getWifiIpAddress()
        val castUrl = if (isCastle && !rawTargetUrl.contains("preview", ignoreCase = true)) {
            // Castle full CDN stream does not require any headers or proxy - stream 100% direct!
            rawTargetUrl
        } else if (wifiIp != "127.0.0.1") {
            context?.let { com.example.data.network.LocalMovieBoxServer.getInstance(it, 3000).start() }
            val encodedTarget = java.net.URLEncoder.encode(rawTargetUrl, "UTF-8")
            val encodedCookie = java.net.URLEncoder.encode(targetCookie, "UTF-8")
            val aniFamParam = if (effectiveIsAniFam) "&isAniFam=true" else ""
            val castleParam = if (isCastle) "&isCastle=true" else ""
            "http://$wifiIp:3000/cast-proxy?url=$encodedTarget&cookie=$encodedCookie$aniFamParam$castleParam"
        } else {
            rawTargetUrl
        }

        // If media is already loaded for this url, don't reload
        val currentMedia = remoteMediaClient.mediaInfo
        if (currentMedia?.contentId == castUrl || currentMedia?.contentUrl == castUrl ||
            currentMedia?.contentId == rawTargetUrl || currentMedia?.contentUrl == rawTargetUrl) {
            return
        }

        val movieMetadata = com.google.android.gms.cast.MediaMetadata(
            if (subject.isTvShow) com.google.android.gms.cast.MediaMetadata.MEDIA_TYPE_TV_SHOW
            else com.google.android.gms.cast.MediaMetadata.MEDIA_TYPE_MOVIE
        ).apply {
            val title = if (subject.isTvShow) {
                "${subject.name} - S${viewModel.selectedSeason}E${viewModel.currentEpisode?.episodeNumber ?: 1}"
            } else {
                subject.name
            }
            putString(com.google.android.gms.cast.MediaMetadata.KEY_TITLE, title)
            if (subject.isTvShow) {
                putString(com.google.android.gms.cast.MediaMetadata.KEY_SERIES_TITLE, subject.name)
                putInt(com.google.android.gms.cast.MediaMetadata.KEY_SEASON_NUMBER, viewModel.selectedSeason)
                putInt(com.google.android.gms.cast.MediaMetadata.KEY_EPISODE_NUMBER, viewModel.currentEpisode?.episodeNumber ?: 1)
            }
            if (subject.poster.isNotEmpty()) {
                addImage(com.google.android.gms.common.images.WebImage(android.net.Uri.parse(subject.poster)))
            }
        }

        val isM3u8 = rawTargetUrl.contains(".m3u8", ignoreCase = true)
        val isHevc = rawTargetUrl.contains("/h265/", ignoreCase = true) || rawTargetUrl.contains("hevc", ignoreCase = true)
        val mimeType = when {
            isM3u8 -> "application/x-mpegURL"
            isHevc -> "video/mp4; codecs=\"hev1.1.6.L93.B0, mp4a.40.2\""
            else -> "video/mp4"
        }

        val mediaInfo = com.google.android.gms.cast.MediaInfo.Builder(castUrl)
            .setStreamType(com.google.android.gms.cast.MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(mimeType)
            .setMetadata(movieMetadata)
            .build()

        val startPosition = viewModel.playbackProgressMs.coerceAtLeast(0L)
        val loadOptions = com.google.android.gms.cast.MediaLoadOptions.Builder()
            .setAutoplay(true)
            .setPlayPosition(startPosition)
            .build()

        val mediaTitle = if (subject.isTvShow) "${subject.name} S${viewModel.selectedSeason}E${viewModel.currentEpisode?.episodeNumber ?: 1}" else subject.name
        if (context != null) {
            com.example.cast.CastForegroundService.start(context, mediaTitle)
        }

        android.util.Log.i("MovieScreens", "Loading media on Cast: url=$castUrl mimeType=$mimeType pos=$startPosition")
        val pendingResult = remoteMediaClient.load(mediaInfo, loadOptions)
        pendingResult.setResultCallback { result ->
            if (result.status.isSuccess) {
                android.util.Log.i("MovieScreens", "Cast media load command acknowledged successfully")
                if (context != null) {
                    com.example.cast.CastForegroundService.start(context, mediaTitle)
                }
            } else {
                android.util.Log.w("MovieScreens", "Cast media load rejected: ${result.status.statusCode} ${result.status.statusMessage}")
            }
        }

        // Pause local player since TV is now playing
        viewModel.isPlaying = false
    } catch (e: Exception) {
        android.util.Log.e("MovieScreens", "Failed to cast media to TV", e)
    }
}

object VideoCacheManager {
    @Volatile
    private var simpleCache: androidx.media3.datasource.cache.SimpleCache? = null

    @Synchronized
    fun getCache(context: android.content.Context): androidx.media3.datasource.cache.SimpleCache {
        if (simpleCache == null) {
            val cacheDir = java.io.File(context.cacheDir, "media_video_cache")
            val evictor = androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(300L * 1024 * 1024) // 300MB fast LRU disk cache
            val databaseProvider = androidx.media3.database.StandaloneDatabaseProvider(context)
            simpleCache = androidx.media3.datasource.cache.SimpleCache(cacheDir, evictor, databaseProvider)
        }
        return simpleCache!!
    }

    /**
     * Token-agnostic cache key matching MovieBox's w.h0(url).
     * Extracts only scheme + authority + path, stripping signed token queries (?Expires, ?Signature, ?sign, ?t).
     * Guarantees 100% cache hits even across session token renewals.
     */
    fun getCacheKey(uri: android.net.Uri): String {
        val path = uri.path ?: ""
        return if (uri.scheme != null && uri.authority != null && path.isNotEmpty()) {
            "${uri.scheme}://${uri.authority}$path"
        } else {
            uri.toString()
        }
    }
}


@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(viewModel: MovieViewModel) {
    val playInfo = viewModel.playInfo ?: return
    val subject = viewModel.selectedSubject ?: return
    val context = LocalContext.current

    val selectedStream = viewModel.selectedStream
    val rawUrl = selectedStream?.url ?: ""
    val streamUrl = if (rawUrl == "https://macdn.aoneroom.com/other/2026/09/04/b164fbfb4347792950bdfbfb563d39d9.mp4") "" else rawUrl
    val selectedCookie = selectedStream?.cookie ?: ""
    val subtitleUrl = viewModel.selectedSubtitle?.url

    val previewHeaders = remember(rawUrl, selectedCookie, viewModel.isAniFam) {
        val map = mutableMapOf<String, String>()
        map["User-Agent"] = if (viewModel.isAniFam) "okhttp/4.12.0" else "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)"
        if (viewModel.isAniFam || rawUrl.contains("dramahot.top") || rawUrl.contains("zokoanime") || rawUrl.contains("hakunaymatata")) {
            map["Referer"] = "https://zokoanime.video/"
            map["Origin"] = "https://zokoanime.video"
        }
        if (selectedCookie.isNotEmpty()) {
            if (selectedCookie.contains("=") && (selectedCookie.contains("Referer=") || selectedCookie.contains("Origin=") || selectedCookie.contains("User-Agent="))) {
                selectedCookie.split(";").forEach { pair ->
                    val parts = pair.split("=", limit = 2)
                    if (parts.size == 2) map[parts[0].trim()] = parts[1].trim()
                }
            } else {
                map["Cookie"] = selectedCookie
            }
        }
        map
    }

    var activeSheet by remember { mutableStateOf<String?>(null) }
    var showPlayerDownloadQualitySheet by remember { mutableStateOf(false) }
    var isDownloadSelectionMode by remember { mutableStateOf(false) }
    var selectedDownloadQuality by remember { mutableStateOf(viewModel.defaultDownloadQuality.ifEmpty { "1080p" }) }
    val selectedDownloadEpisodes = remember { androidx.compose.runtime.mutableStateListOf<com.example.data.model.Episode>() }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val screenWidth = configuration.screenWidthDp.dp
    val screenHeight = configuration.screenHeightDp.dp
    val isFullscreen = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val playerHeight = minOf(screenWidth * (9f / 16f), screenHeight * 0.32f)
    var isControllerVisible by remember { mutableStateOf(true) }
    var isScreenLocked by remember { mutableStateOf(false) }
    var isNightMode by remember { mutableStateOf(false) }
    var isHardwareDecoder by remember { mutableStateOf(true) }
    var currentResizeMode by remember { mutableStateOf(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var mainPlayerViewRef by remember { mutableStateOf<androidx.media3.ui.PlayerView?>(null) }

    val audioManager = remember(context) {
        context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
    }
    var loudnessEnhancer by remember { mutableStateOf<android.media.audiofx.LoudnessEnhancer?>(null) }

    var gestureIndicatorType by remember { mutableStateOf<String?>(null) }
    var gestureIndicatorValue by remember { mutableStateOf(0) }
    var gestureIndicatorDismissTrigger by remember { mutableStateOf(0L) }
    var gestureDragInitialVolume by remember { mutableStateOf(0) }
    var gestureDragInitialBrightness by remember { mutableStateOf(0.5f) }

    LaunchedEffect(gestureIndicatorDismissTrigger) {
        if (gestureIndicatorDismissTrigger > 0L) {
            delay(1000)
            gestureIndicatorType = null
        }
    }

    val effectiveDetectors = remember(subject.resourceDetectors, subject.dubs, viewModel.selectedSubject?.resourceDetectors) {
        val list = mutableListOf<com.example.data.model.ResourceDetector>()
        list.addAll(viewModel.selectedSubject?.resourceDetectors ?: emptyList())
        if (list.isEmpty()) list.addAll(subject.resourceDetectors)
        if (list.isEmpty() && subject.dubs.isNotEmpty()) {
            list.addAll(subject.dubs.map { com.example.data.model.ResourceDetector(it, it) })
        }
        list.distinctBy { it.name }
    }

    // Double-tap Gesture Indicator States
    var doubleTapActionText by remember { mutableStateOf<String?>(null) }
    var doubleTapActionSide by remember { mutableStateOf<String?>(null) } // "left", "center", "right"
    var gestureAnimTrigger by remember { mutableStateOf(0L) }
    var isLongPressFastForwarding by remember { mutableStateOf(false) }
    var speedBeforeLongPress by remember { mutableStateOf(1.0f) }

    BackHandler {
        if (activeSheet != null) {
            activeSheet = null
        } else if (isDownloadSelectionMode) {
            isDownloadSelectionMode = false
        } else if (isFullscreen && subject.isTvShow) {
            val activity = context as? android.app.Activity
            if (activity != null) {
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                activity.window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
            }
        } else {
            if (viewModel.activeW2GRoom != null) {
                viewModel.leaveActiveW2GRoom()
                viewModel.selectedSubject = null
            }
            viewModel.playInfo = null
            val activity = context as? android.app.Activity
            if (activity != null) {
                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                activity.window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
    }

    // Google Cast Session State & Listener
    var isCastConnected by remember { mutableStateOf(false) }
    var castButtonRef by remember { mutableStateOf<androidx.mediarouter.app.MediaRouteButton?>(null) }
    val castContext = remember {
        try {
            com.google.android.gms.cast.framework.CastContext.getSharedInstance(context)
        } catch (_: Exception) {
            null
        }
    }

    DisposableEffect(castContext, streamUrl) {
        val sessionManager = castContext?.sessionManager
        val castListener = object : com.google.android.gms.cast.framework.SessionManagerListener<com.google.android.gms.cast.framework.CastSession> {
            override fun onSessionStarted(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {
                isCastConnected = true
                loadMediaOnCast(session, streamUrl, subject, viewModel, context)
            }
            override fun onSessionResumed(session: com.google.android.gms.cast.framework.CastSession, wasSuspended: Boolean) {
                isCastConnected = true
                loadMediaOnCast(session, streamUrl, subject, viewModel, context)
            }
            override fun onSessionEnded(session: com.google.android.gms.cast.framework.CastSession, error: Int) {
                isCastConnected = false
                com.example.cast.CastForegroundService.stop(context)
            }
            override fun onSessionSuspended(session: com.google.android.gms.cast.framework.CastSession, reason: Int) {
                isCastConnected = false
                com.example.cast.CastForegroundService.stop(context)
            }
            override fun onSessionStarting(session: com.google.android.gms.cast.framework.CastSession) {}
            override fun onSessionStartFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {
                isCastConnected = false
                com.example.cast.CastForegroundService.stop(context)
            }
            override fun onSessionEnding(session: com.google.android.gms.cast.framework.CastSession) {}
            override fun onSessionResuming(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {}
            override fun onSessionResumeFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {
                isCastConnected = false
                com.example.cast.CastForegroundService.stop(context)
            }
        }

        // Check current session immediately
        val currentSession = sessionManager?.currentCastSession
        if (currentSession != null && currentSession.isConnected) {
            isCastConnected = true
            loadMediaOnCast(currentSession, streamUrl, subject, viewModel, context)
        }

        sessionManager?.addSessionManagerListener(castListener, com.google.android.gms.cast.framework.CastSession::class.java)
        onDispose {
            sessionManager?.removeSessionManagerListener(castListener, com.google.android.gms.cast.framework.CastSession::class.java)
        }
    }

    LaunchedEffect(viewModel.selectedStream, isCastConnected) {
        if (isCastConnected && castContext != null) {
            val session = castContext.sessionManager?.currentCastSession
            if (session != null && session.isConnected && viewModel.selectedStream != null) {
                loadMediaOnCast(session, viewModel.selectedStream?.url ?: streamUrl, subject, viewModel, context)
            }
        }
    }

    // Initialize Media3 ExoPlayer
    val exoPlayer = remember {
        val audioAttributes = androidx.media3.common.AudioAttributes.Builder()
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
            
        val renderersFactory = androidx.media3.exoplayer.DefaultRenderersFactory(context).apply {
            setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            setEnableDecoderFallback(true)
            setMediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
                val decoders = androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(mimeType, requiresSecure, requiresTunneling)
                if (mimeType.startsWith("video/")) {
                    decoders.sortedWith { d1, d2 ->
                        val n1 = d1.name.lowercase()
                        val n2 = d2.name.lowercase()
                        val sw1 = n1.contains("google") || n1.contains("c2.android") || n1.contains("sw")
                        val sw2 = n2.contains("google") || n2.contains("c2.android") || n2.contains("sw")
                        when {
                            !sw1 && sw2 -> -1 // Priority 1: Hardware decoders (Adreno, Exynos, Mali, Tensor)
                            sw1 && !sw2 -> 1  // Priority 2: Software fallback
                            else -> 0
                        }
                    }
                } else {
                    decoders
                }
            }
        }
        
        // Dynamic Hardware-Based Buffering (Vega-Style)
        val activityManager = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memoryInfo = android.app.ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)
        
        val totalRamBytes = memoryInfo.totalMem
        val heapLimitBytes = activityManager.memoryClass * 1024L * 1024L
        
        val safeBufferBytes = minOf(
            (heapLimitBytes * 0.18).toLong(),
            (totalRamBytes / 64)
        ).toInt()
        val targetBufferBytes = safeBufferBytes.coerceIn(12 * 1024 * 1024, 32 * 1024 * 1024)
        
        val allocator = androidx.media3.exoplayer.upstream.DefaultAllocator(true, androidx.media3.common.C.DEFAULT_BUFFER_SEGMENT_SIZE)
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setAllocator(allocator)
            .setBufferDurationsMs(
                10000,   // minBufferMs (10s minimum buffer)
                30000,   // maxBufferMs (30s max buffer)
                500,     // bufferForPlaybackMs (fast 0.5s start)
                2500     // bufferForPlaybackAfterRebufferMs (2.5s smooth recovery)
            )
            .setTargetBufferBytes(targetBufferBytes) // Hard cap so 1080p streams never OOM
            .setPrioritizeTimeOverSizeThresholds(false)
            .setBackBuffer(10000, false) // Keep 10s of video only (no retained keyframes)
            .build()

        ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, false)
            .build().apply {
                volume = 1.0f
                playWhenReady = viewModel.isPlaying
            }
    }
    DisposableEffect(exoPlayer) {
        try {
            val audioSessionId = exoPlayer.audioSessionId
            if (audioSessionId != androidx.media3.common.C.AUDIO_SESSION_ID_UNSET) {
                val enhancer = android.media.audiofx.LoudnessEnhancer(audioSessionId)
                enhancer.enabled = true
                loudnessEnhancer = enhancer
            }
        } catch (_: Exception) {}
        onDispose {
            try {
                loudnessEnhancer?.release()
            } catch (_: Exception) {}
            loudnessEnhancer = null
        }
    }

    // Dedicated lightweight preview player for live scrubbing thumbnail frames
    val previewPlayer = remember(context) {
        val previewLoadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(1500, 3000, 250, 500)
            .setTargetBufferBytes(4 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setBackBuffer(0, false)
            .build()
        ExoPlayer.Builder(context)
            .setLoadControl(previewLoadControl)
            .build().apply {
                volume = 0f
                playWhenReady = false
                setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
                trackSelectionParameters = trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
                    .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
                    .setMaxVideoSize(320, 180)
                    .build()
            }
    }
    DisposableEffect(previewPlayer) {
        onDispose {
            try { previewPlayer.release() } catch (_: Throwable) {}
        }
    }

    var currentProgressMs by remember { mutableStateOf(viewModel.playbackProgressMs) }
    var durationMs by remember { mutableStateOf(viewModel.mediaDurationMs) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekPositionMs by remember { mutableStateOf(0L) }
    var seekFraction by remember { mutableStateOf(0f) }
    var lastSeekFinishedTime by remember { mutableStateOf(0L) }
    // Playback error / recovery state
    var playbackError by remember { mutableStateOf<String?>(null) }
    var streamRetryKey by remember { mutableStateOf<Any?>(viewModel.currentEpisode?.episodeId ?: rawUrl) }
    var streamRetryCount by remember { mutableStateOf(0) }
    var isRetryingStream by remember { mutableStateOf(false) }
    // Bumps the media LaunchedEffect keys so a re-resolved (possibly identical) URL is rebuilt too
    var mediaRebuildTick by remember { mutableStateOf(0) }

    // Reset retry allowance whenever a new episode/media source becomes active
    LaunchedEffect(viewModel.currentEpisode?.episodeId, streamUrl, selectedStream?.castleAudio?.id) {
        streamRetryKey = viewModel.currentEpisode?.episodeId ?: streamUrl
        streamRetryCount = 0
    }

    // Sync native playlist next/prev buttons transitions with ViewModel selections & W2G Live Sync
    DisposableEffect(exoPlayer) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                viewModel.isPlaying = playWhenReady
                // Live Sync: If host, broadcast play/pause state and current position
                if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                    val posSec = (exoPlayer.currentPosition / 1000).toInt().coerceAtLeast(0)
                    viewModel.syncW2GPlayback(if (playWhenReady) "play" else "pause", posSec)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                // Live Sync: When video is loaded and ready, set duration and sync initial position
                if (playbackState == androidx.media3.common.Player.STATE_READY) {
                    val dur = exoPlayer.duration
                    if (dur > 0) {
                        durationMs = dur
                    }
                    currentProgressMs = exoPlayer.currentPosition

                    if (viewModel.isAniFam && viewModel.activeW2GRoom != null) {
                        val initialPosMs = (viewModel.activeW2GRoom?.state?.positionSeconds ?: 0) * 1000L
                        if (initialPosMs > 0 && exoPlayer.currentPosition < 1000L) {
                            exoPlayer.seekTo(initialPosMs)
                            currentProgressMs = initialPosMs
                        }
                        if (!viewModel.isHostingW2G) {
                            val hostPlaying = viewModel.activeW2GRoom?.state?.playing == true
                            exoPlayer.playWhenReady = hostPlaying
                            viewModel.isPlaying = hostPlaying
                        }
                    }
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: androidx.media3.common.Player.PositionInfo,
                newPosition: androidx.media3.common.Player.PositionInfo,
                reason: Int
            ) {
                // Live Sync: If host manually seeks, broadcast seek position
                if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK) {
                    if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                        val posSec = (newPosition.positionMs / 1000).toInt().coerceAtLeast(0)
                        viewModel.syncW2GPlayback("seek", posSec)
                    }
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (mediaItem != null && mediaItem.localConfiguration?.uri?.toString() == "http://dummy.mp4") {
                    val targetEpisodeId = mediaItem.mediaId
                    val targetEpisode = viewModel.episodesList.find { it.episodeId == targetEpisodeId }
                    if (targetEpisode != null) {
                        viewModel.selectEpisode(targetEpisode)
                    }
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
        }
    }

    // Live Sync: Guest auto-follows host playback state and position drift
    androidx.compose.runtime.LaunchedEffect(viewModel.activeW2GRoom?.state) {
        val state = viewModel.activeW2GRoom?.state ?: return@LaunchedEffect
        if (viewModel.isAniFam && !viewModel.isHostingW2G && !viewModel.isGuestWatchingOnOwn && exoPlayer.playbackState != androidx.media3.common.Player.STATE_IDLE) {
            val hostPlaying = state.playing == true
            val targetPosMs = (state.positionSeconds * 1000L).coerceAtLeast(0L)

            // Match play/pause
            if (exoPlayer.playWhenReady != hostPlaying) {
                exoPlayer.playWhenReady = hostPlaying
                viewModel.isPlaying = hostPlaying
            }

            // Correct position drift if greater than 2.5 seconds (2500ms)
            val currentPos = exoPlayer.currentPosition
            if (kotlin.math.abs(currentPos - targetPosMs) > 2500L) {
                exoPlayer.seekTo(targetPosMs)
            }
        }
    }

    // Update stream and subtitle configuration
    val castleAudio = selectedStream?.castleAudio
    val sourceTag = remember(streamUrl, subtitleUrl, viewModel.currentEpisode?.episodeId, mediaRebuildTick, castleAudio) { Any() }
    bindCastleAudio(exoPlayer, viewModel, castleAudio, sourceTag)

    fun switchLanguage(resource: com.example.data.model.ResourceDetector) {
        if (subject.id.startsWith("castle_")) {
            viewModel.playbackProgressMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            exoPlayer.pause()
            playbackError = null
        }
        viewModel.selectLanguageResource(resource)
    }

    LaunchedEffect(sourceTag) {
        if (streamUrl.isNotEmpty()) {
            val defaultUa = when {
                viewModel.isCastle || streamUrl.contains("fcxmb.com") -> "okhttp/4.9.0"
                viewModel.isAniFam -> "okhttp/4.12.0"
                else -> "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)"
            }
            val httpDataSourceFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
                .setUserAgent(defaultUa)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(20000)
                .setAllowCrossProtocolRedirects(true)
            
            val requestHeaders = mutableMapOf<String, String>()
            if (viewModel.isAniFam || streamUrl.contains("dramahot.top") || streamUrl.contains("zokoanime")) {
                requestHeaders["Referer"] = "https://zokoanime.video/"
                requestHeaders["Origin"] = "https://zokoanime.video"
            }
            if (selectedCookie.isNotEmpty()) {
                if (selectedCookie.contains("=") && (selectedCookie.contains("Referer=") || selectedCookie.contains("Origin=") || selectedCookie.contains("User-Agent="))) {
                    selectedCookie.split(";").forEach { pair ->
                        val parts = pair.split("=", limit = 2)
                        if (parts.size == 2) {
                            requestHeaders[parts[0].trim()] = parts[1].trim()
                        }
                    }
                    requestHeaders["User-Agent"]?.let { ua ->
                        httpDataSourceFactory.setUserAgent(ua)
                    }
                } else {
                    requestHeaders["Cookie"] = selectedCookie
                }
            }
            if (requestHeaders.isNotEmpty()) {
                httpDataSourceFactory.setDefaultRequestProperties(requestHeaders)
            }

            // 1. Wrap base HTTP DataSource with on-disk LRU media cache for zero-stutter seeks and zero repeated downloads
            val cacheDataSourceFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
                .setCache(VideoCacheManager.getCache(context))
                .setUpstreamDataSourceFactory(httpDataSourceFactory)
                .setCacheKeyFactory {
                    if (castleAudio == null) VideoCacheManager.getCacheKey(it.uri)
                    else "castle|${subject.id}|${castleAudio.id}|${it.uri}"
                }
                .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

            // 2. Option B (RAM DataSource): Intercepts preview .m3u8 requests in RAM without touching disk or local proxy
            val effectiveDataSourceFactory = androidx.media3.datasource.DataSource.Factory {
                val upstream = cacheDataSourceFactory.createDataSource()
                object : androidx.media3.datasource.DataSource {
                    private var activeSource: androidx.media3.datasource.DataSource = upstream

                    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
                        upstream.addTransferListener(transferListener)
                    }

                    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
                        val uriStr = dataSpec.uri.toString()
                        val isPlaylist = uriStr == streamUrl || uriStr.contains(".m3u8") || uriStr.contains("index_preview")
                        val matchedBytes = if (castleAudio != null) {
                            com.example.data.network.CastleNetworkClient.inMemoryPlaylists[uriStr]
                        } else if (isPlaylist) {
                            com.example.data.network.CastleNetworkClient.getInMemoryPlaylist(uriStr)
                                ?: com.example.data.network.CastleNetworkClient.getInMemoryPlaylist(streamUrl)
                        } else {
                            null
                        }
                        activeSource = if (matchedBytes != null) {
                            androidx.media3.datasource.ByteArrayDataSource(matchedBytes)
                        } else {
                            upstream
                        }
                        return activeSource.open(dataSpec)
                    }

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        return activeSource.read(buffer, offset, length)
                    }

                    override fun getUri(): android.net.Uri? {
                        return activeSource.uri
                    }

                    override fun getResponseHeaders(): Map<String, List<String>> {
                        return activeSource.responseHeaders
                    }

                    override fun close() {
                        activeSource.close()
                    }
                }
            }

            val mediaItemBuilder = MediaItem.Builder().setUri(Uri.parse(streamUrl))
            if (!subtitleUrl.isNullOrEmpty() && !subtitleUrl.startsWith("hls_text:")) {
                val mimeType = if (subtitleUrl.endsWith(".vtt", ignoreCase = true)) {
                    MimeTypes.TEXT_VTT
                } else {
                    MimeTypes.APPLICATION_SUBRIP
                }
                val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitleUrl))
                    .setMimeType(mimeType)
                    .setLanguage(viewModel.selectedSubtitle?.language ?: "en")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
                mediaItemBuilder.setSubtitleConfigurations(listOf(subtitleConfig))
            }

            val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                effectiveDataSourceFactory,
                androidx.media3.extractor.DefaultExtractorsFactory()
            )
            val mediaSource = if (castleAudio != null) {
                viewModel.streamRefreshError = null
                exoPlayer.volume = 0f
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .setPreferredAudioLanguage(castleAudio.language)
                    .build()
                castleMediaSource(mediaItemBuilder.setTag(sourceTag).build(), castleAudio,
                    effectiveDataSourceFactory, mediaSourceFactory)
            } else {
                mediaSourceFactory.createMediaSource(mediaItemBuilder.build())
            }

            val currentEpisode = viewModel.currentEpisode
            val episodes = viewModel.episodesList
            if (subject.isTvShow && episodes.isNotEmpty() && currentEpisode != null) {
                val currentIndex = episodes.indexOfFirst { it.episodeId == currentEpisode.episodeId }
                if (currentIndex != -1) {
                    val mediaSources = episodes.map { ep ->
                        if (ep.episodeId == currentEpisode.episodeId) {
                            mediaSource
                        } else {
                            mediaSourceFactory.createMediaSource(
                                MediaItem.Builder()
                                    .setMediaId(ep.episodeId)
                                    .setUri(Uri.parse("http://dummy.mp4"))
                                    .build()
                            )
                        }
                    }
                    exoPlayer.setMediaSources(mediaSources, currentIndex, viewModel.playbackProgressMs)
                } else {
                    exoPlayer.setMediaSource(mediaSource)
                }
            } else {
                exoPlayer.setMediaSource(mediaSource)
            }
            exoPlayer.prepare()
            val startPos = viewModel.playbackProgressMs.coerceAtLeast(0L)
            exoPlayer.seekTo(startPos)
            currentProgressMs = startPos
            if (viewModel.isPlaying) {
                exoPlayer.play()
            }

            // Prepare read-only preview player for live scrubbing
            try {
                val previewMediaSource = mediaSourceFactory.createMediaSource(mediaItemBuilder.build())
                previewPlayer.setMediaSource(previewMediaSource)
                previewPlayer.prepare()
            } catch (e: Throwable) {
                android.util.Log.e("PlayerScreen", "Failed to prepare preview player", e)
            }
        }
    }

    // Background Next-Episode preload into VideoCacheManager once current episode is actively playing
    LaunchedEffect(viewModel.currentEpisode?.episodeId, viewModel.isPlaying, viewModel.isPlaybackLoading) {
        if (!viewModel.isPlaying || viewModel.isPlaybackLoading || !subject.isTvShow) return@LaunchedEffect
        delay(3500L)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val (nextUrl, nextCookie) = viewModel.resolveNextEpisodePreload() ?: return@withContext
                val defaultUa = when {
                    viewModel.isCastle || nextUrl.contains("fcxmb.com") -> "okhttp/4.9.0"
                    viewModel.isAniFam -> "okhttp/4.12.0"
                    else -> "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)"
                }
                val httpFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
                    .setUserAgent(defaultUa)
                    .setConnectTimeoutMs(10000)
                    .setReadTimeoutMs(15000)
                    .setAllowCrossProtocolRedirects(true)
                val headers = mutableMapOf<String, String>()
                if (viewModel.isAniFam || nextUrl.contains("dramahot.top") || nextUrl.contains("zokoanime")) {
                    headers["Referer"] = "https://zokoanime.video/"
                    headers["Origin"] = "https://zokoanime.video"
                }
                if (nextCookie.isNotEmpty()) {
                    if (nextCookie.contains("=") && (nextCookie.contains("Referer=") || nextCookie.contains("Origin=") || nextCookie.contains("User-Agent="))) {
                        nextCookie.split(";").forEach { pair ->
                            val parts = pair.split("=", limit = 2)
                            if (parts.size == 2) headers[parts[0].trim()] = parts[1].trim()
                        }
                        headers["User-Agent"]?.let { httpFactory.setUserAgent(it) }
                    } else {
                        headers["Cookie"] = nextCookie
                    }
                }
                if (headers.isNotEmpty()) httpFactory.setDefaultRequestProperties(headers)

                val cacheFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
                    .setCache(VideoCacheManager.getCache(context))
                    .setUpstreamDataSourceFactory(httpFactory)
                    .setCacheKeyFactory { VideoCacheManager.getCacheKey(it.uri) }
                    .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

                val preloadLen = if (nextUrl.contains(".m3u8", ignoreCase = true)) 256L * 1024L else 1500L * 1024L
                val spec = androidx.media3.datasource.DataSpec.Builder()
                    .setUri(nextUrl)
                    .setPosition(0L)
                    .setLength(preloadLen)
                    .build()
                androidx.media3.datasource.cache.CacheWriter(
                    cacheFactory.createDataSource(),
                    spec,
                    null,
                    null
                ).cache()
            } catch (_: kotlinx.coroutines.CancellationException) {
            } catch (_: Throwable) {}
        }
    }

    // Play/Pause sync
    LaunchedEffect(viewModel.isPlaying) {
        if (viewModel.isPlaying != exoPlayer.playWhenReady) {
            exoPlayer.playWhenReady = viewModel.isPlaying
        }
    }



    fun applyVideoQualitySelection(qualityLabel: String, onlyIfTrackUnselected: Boolean = false) {
        val targetHeight = when {
            qualityLabel.contains("4k", ignoreCase = true) || qualityLabel.contains("2160") -> 2160
            qualityLabel.contains("2k", ignoreCase = true) || qualityLabel.contains("1440") -> 1440
            qualityLabel.contains("1080") -> 1080
            qualityLabel.contains("720") -> 720
            qualityLabel.contains("480") -> 480
            qualityLabel.contains("360") -> 360
            qualityLabel.contains("240") -> 240
            else -> Int.MAX_VALUE
        }
        val (maxWidth, maxHeight) = when (targetHeight) {
            2160 -> Pair(3840, 2160)
            1440 -> Pair(2560, 1440)
            1080 -> Pair(1920, 1080)
            720 -> Pair(1280, 720)
            480 -> Pair(854, 480)
            360 -> Pair(640, 360)
            240 -> Pair(426, 240)
            else -> Pair(Integer.MAX_VALUE, Integer.MAX_VALUE)
        }
        try {
            val builder = exoPlayer.trackSelectionParameters.buildUpon()
            builder.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, false)
            builder.clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_VIDEO)
            val resName = viewModel.selectedResource?.name?.lowercase() ?: ""
            val langCode = when {
                resName.contains("hindi") -> "hi"
                resName.contains("english") -> "en"
                resName.contains("tamil") -> "ta"
                resName.contains("telugu") -> "te"
                resName.contains("malayalam") -> "ml"
                resName.contains("kannada") -> "kn"
                resName.contains("marathi") -> "mr"
                resName.contains("punjabi") -> "pa"
                resName.contains("bengali") -> "bn"
                resName.contains("japanese") -> "ja"
                resName.contains("korean") -> "ko"
                resName.contains("chinese") -> "zh"
                resName.contains("dub") -> "en"
                resName.contains("sub") -> "ja"
                else -> null
            }
            if (langCode != null && !subject.id.startsWith("castle_")) {
                builder.setPreferredAudioLanguage(langCode)
            }
            if (qualityLabel.equals("Auto", ignoreCase = true) || targetHeight == Int.MAX_VALUE) {
                if (onlyIfTrackUnselected) return
                builder.clearVideoSizeConstraints()
                builder.setForceHighestSupportedBitrate(false)
            } else {
                builder.setMaxVideoSize(maxWidth, maxHeight)
                builder.setForceHighestSupportedBitrate(true)

                val videoGroups = exoPlayer.currentTracks.groups.filter {
                    it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO
                }
                var bestGroup: androidx.media3.common.Tracks.Group? = null
                var bestTrackIdx = -1
                var bestScore = Int.MIN_VALUE
                for (group in videoGroups) {
                    for (i in 0 until group.length) {
                        if (!group.isTrackSupported(i)) continue
                        val fmt = group.getTrackFormat(i)
                        val h = fmt.height.takeIf { it > 0 } ?: continue
                        val w = fmt.width.takeIf { it > 0 } ?: 0
                        val effectiveRes = maxOf(h, (w * 9) / 16)
                        val diff = kotlin.math.abs(effectiveRes - targetHeight)
                        val withinCap = effectiveRes <= targetHeight + 40
                        val score = (if (withinCap) 1_000_000 else 0) - diff * 10 + (fmt.bitrate.coerceAtLeast(0) / 100_000)
                        if (score > bestScore) {
                            bestScore = score
                            bestGroup = group
                            bestTrackIdx = i
                        }
                    }
                }
                if (bestGroup != null && bestTrackIdx >= 0) {
                    if (onlyIfTrackUnselected && bestGroup.isTrackSelected(bestTrackIdx)) {
                        return
                    }
                    builder.setOverrideForType(
                        androidx.media3.common.TrackSelectionOverride(bestGroup.mediaTrackGroup, bestTrackIdx)
                    )
                } else if (onlyIfTrackUnselected) {
                    return
                }
            }
            exoPlayer.trackSelectionParameters = builder.build()
        } catch (_: Exception) {}
    }

    // Buffering listener + adaptive track lock when tracks load
    var isBuffering by remember { mutableStateOf(false) }
    DisposableEffect(exoPlayer) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                isBuffering = (state == androidx.media3.common.Player.STATE_BUFFERING)
                if (state == androidx.media3.common.Player.STATE_READY) {
                    // Recovery succeeded: clear the error banner
                    playbackError = null
                    isRetryingStream = false
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
        }
    }

    // Playback error listener: recover ONCE per source (signed stream URLs expire after ~10-15 min)
    DisposableEffect(exoPlayer, streamRetryKey) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // Ignore errors for the dummy playlist transition item (placeholder media in
                // the episode playlist — never a real failure of the active stream).
                val failedUri = exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
                if (failedUri == "http://dummy.mp4") return

                android.util.Log.e(
                    "PlayerScreen",
                    "Player error on ${failedUri ?: "unknown source"}: ${error.errorCodeName}",
                    error
                )

                // Record the failing position so the rebuilt stream resumes there
                val failedPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                viewModel.playbackProgressMs = failedPos

                val retryKey = viewModel.currentEpisode?.episodeId ?: streamUrl
                val allowed = retryKey == streamRetryKey && streamRetryCount < 1
                if (allowed) {
                    streamRetryCount += 1
                    isRetryingStream = true
                    playbackError = "Stream interrupted — refreshing…"
                    viewModel.retryCurrentStream(failedPos) {
                        // Re-resolve succeeded: force the media LaunchedEffect to rebuild the
                        // player source even if the fresh URL is identical to the expired one.
                        mediaRebuildTick += 1
                    }
                } else {
                    isRetryingStream = false
                    playbackError = "Playback failed. Please select another quality or episode."
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                val q = viewModel.selectedStream?.quality ?: "Auto"
                applyVideoQualitySelection(q, onlyIfTrackUnselected = true)
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
        }
    }

    // Auto-hide controller when playing
    LaunchedEffect(isControllerVisible, viewModel.isPlaying, isSeeking) {
        if (isControllerVisible && viewModel.isPlaying && !isSeeking) {
            delay(4000)
            isControllerVisible = false
        }
    }

    // Speed sync
    var selectedSpeed by remember { mutableStateOf(1.0f) }
    LaunchedEffect(selectedSpeed) {
        exoPlayer.setPlaybackSpeed(selectedSpeed)
    }

    // Dynamic resolution constraint selector
    var lastAppliedStreamUrl by remember { mutableStateOf("") }
    var lastAppliedQuality by remember { mutableStateOf("") }
    LaunchedEffect(selectedStream) {
        val q = selectedStream?.quality ?: "Auto"
        applyVideoQualitySelection(q, onlyIfTrackUnselected = false)
        try {
            val currentUrl = selectedStream?.url ?: ""
            val sameUrlQualitySwitch = currentUrl.isNotEmpty() &&
                currentUrl == lastAppliedStreamUrl &&
                q != lastAppliedQuality &&
                exoPlayer.playbackState != androidx.media3.common.Player.STATE_IDLE
            lastAppliedStreamUrl = currentUrl
            lastAppliedQuality = q
            if (sameUrlQualitySwitch) {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                exoPlayer.seekTo(pos)
            }
        } catch (_: Exception) {}
    }

    // Dynamic subtitle track sync (including embedded HLS text tracks for MX Player)
    LaunchedEffect(viewModel.selectedSubtitle) {
        try {
            val sub = viewModel.selectedSubtitle
            val builder = exoPlayer.trackSelectionParameters.buildUpon()
            if (sub == null) {
                builder.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
            } else if (sub.url.startsWith("hls_text:")) {
                val langCode = sub.url.removePrefix("hls_text:")
                builder.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false)
                if (langCode.isNotBlank()) builder.setPreferredTextLanguage(langCode)
            } else {
                builder.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false)
            }
            exoPlayer.trackSelectionParameters = builder.build()
        } catch (_: Exception) {}
    }

    // Dynamic audio track preference sync for all providers (AniFam, Castle, MovieBox, MX Player)
    LaunchedEffect(viewModel.selectedResource) {
        if (subject.id.startsWith("castle_")) return@LaunchedEffect
        try {
            val resName = viewModel.selectedResource?.name?.lowercase() ?: ""
            val langCode = when {
                resName.contains("hindi") -> "hi"
                resName.contains("english") -> "en"
                resName.contains("tamil") -> "ta"
                resName.contains("telugu") -> "te"
                resName.contains("malayalam") -> "ml"
                resName.contains("kannada") -> "kn"
                resName.contains("marathi") -> "mr"
                resName.contains("punjabi") -> "pa"
                resName.contains("bengali") -> "bn"
                resName.contains("japanese") -> "ja"
                resName.contains("korean") -> "ko"
                resName.contains("chinese") -> "zh"
                resName.contains("dub") -> "en"
                resName.contains("sub") -> "ja"
                else -> null
            }
            val builder = exoPlayer.trackSelectionParameters.buildUpon()
            builder.setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, false)
            if (langCode != null) {
                builder.setPreferredAudioLanguage(langCode)
            }
            exoPlayer.trackSelectionParameters = builder.build()
        } catch (_: Exception) {}
    }

    // Listen to player progress ticking
    LaunchedEffect(viewModel.isPlaying) {
        if (viewModel.isPlaying) {
            while (true) {
                if (!isSeeking && !viewModel.isPlaybackLoading && System.currentTimeMillis() - lastSeekFinishedTime > 1200L) {
                    val pos = exoPlayer.currentPosition
                    val dur = exoPlayer.duration
                    if (dur > 0) {
                        currentProgressMs = pos
                        durationMs = dur
                        viewModel.updatePlaybackProgress(pos, dur)
                    }
                }
                delay(1000)
            }
        }
    }

    DisposableEffect(Unit) {
        val activity = context as? android.app.Activity
        if (!subject.isTvShow) {
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            activity?.window?.decorView?.systemUiVisibility = (
                android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        } else {
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        onDispose {
            exoPlayer.release()
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            activity?.window?.decorView?.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    val activity = context as? android.app.Activity
    val isInPip = activity?.isInPictureInPictureMode ?: false

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Invisible MediaRouteButton bridge for native Android Cast dialog triggering
        AndroidView(
            factory = { ctx ->
                val themeCtx = android.view.ContextThemeWrapper(ctx, androidx.appcompat.R.style.Theme_AppCompat)
                androidx.mediarouter.app.MediaRouteButton(themeCtx).apply {
                    com.google.android.gms.cast.framework.CastButtonFactory.setUpMediaRouteButton(themeCtx, this)
                    castButtonRef = this
                    alpha = 0f
                }
            },
            modifier = Modifier.size(1.dp)
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (!isFullscreen) Modifier.statusBarsPadding() else Modifier)
        ) {

            // Top Bar in Portrait W2G Mode (matches AniFam official W2G UI)
            if (!isFullscreen && !isInPip && viewModel.isAniFam && viewModel.activeW2GRoom != null) {
                val room = viewModel.activeW2GRoom!!
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            viewModel.leaveActiveW2GRoom()
                            viewModel.selectedSubject = null
                            viewModel.playInfo = null
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Leave Watch Party", tint = Color.White)
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = room.name?.ifEmpty { null } ?: room.host?.name ?: "Watch Party",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val epNumber = room.episode?.episodeNumber ?: viewModel.currentEpisode?.episodeNumber ?: 1
                        val subText = "${room.anime?.title ?: subject.name} - Ep $epNumber"
                        Text(
                            text = subText,
                            color = TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    TextButton(
                        onClick = {
                            viewModel.leaveActiveW2GRoom()
                            viewModel.selectedSubject = null
                            viewModel.playInfo = null
                        }
                    ) {
                        Text(
                            text = if (viewModel.isHostingW2G) "End room" else "Leave room",
                            color = Color(0xFFEF4444),
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp
                        )
                    }
                }
            }

            // Player Container (Always present in tree at index 0)
        Box(
            modifier = if (isFullscreen || isInPip) {
                Modifier.fillMaxSize()
            } else {
                Modifier
                    .fillMaxWidth()
                    .height(playerHeight)
            }
        ) {
            if (streamUrl.isNotEmpty()) {
                AndroidView(
                    factory = { ctx ->
                        val view = android.view.LayoutInflater.from(ctx).inflate(com.example.R.layout.texture_player_view, null) as androidx.media3.ui.PlayerView
                        view.keepScreenOn = true
                        view.isHapticFeedbackEnabled = false
                        view.isSoundEffectsEnabled = false
                        view.layoutParams = android.view.ViewGroup.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        view.apply {
                            subtitleView?.setViewType(androidx.media3.ui.SubtitleView.VIEW_TYPE_CANVAS)
                            val cleanStyle = androidx.media3.ui.CaptionStyleCompat(
                                android.graphics.Color.WHITE,
                                android.graphics.Color.TRANSPARENT,
                                android.graphics.Color.TRANSPARENT,
                                androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                                android.graphics.Color.BLACK,
                                null
                            )
                            subtitleView?.setStyle(cleanStyle)
                        }
                    },
                    update = { view ->
                        mainPlayerViewRef = view
                        view.resizeMode = currentResizeMode
                        val bottomSubPadDp = when {
                            isControllerVisible && isFullscreen -> 88
                            isControllerVisible -> 52
                            else -> 8
                        }
                        val bottomSubPadPx = (bottomSubPadDp * view.resources.displayMetrics.density).toInt()
                        view.subtitleView?.setPadding(0, 0, 0, bottomSubPadPx)
                        if (view.player != exoPlayer) {
                            view.player = exoPlayer
                        }
                    },
                    onRelease = { view ->
                        mainPlayerViewRef = null
                        view.player = null
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (isNightMode) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.35f))
                    )
                }



                // Universal Gestures Layer (Single tap toggles UI, Double tap Left = -5s, Center = Pause/Play, Right = +10s)
                val density = androidx.compose.ui.platform.LocalDensity.current
                val coroutineScope = rememberCoroutineScope()

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(isScreenLocked) {
                            if (isScreenLocked) return@pointerInput
                            val width = size.width
                            val height = size.height
                            detectVerticalDragGestures(
                                onDragStart = { offset ->
                                    val isLeft = offset.x < width * 0.5f
                                    if (isLeft) {
                                        // Left side: Brightness
                                        val activity = context as? android.app.Activity
                                        val cur = activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f }
                                            ?: try {
                                                android.provider.Settings.System.getInt(
                                                    context.contentResolver,
                                                    android.provider.Settings.System.SCREEN_BRIGHTNESS
                                                ) / 255f
                                            } catch (_: Exception) { 0.5f }
                                        gestureDragInitialBrightness = cur
                                        gestureIndicatorType = "brightness"
                                        gestureIndicatorValue = (cur * 100).roundToInt()
                                    } else {
                                        // Right side: Volume (up to 200%)
                                        val curVol = audioManager?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) ?: 0
                                        val maxVol = audioManager?.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) ?: 15
                                        val currentGain: Int = try { loudnessEnhancer?.targetGain?.toInt() ?: 0 } catch (_: Exception) { 0 }
                                        val initialPct: Int = if (currentGain > 0) {
                                            100 + (currentGain / 10).coerceIn(1, 100)
                                        } else if (maxVol > 0) {
                                            ((curVol.toFloat() / maxVol.toFloat()) * 100f).roundToInt()
                                        } else {
                                            0
                                        }
                                        gestureDragInitialVolume = initialPct
                                        gestureIndicatorType = "volume"
                                        gestureIndicatorValue = initialPct
                                    }
                                    gestureIndicatorDismissTrigger = System.currentTimeMillis()
                                },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    if (gestureIndicatorType == "brightness") {
                                        val activity = context as? android.app.Activity
                                        val delta = -dragAmount / (height * 0.75f)
                                        gestureDragInitialBrightness = (gestureDragInitialBrightness + delta).coerceIn(0.01f, 1.0f)
                                        val lp = activity?.window?.attributes
                                        if (lp != null) {
                                            lp.screenBrightness = gestureDragInitialBrightness
                                            activity.window.attributes = lp
                                        }
                                        gestureIndicatorValue = (gestureDragInitialBrightness * 100).roundToInt()
                                    } else if (gestureIndicatorType == "volume") {
                                        val deltaPct = (-dragAmount / (height * 0.75f)) * 200f
                                        gestureDragInitialVolume = (gestureDragInitialVolume + deltaPct.roundToInt()).coerceIn(0, 200)
                                        val maxVol = audioManager?.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) ?: 15
                                        if (gestureDragInitialVolume <= 100) {
                                            try { loudnessEnhancer?.setTargetGain(0) } catch (_: Exception) {}
                                            val targetSysVol = ((gestureDragInitialVolume / 100f) * maxVol).roundToInt()
                                            audioManager?.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, targetSysVol, 0)
                                        } else {
                                            audioManager?.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, maxVol, 0)
                                            val boostPct = gestureDragInitialVolume - 100
                                            val gainMb = boostPct * 10
                                            try {
                                                loudnessEnhancer?.setTargetGain(gainMb)
                                                loudnessEnhancer?.enabled = true
                                            } catch (_: Exception) {}
                                        }
                                        gestureIndicatorValue = gestureDragInitialVolume
                                    }
                                    gestureIndicatorDismissTrigger = System.currentTimeMillis()
                                },
                                onDragEnd = {
                                    gestureIndicatorDismissTrigger = System.currentTimeMillis()
                                },
                                onDragCancel = {
                                    gestureIndicatorDismissTrigger = System.currentTimeMillis()
                                }
                            )
                        }
                        .pointerInput(isScreenLocked) {
                            if (isScreenLocked) return@pointerInput
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                var isHolding = false
                                var hasMovedOrDragged = false
                                val touchSlop = viewConfiguration.touchSlop

                                try {
                                    val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                                    withTimeout(longPressTimeout) {
                                        // Wait to see if drag or release happens before long press triggers
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id }
                                            if (change == null || !change.pressed) {
                                                hasMovedOrDragged = true
                                                break
                                            }
                                            if ((change.position - down.position).getDistance() > touchSlop ||
                                                event.changes.count { it.pressed } > 1 ||
                                                gestureIndicatorType != null
                                            ) {
                                                hasMovedOrDragged = true
                                                break
                                            }
                                        }
                                    }
                                } catch (_: androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException) {
                                    // Long press triggered only if user held still without dragging
                                    if (!hasMovedOrDragged && gestureIndicatorType == null && exoPlayer.isPlaying) {
                                        isHolding = true
                                        speedBeforeLongPress = exoPlayer.playbackParameters.speed
                                        exoPlayer.setPlaybackSpeed(2.0f)
                                        isLongPressFastForwarding = true
                                    }
                                }

                                if (isHolding) {
                                    // Keep playing at 2.0x until pointer is released
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                        if (change == null || !change.pressed) {
                                            break
                                        }
                                    }
                                    // Pointer released: restore previous playback speed
                                    exoPlayer.setPlaybackSpeed(speedBeforeLongPress)
                                    isLongPressFastForwarding = false
                                }
                            }
                        }
                        .pointerInput(isScreenLocked) {
                            detectTapGestures(
                                onTap = {
                                    isControllerVisible = !isControllerVisible
                                },
                                onDoubleTap = if (isScreenLocked) null else { tapOffset: androidx.compose.ui.geometry.Offset ->
                                    val width = size.width.toFloat()
                                    val x = tapOffset.x
                                    val leftBoundary = width * 0.35f
                                    val rightBoundary = width * 0.65f

                                    // If guest in W2G, mark independent playback (watching on own)
                                    if (viewModel.isAniFam && viewModel.activeW2GRoom != null && !viewModel.isHostingW2G) {
                                        viewModel.isGuestWatchingOnOwn = true
                                    }

                                    when {
                                        x < leftBoundary -> {
                                            // Left side: rewind 10 seconds (matches AniFam official player)
                                            val current = exoPlayer.currentPosition
                                            val target = (current - 10000L).coerceAtLeast(0L)
                                            exoPlayer.seekTo(target)
                                            if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                                val posSec = (target / 1000).toInt().coerceAtLeast(0)
                                                viewModel.syncW2GPlayback("seek", posSec)
                                            }
                                            doubleTapActionSide = "left"
                                            doubleTapActionText = "-10s"
                                            gestureAnimTrigger = System.currentTimeMillis()
                                        }
                                        x > rightBoundary -> {
                                            // Right side: forward 10 seconds
                                            val current = exoPlayer.currentPosition
                                            val dur = exoPlayer.duration
                                            val target = if (dur > 0) (current + 10000L).coerceAtMost(dur) else current + 10000L
                                            exoPlayer.seekTo(target)
                                            if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                                val posSec = (target / 1000).toInt().coerceAtLeast(0)
                                                viewModel.syncW2GPlayback("seek", posSec)
                                            }
                                            doubleTapActionSide = "right"
                                            doubleTapActionText = "+10s"
                                            gestureAnimTrigger = System.currentTimeMillis()
                                        }
                                        else -> {
                                            // Center: toggle play / pause (stop video)
                                            if (exoPlayer.isPlaying) {
                                                exoPlayer.pause()
                                                viewModel.isPlaying = false
                                                if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                                    val posSec = (exoPlayer.currentPosition / 1000).toInt().coerceAtLeast(0)
                                                    viewModel.syncW2GPlayback("pause", posSec)
                                                }
                                                doubleTapActionSide = "center"
                                                doubleTapActionText = "PAUSE"
                                            } else {
                                                exoPlayer.play()
                                                viewModel.isPlaying = true
                                                if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                                    val posSec = (exoPlayer.currentPosition / 1000).toInt().coerceAtLeast(0)
                                                    viewModel.syncW2GPlayback("play", posSec)
                                                }
                                                doubleTapActionSide = "center"
                                                doubleTapActionText = "PLAY"
                                            }
                                            gestureAnimTrigger = System.currentTimeMillis()
                                        }
                                    }
                                }
                            )
                        }
                )

                // Double-Tap Animated Feedback Badges
                LaunchedEffect(gestureAnimTrigger) {
                    if (gestureAnimTrigger > 0L) {
                        delay(750)
                        doubleTapActionSide = null
                        doubleTapActionText = null
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = doubleTapActionSide != null,
                    enter = fadeIn(tween(150)) + scaleIn(tween(150)),
                    exit = fadeOut(tween(250)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        when (doubleTapActionSide) {
                            "left" -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .fillMaxWidth(0.38f)
                                        .align(Alignment.CenterStart)
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(Color.White.copy(alpha = 0.22f), Color.Transparent)
                                            )
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(
                                            Icons.Filled.Replay5,
                                            contentDescription = "Rewind 5s",
                                            tint = Color.White,
                                            modifier = Modifier.size(46.dp)
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = doubleTapActionText ?: "-5s",
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                            "right" -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .fillMaxWidth(0.38f)
                                        .align(Alignment.CenterEnd)
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(Color.Transparent, Color.White.copy(alpha = 0.22f))
                                            )
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(
                                            Icons.Filled.Forward10,
                                            contentDescription = "Forward 10s",
                                            tint = Color.White,
                                            modifier = Modifier.size(46.dp)
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = doubleTapActionText ?: "+10s",
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                            "center" -> {
                                Box(
                                    modifier = Modifier
                                        .size(80.dp)
                                        .align(Alignment.Center)
                                        .background(Color.Black.copy(alpha = 0.65f), shape = RoundedCornerShape(20.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(
                                            if (viewModel.isPlaying) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                            contentDescription = "Play/Pause Toggle",
                                            tint = Color.White,
                                            modifier = Modifier.size(40.dp)
                                        )
                                        Text(
                                            text = doubleTapActionText ?: "",
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 1.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Long-Press 2X Speed HUD Pill Overlay (YouTube / MX Player style)
                androidx.compose.animation.AnimatedVisibility(
                    visible = isLongPressFastForwarding,
                    enter = fadeIn(tween(120)) + scaleIn(tween(120)),
                    exit = fadeOut(tween(200)),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 28.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.Black.copy(alpha = 0.75f))
                            .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.FastForward,
                                contentDescription = "2x Speed",
                                tint = Color(0xFF2DD4BF),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "2X Speed",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.5.sp
                            )
                        }
                    }
                }

                // Long-Press 2X Speed HUD Pill Overlay (YouTube / MX Player style)
                androidx.compose.animation.AnimatedVisibility(
                    visible = isLongPressFastForwarding,
                    enter = fadeIn(tween(120)) + scaleIn(tween(120)),
                    exit = fadeOut(tween(200)),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 28.dp)
                ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black.copy(alpha = 0.75f))
                    .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.FastForward,
                        contentDescription = "2x Speed",
                        tint = Color(0xFF2DD4BF),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "2X Speed",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    )
                }
            }
        }

        // Swipe Gesture HUD Overlay (Compact top pill: Volume 0-200% & Brightness 0-100%)
                GestureIndicatorHud(
                    gestureIndicatorType = gestureIndicatorType,
                    gestureIndicatorValue = gestureIndicatorValue,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 28.dp)
                )

                // Custom Compose Playback Controller Overlay
                androidx.compose.animation.AnimatedVisibility(
                    visible = isControllerVisible && !isInPip,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (isFullscreen && isScreenLocked) {
                        // Locked Fullscreen Mode
                        Box(modifier = Modifier.fillMaxSize()) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .padding(start = 24.dp)
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.65f))
                                    .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                                    .clickable { isScreenLocked = false },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = "Unlock Screen",
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    } else if (isFullscreen) {
                        // Fullscreen Controls Overlay (Matches Reference Image 3)
                        Box(modifier = Modifier.fillMaxSize()) {
                            // Top Bar: Back, Title + Episode Subtitle, Night Mode, Lock, HW Badge, Settings
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.TopStart)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(Color.Black.copy(alpha = 0.8f), Color.Transparent)
                                        )
                                    )
                                    .statusBarsPadding()
                                    .clickable(enabled = false) {}
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f, fill = false)
                                ) {
                                    IconButton(onClick = {
                                        val activity = context as? android.app.Activity
                                        if (!subject.isTvShow) {
                                            viewModel.playInfo = null
                                            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                                            activity?.window?.decorView?.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
                                        } else {
                                            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                            activity?.window?.decorView?.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
                                        }
                                    }) {
                                        Icon(
                                            imageVector = Icons.Filled.ArrowBack,
                                            contentDescription = "Exit Fullscreen",
                                            tint = Color.White
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Column {
                                        Text(
                                            text = subject.name,
                                            color = Color.White,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val epSub = if (subject.isTvShow) {
                                            viewModel.currentEpisode?.let { ep ->
                                                "${ep.episodeNumber}. ${ep.title.ifEmpty { "E${ep.episodeNumber}" }}"
                                            } ?: "Season ${viewModel.selectedSeason}"
                                        } else null
                                        if (epSub != null) {
                                            Text(
                                                text = epSub,
                                                color = Color.White.copy(alpha = 0.7f),
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    // Cast to TV button
                                    IconButton(onClick = {
                                        if (castButtonRef != null) {
                                            castButtonRef?.performClick()
                                        } else {
                                            Toast.makeText(context, "Searching for Cast devices...", Toast.LENGTH_SHORT).show()
                                        }
                                    }) {
                                        Icon(
                                            imageVector = if (isCastConnected) Icons.Filled.CastConnected else Icons.Filled.Cast,
                                            contentDescription = "Cast to TV",
                                            tint = if (isCastConnected) Color(0xFF10B981) else Color.White,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }

                                    // Night mode / Screen Dim
                                    IconButton(onClick = { isNightMode = !isNightMode }) {
                                        Icon(
                                            imageVector = Icons.Filled.Bedtime,
                                            contentDescription = "Night Mode",
                                            tint = if (isNightMode) Color(0xFFFBBF24) else Color.White,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }

                                    // Lock Screen Controls
                                    IconButton(onClick = { isScreenLocked = true }) {
                                        Icon(
                                            imageVector = Icons.Filled.LockOpen,
                                            contentDescription = "Lock Screen",
                                            tint = Color.White,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }

                                    // HW / SW Decoder Badge Toggle
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (isHardwareDecoder) Color.White.copy(alpha = 0.18f) else CinematicRed.copy(alpha = 0.35f),
                                        border = BorderStroke(1.dp, if (isHardwareDecoder) Color.White.copy(alpha = 0.35f) else CinematicRed),
                                        modifier = Modifier
                                            .padding(horizontal = 4.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .clickable {
                                                isHardwareDecoder = !isHardwareDecoder
                                                val modeName = if (isHardwareDecoder) "Hardware Decoder (HW)" else "Software Decoder (SW)"
                                                Toast.makeText(context, modeName, Toast.LENGTH_SHORT).show()
                                            }
                                    ) {
                                        Text(
                                            text = if (isHardwareDecoder) "HW" else "SW",
                                            color = Color.White,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }

                            // Center Controls: Rewind 10s, Large Play/Pause, Forward 10s
                            Row(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .clickable(enabled = false) {},
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(48.dp)
                            ) {
                                // -10s
                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.45f))
                                        .clickable {
                                            val target = (exoPlayer.currentPosition - 10000L).coerceAtLeast(0L)
                                            exoPlayer.seekTo(target)
                                            currentProgressMs = target
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Replay10,
                                        contentDescription = "Rewind 10s",
                                        tint = Color.White,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }

                                // Center Play / Pause (Large)
                                Box(
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.28f))
                                        .clickable {
                                            if (exoPlayer.isPlaying) {
                                                exoPlayer.pause()
                                                viewModel.isPlaying = false
                                            } else {
                                                exoPlayer.play()
                                                viewModel.isPlaying = true
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (viewModel.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                        contentDescription = "Play/Pause",
                                        tint = Color.White,
                                        modifier = Modifier.size(42.dp)
                                    )
                                }

                                // +10s
                                Box(
                                    modifier = Modifier
                                        .size(52.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.45f))
                                        .clickable {
                                            val target = (exoPlayer.currentPosition + 10000L).coerceAtMost(durationMs)
                                            exoPlayer.seekTo(target)
                                            currentProgressMs = target
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Forward10,
                                        contentDescription = "Forward 10s",
                                        tint = Color.White,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                            }

                            // Center Buffering Spinner
                            if (streamUrl.isEmpty() || isBuffering || viewModel.isPlaybackLoading) {
                                CircularProgressIndicator(
                                    color = CinematicRed,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(52.dp)
                                )
                            }

                            // Floating "Next Episode" Button based on user timing preference
                            val playerPrefs = remember { com.example.data.preferences.PreferencesManager(context) }
                            val remainingMs = durationMs - currentProgressMs
                            val isTvShow = subject.isTvShow || viewModel.episodesList.isNotEmpty()
                            val currentEp = viewModel.currentEpisode
                            val hasNextEp = remember(currentEp, viewModel.episodesList) {
                                if (currentEp != null) {
                                    val idx = viewModel.episodesList.indexOfFirst { it.episodeNumber == currentEp.episodeNumber }
                                    idx != -1 && idx < viewModel.episodesList.size - 1
                                } else false
                            }
                            val nextEpThresholdMs = when (playerPrefs.nextEpisodeTimingMode) {
                                "from_start" -> Long.MAX_VALUE
                                "custom" -> playerPrefs.nextEpisodeCustomMinutes.coerceIn(1, 30) * 60_000L
                                else -> 300_000L
                            }
                            val shouldShowNextEp = isTvShow && hasNextEp && durationMs > 0 &&
                                (playerPrefs.nextEpisodeTimingMode == "from_start" || remainingMs in 1L..nextEpThresholdMs)

                            if (shouldShowNextEp) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(end = 24.dp, bottom = 96.dp)
                                        .clip(RoundedCornerShape(24.dp))
                                        .background(Color.Black.copy(alpha = 0.85f))
                                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(24.dp))
                                        .clickable { viewModel.playNextEpisode() }
                                        .padding(horizontal = 18.dp, vertical = 10.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "Next Episode",
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Filled.SkipNext,
                                            contentDescription = "Next Episode",
                                            tint = CinematicRed,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }

                            // Bottom Controls: Scrub Bar + Quick Actions Bar
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.BottomStart)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f))
                                        )
                                    )
                                    .navigationBarsPadding()
                                    .clickable(enabled = false) {}
                                    .padding(bottom = 6.dp)
                            ) {
                                // Floating Seek Preview Popup
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = isSeeking,
                                    enter = fadeIn(tween(120)) + scaleIn(tween(120)),
                                    exit = fadeOut(tween(120))
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 24.dp),
                                        verticalAlignment = Alignment.Bottom
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp)
                                        ) {
                                            SeekPreviewPopup(
                                                seekMs = seekPositionMs,
                                                fraction = seekFraction,
                                                previewPlayer = previewPlayer
                                            )
                                        }
                                    }
                                }

                                // Timeline Row: Time Left, Slider, Duration Right
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = formatTime(if (isSeeking) seekPositionMs else currentProgressMs),
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    )

                                    VideoProgressBar(
                                        currentPositionMs = if (isSeeking) seekPositionMs else currentProgressMs,
                                        durationMs = durationMs,
                                        onSeek = { seekPositionMs = it },
                                        onSeekFinished = { targetMs ->
                                            lastSeekFinishedTime = System.currentTimeMillis()
                                            currentProgressMs = targetMs
                                            exoPlayer.seekTo(targetMs)
                                        },
                                        onSeekingChanged = { seeking, ms, frac ->
                                            isSeeking = seeking
                                            if (seeking) isControllerVisible = true
                                            seekPositionMs = ms
                                            seekFraction = frac
                                        },
                                        enabled = true,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 12.dp)
                                    )

                                    Text(
                                        text = formatTime(durationMs),
                                        color = Color.White.copy(alpha = 0.8f),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }

                                // Fullscreen Quick Actions Row (Audio, Subtitle, Speed, PIP, Quality, Fit, Episodes)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceEvenly
                                ) {
                                    // 1. Audio
                                    val audioLabel = viewModel.selectedResource?.name?.replace("dub", "", ignoreCase = true)?.trim()?.takeIf { it.isNotEmpty() } ?: "Auto"
                                    FullscreenQuickActionButton(
                                        icon = Icons.Filled.GraphicEq,
                                        label = audioLabel,
                                        onClick = { activeSheet = "language" }
                                    )

                                    // 2. Subtitle
                                    val subLabel = viewModel.selectedSubtitle?.language?.take(6) ?: "None"
                                    FullscreenQuickActionButton(
                                        icon = Icons.Filled.Subtitles,
                                        label = subLabel,
                                        onClick = { activeSheet = "subtitle" }
                                    )

                                    // 3. Playback Speed
                                    val currentSpeed = exoPlayer.playbackParameters.speed
                                    val speedLabel = if (currentSpeed == 1.0f) "1.0x" else "${currentSpeed}x"
                                    FullscreenQuickActionButton(
                                        icon = Icons.Filled.Speed,
                                        label = speedLabel,
                                        onClick = { activeSheet = "speed" }
                                    )

                                    // 4. PIP
                                    FullscreenQuickActionButton(
                                        icon = Icons.Filled.PictureInPictureAlt,
                                        label = "PIP",
                                        onClick = {
                                            val activity = context as? android.app.Activity
                                            if (activity != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                                activity.enterPictureInPictureMode(
                                                    android.app.PictureInPictureParams.Builder().build()
                                                )
                                            }
                                        }
                                    )

                                    // 5. Video Quality
                                    val qName = viewModel.selectedStream?.quality?.takeIf { it.isNotEmpty() } ?: "Auto"
                                    FullscreenQuickActionButton(
                                        badge = if (qName.contains("1080") || qName.contains("4k", ignoreCase = true)) "HD" else "SD",
                                        label = qName,
                                        onClick = { activeSheet = "quality" }
                                    )

                                    // 6. Fit / Aspect Ratio
                                    val fitText = when (currentResizeMode) {
                                        androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom"
                                        androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Stretch"
                                        else -> "Fit"
                                    }
                                    FullscreenQuickActionButton(
                                        icon = Icons.Filled.AspectRatio,
                                        label = fitText,
                                        onClick = {
                                            currentResizeMode = when (currentResizeMode) {
                                                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
                                                else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                                            }
                                            mainPlayerViewRef?.resizeMode = currentResizeMode
                                        }
                                    )

                                    // 7. Episodes Button
                                    if (subject.isTvShow || viewModel.episodesList.isNotEmpty()) {
                                        FullscreenQuickActionButton(
                                            icon = Icons.AutoMirrored.Filled.PlaylistPlay,
                                            label = "Episodes",
                                            onClick = { activeSheet = "episodes" }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        // Portrait Mode Controller
                        Box(modifier = Modifier.fillMaxSize()) {
                            // Top Bar: Back button on the left, Settings gear on the right
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.TopStart)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(Color.Black.copy(alpha = 0.5f), Color.Transparent)
                                        )
                                    )
                                    .statusBarsPadding()
                                    .clickable(enabled = false) {} // block click-through
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                if (viewModel.activeW2GRoom == null) {
                                    IconButton(onClick = {
                                        if (viewModel.activeW2GRoom != null) {
                                            viewModel.leaveActiveW2GRoom()
                                            viewModel.selectedSubject = null
                                        }
                                        viewModel.playInfo = null
                                        val activity = context as? android.app.Activity
                                        if (activity != null) {
                                            activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                                            activity.window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
                                        }
                                    }) {
                                        Icon(
                                            Icons.Filled.ArrowBack,
                                            contentDescription = "Close Player",
                                            tint = Color.White
                                        )
                                    }
                                } else {
                                    Spacer(modifier = Modifier.size(36.dp))
                                }
                                
                                // Top Right Icons: Sync with host, Download, Settings
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (viewModel.isAniFam && viewModel.activeW2GRoom != null && !viewModel.isHostingW2G && viewModel.isGuestWatchingOnOwn) {
                                        Surface(
                                            shape = RoundedCornerShape(16.dp),
                                            color = Color(0xFFEF4444),
                                            modifier = Modifier
                                                .padding(end = 8.dp)
                                                .clip(RoundedCornerShape(16.dp))
                                                .clickable {
                                                    viewModel.isGuestWatchingOnOwn = false
                                                    val state = viewModel.activeW2GRoom?.state
                                                    val targetPosMs = (state?.positionSeconds ?: 0) * 1000L
                                                    exoPlayer.seekTo(targetPosMs)
                                                    val hostPlaying = state?.playing == true
                                                    exoPlayer.playWhenReady = hostPlaying
                                                    viewModel.isPlaying = hostPlaying
                                                }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Refresh,
                                                    contentDescription = "Sync with host",
                                                    tint = Color.White,
                                                    modifier = Modifier.size(13.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = "Sync with host",
                                                    color = Color.White,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }

                                    if (viewModel.activeW2GRoom == null) {
                                        IconButton(onClick = {
                                            if (castButtonRef != null) {
                                                castButtonRef?.performClick()
                                            } else {
                                                Toast.makeText(context, "Searching for Cast devices...", Toast.LENGTH_SHORT).show()
                                            }
                                        }) {
                                            Icon(
                                                imageVector = if (isCastConnected) Icons.Filled.CastConnected else Icons.Filled.Cast,
                                                contentDescription = "Cast to TV",
                                                tint = if (isCastConnected) Color(0xFF10B981) else Color.White,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }

                                        IconButton(onClick = {
                                            showPlayerDownloadQualitySheet = true
                                        }) {
                                            Icon(
                                                Icons.Filled.Download,
                                                contentDescription = "Download Video",
                                                tint = Color.White
                                            )
                                        }
                                    }
                                    
                                    if (viewModel.activeW2GRoom == null) {
                                        IconButton(onClick = {
                                            activeSheet = "player_settings"
                                        }) {
                                            Icon(
                                                Icons.Filled.Settings,
                                                contentDescription = "Player Settings",
                                                tint = Color.White
                                            )
                                        }
                                    }
                                }
                            }

                            // Center Buffering Spinner (if loading)
                            if (streamUrl.isEmpty() || isBuffering || viewModel.isPlaybackLoading) {
                                CircularProgressIndicator(
                                    color = CinematicRed,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(48.dp)
                                )
                            }

                            // Bottom Controls: Floating Seek Preview + Controls Row
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.BottomStart)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))
                                        )
                                    )
                                    .clickable(enabled = false) {} // block click-through
                            ) {
                                // Floating Seek Preview Popup
                                androidx.compose.animation.AnimatedVisibility(
                                    visible = isSeeking,
                                    enter = fadeIn(tween(120)) + scaleIn(tween(120)),
                                    exit = fadeOut(tween(120))
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp),
                                        verticalAlignment = Alignment.Bottom
                                    ) {
                                        Spacer(modifier = Modifier.size(32.dp))
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(horizontal = 8.dp)
                                        ) {
                                            SeekPreviewPopup(
                                                seekMs = seekPositionMs,
                                                fraction = seekFraction,
                                                previewPlayer = previewPlayer
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(120.dp))
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Play/Pause Button
                                    IconButton(
                                        onClick = {
                                            if (viewModel.isAniFam && viewModel.activeW2GRoom != null && !viewModel.isHostingW2G) {
                                                viewModel.isGuestWatchingOnOwn = true
                                            }
                                            if (exoPlayer.isPlaying) {
                                                exoPlayer.pause()
                                                viewModel.isPlaying = false
                                                if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                                    val posSec = (exoPlayer.currentPosition / 1000).toInt().coerceAtLeast(0)
                                                    viewModel.syncW2GPlayback("pause", posSec)
                                                }
                                            } else {
                                                exoPlayer.play()
                                                viewModel.isPlaying = true
                                                if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                                    val posSec = (exoPlayer.currentPosition / 1000).toInt().coerceAtLeast(0)
                                                    viewModel.syncW2GPlayback("play", posSec)
                                                }
                                            }
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            if (viewModel.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                            contentDescription = "Play/Pause",
                                            tint = Color.White,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }

                                    // Video Progress Bar
                                    VideoProgressBar(
                                        currentPositionMs = if (isSeeking) seekPositionMs else currentProgressMs,
                                        durationMs = durationMs,
                                        onSeek = { seekPositionMs = it },
                                        onSeekFinished = { targetMs ->
                                            lastSeekFinishedTime = System.currentTimeMillis()
                                            currentProgressMs = targetMs
                                            if (viewModel.isAniFam && viewModel.activeW2GRoom != null && !viewModel.isHostingW2G) {
                                                viewModel.isGuestWatchingOnOwn = true
                                            }
                                            exoPlayer.seekTo(targetMs)
                                            if (viewModel.isAniFam && viewModel.activeW2GRoom != null && viewModel.isHostingW2G) {
                                                val posSec = (targetMs / 1000).toInt().coerceAtLeast(0)
                                                viewModel.syncW2GPlayback("seek", posSec)
                                            }
                                        },
                                        onSeekingChanged = { seeking, ms, frac ->
                                            isSeeking = seeking
                                            if (seeking) {
                                                isControllerVisible = true
                                            }
                                            seekPositionMs = ms
                                            seekFraction = frac
                                        },
                                        enabled = true,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 8.dp)
                                    )

                                    // Position / Duration text
                                    Text(
                                        text = "${formatTime(if (isSeeking) seekPositionMs else currentProgressMs)}/${formatTime(durationMs)}",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium
                                    )

                                    Spacer(modifier = Modifier.width(12.dp))

                                    // PIP Button
                                    IconButton(
                                        onClick = {
                                            val activity = context as? android.app.Activity
                                            if (activity != null) {
                                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                                    activity.enterPictureInPictureMode(
                                                        android.app.PictureInPictureParams.Builder().build()
                                                    )
                                                }
                                            }
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Filled.PictureInPicture,
                                            contentDescription = "PiP Mode",
                                            tint = Color.White,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(8.dp))

                                    // Fullscreen Toggle Button
                                    IconButton(
                                        onClick = {
                                            val activity = context as? android.app.Activity
                                            if (activity != null) {
                                                activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                                                activity.window.decorView.systemUiVisibility = (
                                                    android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                                                    or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                                    or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                                )
                                            }
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Fullscreen,
                                            contentDescription = "Toggle Fullscreen",
                                            tint = Color.White,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // AniFam Floating "Skip Intro" Button (hidden if disabled or if Next Episode button is active to prevent overlap)
                val skipPlayerPrefs = remember { com.example.data.preferences.PreferencesManager(context) }
                val isTvShowForSkip = subject.isTvShow || viewModel.episodesList.isNotEmpty()
                val currentEpForSkip = viewModel.currentEpisode
                val hasNextEpForSkip = remember(currentEpForSkip, viewModel.episodesList) {
                    if (currentEpForSkip != null) {
                        val idx = viewModel.episodesList.indexOfFirst { it.episodeNumber == currentEpForSkip.episodeNumber }
                        idx != -1 && idx < viewModel.episodesList.size - 1
                    } else false
                }
                val remainingMsForSkip = durationMs - currentProgressMs
                val nextEpWindowMs = when (skipPlayerPrefs.nextEpisodeTimingMode) {
                    "from_start" -> Long.MAX_VALUE
                    "custom" -> skipPlayerPrefs.nextEpisodeCustomMinutes.coerceIn(1, 30) * 60_000L
                    else -> 300_000L
                }
                val isNextButtonShowing = isTvShowForSkip && hasNextEpForSkip && durationMs > 0 &&
                    (skipPlayerPrefs.nextEpisodeTimingMode == "from_start" || remainingMsForSkip in 1L..nextEpWindowMs)

                val introStartSec = playInfo.skipIntroStartSec
                val introEndSec = playInfo.skipIntroEndSec
                if (viewModel.isAniFam &&
                    skipPlayerPrefs.skipIntroEnabled &&
                    !isNextButtonShowing &&
                    !isInPip &&
                    !(isFullscreen && isScreenLocked) &&
                    introStartSec != null &&
                    introEndSec != null &&
                    introEndSec > introStartSec &&
                    currentProgressMs in (introStartSec * 1000L) until (introEndSec * 1000L)
                ) {
                    val skipBottomPadding = when {
                        isControllerVisible && isFullscreen -> 96.dp
                        isControllerVisible -> 56.dp
                        else -> 24.dp
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 24.dp, bottom = skipBottomPadding)
                            .clip(RoundedCornerShape(24.dp))
                            .background(Color.Black.copy(alpha = 0.85f))
                            .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(24.dp))
                            .clickable {
                                exoPlayer.seekTo(introEndSec * 1000L)
                                currentProgressMs = introEndSec * 1000L
                            }
                            .padding(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Skip Intro",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Filled.SkipNext,
                                contentDescription = "Skip Intro",
                                tint = CinematicRed,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // Transparent click catcher overlay on player view when bottom sheet is active
                if (activeSheet != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable { activeSheet = null }
                    )
                }
                // Center loading spinner when controls are hidden and stream is still fetching/buffering
                if (!isControllerVisible && (streamUrl.isEmpty() || isBuffering || viewModel.isPlaybackLoading)) {
                    CircularProgressIndicator(
                        color = CinematicRed,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                // Playback error / stream refresh banner (kept above the spinner)
                if (playbackError != null || viewModel.streamRefreshError != null) {
                    Text(
                        text = playbackError ?: viewModel.streamRefreshError ?: "",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 24.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.75f))
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
        }

        // Portrait Details panel scroll container at bottom (only in portrait mode)
        if (!isFullscreen && !isInPip) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (activeSheet != null) {
                    // Player Controller Panels (Subtitles, Dubs & Resolutions)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(ObsidianDark)
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 16.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            // Header row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = when (activeSheet) {
                                        "player_settings" -> "Playback Settings"
                                        "language" -> "Select language"
                                        "season" -> "${viewModel.seasonsList.size} seasons"
                                        "subtitle" -> "Select subtitle"
                                        "quality" -> "Select quality"
                                        "speed" -> "Playback speed"
                                        "episodes" -> "All episodes"
                                        else -> ""
                                    },
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFE2E8F0)
                                )
                                IconButton(onClick = { activeSheet = null }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color(0xFF94A3B8))
                                }
                            }
                            
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 12.dp),
                                color = Color.Gray.copy(alpha = 0.2f)
                            )
                            
                            if (activeSheet == "player_settings") {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    // 0. Cast to TV
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { castButtonRef?.performClick() }
                                            .padding(vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                imageVector = if (isCastConnected) Icons.Filled.CastConnected else Icons.Filled.Cast,
                                                contentDescription = null,
                                                tint = if (isCastConnected) Color(0xFF10B981) else Color.White,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Spacer(modifier = Modifier.width(16.dp))
                                            Text("Cast to TV", color = Color.White, fontSize = 14.sp)
                                        }
                                        Text(
                                            text = if (isCastConnected) "Connected (Playing on TV)" else "Not connected",
                                            color = if (isCastConnected) Color(0xFF10B981) else CinematicRed,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }

                                    // 1. Audio Dub Language
                                    val currentDub = viewModel.selectedResource?.name ?: if (viewModel.isAniFam) "Sub" else "Original"
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { activeSheet = "language" }
                                            .padding(vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Filled.VolumeUp, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                            Spacer(modifier = Modifier.width(16.dp))
                                            Text(if (viewModel.isAniFam) "Audio / Track" else "Audio Dub Language", color = Color.White, fontSize = 14.sp)
                                        }
                                        Text(currentDub, color = CinematicRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    }

                                    // 2. Subtitles
                                    val currentSub = viewModel.selectedSubtitle?.language ?: "Off"
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { activeSheet = "subtitle" }
                                            .padding(vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Filled.ClosedCaption, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                            Spacer(modifier = Modifier.width(16.dp))
                                            Text("Subtitles", color = Color.White, fontSize = 14.sp)
                                        }
                                        Text(currentSub, color = CinematicRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    }

                                    // 3. Playback Speed
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { activeSheet = "speed" }
                                            .padding(vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Filled.Speed, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                            Spacer(modifier = Modifier.width(16.dp))
                                            Text("Playback Speed", color = Color.White, fontSize = 14.sp)
                                        }
                                        Text("${selectedSpeed}x", color = CinematicRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    }

                                    // 4. Video Quality
                                    val currentQuality = viewModel.selectedStream?.quality ?: "Auto"
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { activeSheet = "quality" }
                                            .padding(vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Filled.Settings, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                            Spacer(modifier = Modifier.width(16.dp))
                                            Text("Video Quality", color = Color.White, fontSize = 14.sp)
                                        }
                                        Text(currentQuality, color = CinematicRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    }

                                    // 5. Episodes List
                                    if (subject.isTvShow) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { activeSheet = "episodes" }
                                                .padding(vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Filled.MenuBook, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                                Spacer(modifier = Modifier.width(16.dp))
                                                Text("Episodes List", color = Color.White, fontSize = 14.sp)
                                            }
                                            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(20.dp))
                                        }
                                    }
                                }
                            } else {
                                val itemsList = when (activeSheet) {
                                    "language" -> effectiveDetectors.ifEmpty { subject.resourceDetectors }
                                    "season" -> viewModel.seasonsList
                                    "subtitle" -> listOf("None") + playInfo.subTitleList.map { it.language }
                                    "quality" -> playInfo.streamList
                                    "speed" -> listOf("0.5x", "0.75x", "1.0x (Normal)", "1.25x", "1.5x", "2.0x")
                                    "episodes" -> viewModel.episodesList
                                    else -> emptyList()
                                }
                                
                                val cols = if (activeSheet == "episodes") 4 else 2
                                val chunked = itemsList.chunked(cols)
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    chunked.forEach { rowItems ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            rowItems.forEach { item ->
                                                val isSelected = when (activeSheet) {
                                                    "language" -> viewModel.selectedResource == item
                                                    "season" -> viewModel.selectedSeason == item
                                                    "subtitle" -> if (item == "None") viewModel.selectedSubtitle == null else viewModel.selectedSubtitle?.language == item
                                                    "quality" -> viewModel.selectedStream?.quality == (item as com.example.data.model.StreamItem).quality
                                                    "speed" -> {
                                                        val currentSpeed = exoPlayer.playbackParameters.speed
                                                        val itemSpeed = when (item as String) {
                                                            "0.5x" -> 0.5f
                                                            "0.75x" -> 0.75f
                                                            "1.0x (Normal)" -> 1.0f
                                                            "1.25x" -> 1.25f
                                                            "1.5x" -> 1.5f
                                                            "2.0x" -> 2.0f
                                                            else -> 1.0f
                                                        }
                                                        Math.abs(currentSpeed - itemSpeed) < 0.05f
                                                    }
                                                    "episodes" -> viewModel.currentEpisode?.episodeId == (item as com.example.data.model.Episode).episodeId
                                                    else -> false
                                                }
                                                
                                                Button(
                                                    onClick = {
                                                        when (activeSheet) {
                                                            "language" -> switchLanguage(item as com.example.data.model.ResourceDetector)
                                                            "season" -> viewModel.loadEpisodesForSeason(item as Int)
                                                            "subtitle" -> {
                                                                if (item == "None") {
                                                                    viewModel.selectedSubtitle = null
                                                                } else {
                                                                    val found = playInfo.subTitleList.find { it.language == item }
                                                                    if (found != null) viewModel.selectedSubtitle = found
                                                                }
                                                            }
                                                            "quality" -> {
                                                                val prevPos = exoPlayer.currentPosition
                                                                if (prevPos > 0) {
                                                                    viewModel.playbackProgressMs = prevPos
                                                                }
                                                                val streamItem = item as com.example.data.model.StreamItem
                                                                viewModel.selectedStream = streamItem
                                                                viewModel.setDefaultStreamQualityPref(streamItem.quality)
                                                                android.widget.Toast.makeText(context, "Quality: ${streamItem.quality}", android.widget.Toast.LENGTH_SHORT).show()
                                                            }
                                                            "speed" -> {
                                                                val speedVal = when (item as String) {
                                                                    "0.5x" -> 0.5f
                                                                    "0.75x" -> 0.75f
                                                                    "1.0x (Normal)" -> 1.0f
                                                                    "1.25x" -> 1.25f
                                                                    "1.5x" -> 1.5f
                                                                    "2.0x" -> 2.0f
                                                                    else -> 1.0f
                                                                }
                                                                selectedSpeed = speedVal
                                                            }
                                                            "episodes" -> {
                                                                viewModel.selectEpisode(item as com.example.data.model.Episode)
                                                            }
                                                        }
                                                        activeSheet = null
                                                    },
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = if (isSelected) Color(0xFF115E59) else Color(0xFF2D2D30)
                                                    ),
                                                    shape = RoundedCornerShape(8.dp),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(48.dp)
                                                ) {
                                                    Text(
                                                        text = when (activeSheet) {
                                                            "language" -> (item as com.example.data.model.ResourceDetector).name
                                                            "season" -> "Season ${(item as Int).toString().padStart(2, '0')}"
                                                            "subtitle" -> item as String
                                                            "quality" -> (item as com.example.data.model.StreamItem).quality
                                                            "speed" -> item as String
                                                            "episodes" -> (item as com.example.data.model.Episode).episodeNumber.toString().padStart(2, '0')
                                                            else -> ""
                                                        },
                                                        color = if (isSelected) Color(0xFF2DD4BF) else Color.White,
                                                        fontSize = 13.sp,
                                                        fontWeight = FontWeight.Medium
                                                    )
                                                }
                                            }
                                            if (rowItems.size < cols) {
                                                Spacer(modifier = Modifier.weight((cols - rowItems.size).toFloat()))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (viewModel.isAniFam && viewModel.activeW2GRoom != null) {
                    // Dedicated W2G Watch Party Screen (matches image 2)
                    W2GPartyPlayerBottomView(
                        room = viewModel.activeW2GRoom!!,
                        viewModel = viewModel,
                        context = context,
                        onSyncWithHost = {
                            viewModel.isGuestWatchingOnOwn = false
                            val state = viewModel.activeW2GRoom?.state
                            val targetPosMs = (state?.positionSeconds ?: 0) * 1000L
                            exoPlayer.seekTo(targetPosMs)
                            val hostPlaying = state?.playing == true
                            exoPlayer.playWhenReady = hostPlaying
                            viewModel.isPlaying = hostPlaying
                        }
                    )
                } else {
                    // Normal Portrait Details & Episodes Section
                    val isFavWatch by viewModel.isFavoriteFlow(subject.id).collectAsState(false)
                    var isDescExpanded by remember(subject.id) { mutableStateOf(false) }
                    var isDescOverflowing by remember(subject.id) { mutableStateOf(false) }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(ObsidianDark)
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 16.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        var showInfoExpanded by remember(subject.id) { mutableStateOf(false) }
                        var showAllEpisodesGrid by remember(subject.id, viewModel.selectedSeason) { mutableStateOf(false) }
                        BackHandler(enabled = showInfoExpanded || showAllEpisodesGrid) {
                            when {
                                showInfoExpanded -> showInfoExpanded = false
                                showAllEpisodesGrid -> showAllEpisodesGrid = false
                            }
                        }

                        if (showInfoExpanded) {
                            // MovieBox-style "More details" panel
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "More details",
                                    color = TextPrimary,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                IconButton(
                                    onClick = { showInfoExpanded = false },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Close details",
                                        tint = TextPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 20.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                coil.compose.AsyncImage(
                                    model = com.example.util.ImageOptimizer.getOptimalUrl(subject.poster, 240),
                                    contentDescription = subject.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .width(78.dp)
                                        .height(110.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(ObsidianCard)
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = subject.name,
                                        color = TextPrimary,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    val detailMeta = buildList {
                                        if (!subject.year.isNullOrBlank() && subject.year != "Not available") add(subject.year)
                                        subject.genres.take(2).forEach { if (it.isNotBlank()) add(it) }
                                        if (subject.isTvShow && viewModel.seasonsList.isNotEmpty()) {
                                            val sc = viewModel.seasonsList.size
                                            add("$sc ${if (sc == 1) "season" else "seasons"}")
                                        } else if (!subject.duration.isNullOrBlank() && subject.duration != "Not available") {
                                            add(subject.duration)
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (!subject.rating.isNullOrBlank() && subject.rating != "Not available" && subject.rating != "0" && subject.rating != "0.0") {
                                            Text(
                                                text = "★ ${subject.rating}",
                                                color = Color(0xFFFACC15),
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        if (detailMeta.isNotEmpty()) {
                                            Text(
                                                text = detailMeta.joinToString(" | "),
                                                color = TextSecondary,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp
                                            )
                                        }
                                    }
                                }
                            }

                            if (subject.description.isNotBlank()) {
                                Text(
                                    text = "Info",
                                    color = TextPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                                Text(
                                    text = subject.description,
                                    color = TextSecondary,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    modifier = Modifier.padding(bottom = 22.dp)
                                )
                            }

                            if (subject.cast.isNotEmpty()) {
                                Text(
                                    text = "Starring (${subject.cast.size})",
                                    color = TextPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(bottom = 12.dp)
                                )
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    subject.cast.chunked(4).forEach { rowCast ->
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            rowCast.forEach { member ->
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .aspectRatio(0.75f)
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .background(Color(0xFF222227))
                                                    ) {
                                                        if (member.avatar.isNotBlank()) {
                                                            coil.compose.AsyncImage(
                                                                model = com.example.util.ImageOptimizer.getOptimalUrl(member.avatar, 240),
                                                                contentDescription = member.name,
                                                                contentScale = ContentScale.Crop,
                                                                modifier = Modifier.fillMaxSize()
                                                            )
                                                        }
                                                    }
                                                    Spacer(modifier = Modifier.height(6.dp))
                                                    Text(
                                                        text = member.name,
                                                        color = TextPrimary,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    if (member.role.isNotBlank()) {
                                                        Text(
                                                            text = member.role,
                                                            color = TextSecondary,
                                                            fontSize = 11.sp,
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                            }
                                            if (rowCast.size < 4) {
                                                Spacer(modifier = Modifier.weight((4 - rowCast.size).toFloat()))
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (showAllEpisodesGrid && subject.isTvShow) {
                            // MovieBox-style dedicated "All Episodes" panel
                            val allEps = viewModel.episodesList
                            val pageSz = 50
                            val needsPaging = allEps.size > pageSz
                            val numPages = if (needsPaging) ((allEps.size + pageSz - 1) / pageSz) else 1
                            var gridPage by remember(subject.id, viewModel.selectedSeason, allEps.size) { mutableIntStateOf(0) }
                            val safeGridPage = gridPage.coerceIn(0, (numPages - 1).coerceAtLeast(0))
                            val gridEpisodes = if (needsPaging) {
                                val start = safeGridPage * pageSz
                                val end = minOf(start + pageSz, allEps.size)
                                allEps.subList(start, end)
                            } else {
                                allEps
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 16.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        if (viewModel.seasonsList.size > 1) {
                                            activeSheet = "season"
                                        }
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = Color.Transparent,
                                        contentColor = Color.White
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.height(36.dp)
                                ) {
                                    Text(
                                        text = "Season ${viewModel.selectedSeason.toString().padStart(2, '0')}",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    if (viewModel.seasonsList.size > 1) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("⌄", fontSize = 14.sp)
                                    }
                                }

                                IconButton(
                                    onClick = { showAllEpisodesGrid = false },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Close All Episodes",
                                        tint = TextPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            if (needsPaging) {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 12.dp)
                                ) {
                                    items(numPages) { pageIdx ->
                                        val start = pageIdx * pageSz
                                        val end = minOf(start + pageSz, allEps.size)
                                        val firstNum = allEps[start].episodeNumber
                                        val lastNum = allEps[end - 1].episodeNumber
                                        val isSelectedPage = safeGridPage == pageIdx
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (isSelectedPage) Color(0xFF115E59) else Color(0xFF26262A))
                                                .then(
                                                    if (isSelectedPage) Modifier.border(1.dp, Color(0xFF2DD4BF), RoundedCornerShape(8.dp)) else Modifier
                                                )
                                                .clickable { gridPage = pageIdx }
                                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "$firstNum–$lastNum",
                                                color = if (isSelectedPage) Color(0xFF2DD4BF) else Color(0xFF9CA3AF),
                                                fontWeight = if (isSelectedPage) FontWeight.Bold else FontWeight.Medium,
                                                fontSize = 12.sp
                                            )
                                        }
                                    }
                                }
                            }

                            val historyEntriesGrid by viewModel.historyList.collectAsState()
                            val cleanSubIdGrid = subject.id.removePrefix("anifam_").removePrefix("moviebox_").removePrefix("castle_").removePrefix("mxplayer_")
                            val epProgressMapGrid = remember(historyEntriesGrid, subject.id) {
                                val map = mutableMapOf<Pair<Int, Int>, Float>()
                                for (h in historyEntriesGrid) {
                                    if (h.isTvShow && (h.subjectId == subject.id || h.subjectId == cleanSubIdGrid || h.id.contains("_${cleanSubIdGrid}_S"))) {
                                        val frac = if (h.totalTime > 0L) (h.seeTime.toFloat() / h.totalTime.toFloat()).coerceIn(0f, 1f) else if (h.seeTime > 5000L) 0.25f else 0f
                                        if (frac > 0f) {
                                            val key = Pair(h.season, h.episode)
                                            val prev = map[key] ?: 0f
                                            if (frac > prev) map[key] = frac
                                        }
                                    }
                                }
                                map
                            }

                            Column(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 24.dp)
                            ) {
                                gridEpisodes.chunked(6).forEach { rowItems ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        rowItems.forEach { ep ->
                                            val isCurrentEp = viewModel.currentEpisode?.episodeId == ep.episodeId
                                            val epProgress = epProgressMapGrid[Pair(ep.seasonNumber, ep.episodeNumber)] ?: 0f
                                            Card(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(44.dp)
                                                    .clickable { viewModel.selectEpisode(ep) },
                                                shape = RoundedCornerShape(8.dp),
                                                colors = CardDefaults.cardColors(
                                                    containerColor = if (isCurrentEp) Color(0xFF115E59) else Color(0xFF222227)
                                                )
                                            ) {
                                                Box(
                                                    modifier = Modifier.fillMaxSize(),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = ep.episodeNumber.toString().padStart(2, '0'),
                                                        color = if (isCurrentEp) Color(0xFF2DD4BF) else Color.White,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 14.sp
                                                    )
                                                    if (!isCurrentEp && epProgress > 0f) {
                                                        Box(
                                                            modifier = Modifier
                                                                .align(Alignment.BottomStart)
                                                                .padding(horizontal = 6.dp, vertical = 3.dp)
                                                                .fillMaxWidth(epProgress.coerceIn(0.18f, 1f))
                                                                .height(2.5.dp)
                                                                .clip(RoundedCornerShape(2.dp))
                                                                .background(if (epProgress >= 0.85f) Color(0xFF2DD4BF) else CinematicRed)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (rowItems.size < 6) {
                                            Spacer(modifier = Modifier.weight((6 - rowItems.size).toFloat()))
                                        }
                                    }
                                }
                            }
                        } else {
                        // 1. Title + Info > and Metadata Row
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = subject.name,
                                    color = TextPrimary,
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Info ›",
                                    color = TextSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { showInfoExpanded = true }
                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            val curEp = viewModel.currentEpisode
                            val epLabel = if (curEp != null) {
                                val sNum = curEp.seasonNumber.takeIf { it > 0 } ?: viewModel.selectedSeason
                                val sStr = sNum.toString().padStart(2, '0')
                                val eStr = curEp.episodeNumber.toString().padStart(2, '0')
                                "S$sStr • E$eStr"
                            } else ""
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (!subject.rating.isNullOrBlank() && subject.rating != "Not available" && subject.rating != "0" && subject.rating != "0.0") {
                                    Text(
                                        text = "★ ${subject.rating}",
                                        color = Color(0xFFFACC15),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                val restMeta = buildList {
                                    if (!subject.year.isNullOrBlank() && subject.year != "Not available") add(subject.year)
                                    if (epLabel.isNotEmpty()) add(epLabel)
                                    if (subject.isTvShow && viewModel.seasonsList.isNotEmpty()) {
                                        val sc = viewModel.seasonsList.size
                                        add("$sc ${if (sc == 1) "season" else "seasons"}")
                                    }
                                }
                                if (restMeta.isNotEmpty()) {
                                    Text(
                                        text = restMeta.joinToString("  |  "),
                                        color = TextSecondary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // 2. Action Pills Row: + Add to list, Share, Download
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 16.dp)
                        ) {
                            Button(
                                onClick = { viewModel.toggleFavorite(subject) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isFavWatch) Color(0xFF115E59) else Color(0xFF222227)
                                ),
                                shape = RoundedCornerShape(24.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (isFavWatch) Icons.Filled.Check else Icons.Filled.Add,
                                    contentDescription = "Add to list",
                                    tint = if (isFavWatch) Color(0xFF2DD4BF) else Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = if (isFavWatch) "In list" else "Add to list",
                                    color = if (isFavWatch) Color(0xFF2DD4BF) else Color.White,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            Button(
                                onClick = {
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(
                                            Intent.EXTRA_TEXT,
                                            "Watching ${subject.name} on AnyFilm\nDownload AnyFilm: https://anyfilm.pages.dev/"
                                        )
                                    }
                                    context.startActivity(Intent.createChooser(send, "Share"))
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222227)),
                                shape = RoundedCornerShape(24.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Share,
                                    contentDescription = "Share",
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text("Share", color = Color.White, fontSize = 12.sp, maxLines = 1)
                            }

                            Button(
                                onClick = {
                                    if (subject.isTvShow && viewModel.episodesList.isNotEmpty()) {
                                        isDownloadSelectionMode = !isDownloadSelectionMode
                                        selectedDownloadEpisodes.clear()
                                    } else {
                                        showPlayerDownloadQualitySheet = true
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isDownloadSelectionMode) Color(0xFF115E59) else Color(0xFF222227)
                                ),
                                shape = RoundedCornerShape(24.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Download,
                                    contentDescription = "Download",
                                    tint = if (isDownloadSelectionMode) Color(0xFF2DD4BF) else Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "Download",
                                    color = if (isDownloadSelectionMode) Color(0xFF2DD4BF) else Color.White,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        // 3. Resources Header (no "Uploaded by" text) + Audio / Season dropdown pills
                        Text(
                            text = "Resources",
                            color = TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 10.dp)
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(bottom = 14.dp)
                        ) {
                            // Resource trigger button
                            if (effectiveDetectors.isNotEmpty()) {
                                Button(
                                    onClick = { activeSheet = "language" },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222227)),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    val currentDub = viewModel.selectedResource?.name ?: effectiveDetectors.firstOrNull()?.name ?: if (viewModel.isAniFam) "Sub" else "Audio"
                                    Text(
                                        text = "$currentDub ▾",
                                        color = Color.White,
                                        fontSize = 13.sp
                                    )
                                }
                            }

                            // Season trigger button (only for TV Shows, hidden for AniFam)
                            if (subject.isTvShow && viewModel.seasonsList.isNotEmpty() && !viewModel.isAniFam) {
                                Button(
                                    onClick = { activeSheet = "season" },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222227)),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = "Season ${viewModel.selectedSeason.toString().padStart(2, '0')} ▾",
                                        color = Color.White,
                                        fontSize = 13.sp
                                    )
                                }
                            }

                            // Audio/Language track button when PikaShow server provides multiple languages
                            if (subject.id.startsWith("pikashow_") && playInfo.streamList.size > 1) {
                                val activeAudioLabel = (selectedStream?.quality ?: playInfo.streamList.firstOrNull()?.quality ?: "Audio")
                                    .substringBefore(" • ")
                                    .removePrefix("Auto (").removeSuffix(")")
                                Button(
                                    onClick = { activeSheet = "quality" },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222227)),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = "$activeAudioLabel ▾",
                                        color = Color.White,
                                        fontSize = 13.sp
                                    )
                                }
                            }

                            // W2G Watch Party Button (AniFam only)
                            if (viewModel.isAniFam) {
                                var showCreateW2GDialog by remember { mutableStateOf(false) }
                                var showAuthSheet by remember { mutableStateOf(false) }
                                var createdRoomCode by remember { mutableStateOf<String?>(null) }
                                var isCreatingW2G by remember { mutableStateOf(false) }

                                androidx.compose.runtime.LaunchedEffect(viewModel.isLoggedIn) {
                                    if (viewModel.isLoggedIn) {
                                        showAuthSheet = false
                                    }
                                }

                                Button(
                                    onClick = {
                                        if (!viewModel.isLoggedIn) {
                                            showAuthSheet = true
                                            return@Button
                                        }
                                        if (viewModel.activeW2GRoom != null) {
                                            Toast.makeText(context, "Already in Watch Party (${viewModel.activeW2GRoom?.public_id})", Toast.LENGTH_SHORT).show()
                                        } else {
                                            isCreatingW2G = true
                                            viewModel.createW2GRoomForCurrentEpisode(
                                                onSuccess = { code ->
                                                    isCreatingW2G = false
                                                    createdRoomCode = code
                                                    showCreateW2GDialog = true
                                                },
                                                onError = { err ->
                                                    isCreatingW2G = false
                                                    if (err == "AUTH_REQUIRED") {
                                                        showAuthSheet = true
                                                    } else if (err != "ACTIVE_ROOM_EXISTS") {
                                                        Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            )
                                        }
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (viewModel.activeW2GRoom != null) CinematicRed else Color(0xFF2D2D30)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    if (isCreatingW2G) {
                                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(16.dp))
                                    } else {
                                        Icon(
                                            imageVector = Icons.Filled.Groups,
                                            contentDescription = "Watch Together",
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = if (viewModel.activeW2GRoom != null) "In Party" else "W2G",
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                if (showAuthSheet) {
                                    androidx.compose.ui.window.Dialog(
                                        onDismissRequest = { showAuthSheet = false },
                                        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
                                    ) {
                                        Surface(
                                            modifier = Modifier.fillMaxSize(),
                                            color = ObsidianDark
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .statusBarsPadding()
                                                    .navigationBarsPadding()
                                                    .padding(16.dp)
                                            ) {
                                                AuthSheet(
                                                    viewModel = viewModel,
                                                    onDismiss = { showAuthSheet = false }
                                                )
                                            }
                                        }
                                    }
                                }

                                if (showCreateW2GDialog && createdRoomCode != null) {
                                    AlertDialog(
                                        onDismissRequest = { showCreateW2GDialog = false },
                                        containerColor = ObsidianCard,
                                        title = {
                                            Text(
                                                text = "Watch Party Created!",
                                                color = TextPrimary,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 18.sp
                                            )
                                        },
                                        text = {
                                            Column {
                                                Text(
                                                    text = "Share this Room Code with your friends:",
                                                    color = TextSecondary,
                                                    fontSize = 13.sp
                                                )
                                                Spacer(modifier = Modifier.height(12.dp))
                                                Surface(
                                                    color = ObsidianDark,
                                                    shape = RoundedCornerShape(8.dp),
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Text(
                                                            text = createdRoomCode!!,
                                                            color = CinematicRed,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = 18.sp,
                                                            letterSpacing = 2.sp
                                                        )
                                                        IconButton(
                                                            onClick = {
                                                                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                                                val clip = android.content.ClipData.newPlainText("Room Code", createdRoomCode)
                                                                clipboard?.setPrimaryClip(clip)
                                                                Toast.makeText(context, "Room Code copied!", Toast.LENGTH_SHORT).show()
                                                            }
                                                        ) {
                                                            Icon(Icons.Filled.ContentCopy, contentDescription = "Copy", tint = TextPrimary)
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        confirmButton = {
                                            Button(
                                                onClick = { showCreateW2GDialog = false },
                                                colors = ButtonDefaults.buttonColors(containerColor = CinematicRed)
                                            ) {
                                                Text("Start Watching", fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    )
                                }

                                if (viewModel.showActiveRoomDialog && viewModel.activeExistingW2GRoom != null) {
                                    val existing = viewModel.activeExistingW2GRoom!!
                                    AlertDialog(
                                        onDismissRequest = { viewModel.showActiveRoomDialog = false },
                                        containerColor = ObsidianCard,
                                        title = {
                                            Text(
                                                text = "Active Watch Party Found",
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 18.sp
                                            )
                                        },
                                        text = {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Text(
                                                    text = "You already have an active room on the server. AniFam requires ending your previous room before creating a new one.",
                                                    color = Color.White.copy(alpha = 0.8f),
                                                    fontSize = 13.sp
                                                )
                                                Surface(
                                                    color = Color(0xFF1E1E24),
                                                    shape = RoundedCornerShape(8.dp)
                                                ) {
                                                    Column(modifier = Modifier.padding(12.dp)) {
                                                        Text(
                                                            text = existing.anime?.title ?: existing.name ?: "My Room",
                                                            color = CinematicRed,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = 14.sp
                                                        )
                                                        Text(
                                                            text = "Episode ${existing.episode?.episodeNumber ?: 1} • Code: ${existing.public_id}",
                                                            color = Color.White.copy(alpha = 0.6f),
                                                            fontSize = 12.sp
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        confirmButton = {
                                            Button(
                                                onClick = {
                                                    viewModel.showActiveRoomDialog = false
                                                    isCreatingW2G = true
                                                    viewModel.endExistingAndCreateNewW2GRoom(
                                                        existingRoomId = existing.public_id,
                                                        onSuccess = { code ->
                                                            isCreatingW2G = false
                                                            createdRoomCode = code
                                                            showCreateW2GDialog = true
                                                        },
                                                        onError = { err ->
                                                            isCreatingW2G = false
                                                            Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                                        }
                                                    )
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = CinematicRed)
                                            ) {
                                                Text("End Old & Create New")
                                            }
                                        },
                                        dismissButton = {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TextButton(
                                                    onClick = { viewModel.showActiveRoomDialog = false }
                                                ) {
                                                    Text("Cancel", color = Color.White.copy(alpha = 0.6f))
                                                }
                                                Button(
                                                    onClick = {
                                                        viewModel.showActiveRoomDialog = false
                                                        viewModel.rejoinExistingW2GRoom(
                                                            roomId = existing.public_id,
                                                            onSuccess = {
                                                                Toast.makeText(context, "Rejoined party as host!", Toast.LENGTH_SHORT).show()
                                                            },
                                                            onError = { err ->
                                                                Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                                            }
                                                        )
                                                    },
                                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2D2D30))
                                                ) {
                                                    Text("Rejoin Room", color = Color.White)
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        // Quality Option Selector (Only visible in Download Selection Mode)
                        if (isDownloadSelectionMode && subject.isTvShow) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val activeSeasonInfo = subject.seasonList.find { it.season == viewModel.selectedSeason }
                                val seasonResolutions = activeSeasonInfo?.resolutions?.takeIf { it.isNotEmpty() }?.sorted()?.map { "${it}p" }
                                val downloadQualities = if (viewModel.isAniFam) listOf("360p", "720p", "1080p") else (seasonResolutions ?: listOf("480p", "720p", "1080p"))

                                androidx.compose.runtime.LaunchedEffect(downloadQualities) {
                                    if (downloadQualities.isNotEmpty() && !downloadQualities.any { it.equals(selectedDownloadQuality, ignoreCase = true) }) {
                                        selectedDownloadQuality = downloadQualities.last()
                                    }
                                }

                                downloadQualities.forEach { q ->
                                    val isSelected = selectedDownloadQuality.equals(q, ignoreCase = true)
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (isSelected) Color(0xFF115E59) else Color(0xFF26262A))
                                            .then(
                                                if (isSelected) Modifier.border(1.dp, Color(0xFF2DD4BF), RoundedCornerShape(8.dp)) else Modifier
                                            )
                                            .clickable {
                                                if (!selectedDownloadQuality.equals(q, ignoreCase = true)) {
                                                    selectedDownloadQuality = q
                                                    selectedDownloadEpisodes.clear()
                                                }
                                            }
                                            .padding(horizontal = 16.dp, vertical = 7.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = q.uppercase(),
                                            color = if (isSelected) Color(0xFF2DD4BF) else Color(0xFF9CA3AF),
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
                            }
                        }

                        if (subject.isTvShow) {
                            if (isDownloadSelectionMode && viewModel.episodesList.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Select Episodes (${selectedDownloadEpisodes.size})",
                                        color = TextPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF3B1818))
                                            .clickable {
                                                isDownloadSelectionMode = false
                                                selectedDownloadEpisodes.clear()
                                            }
                                            .padding(horizontal = 12.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = "Cancel",
                                            color = Color(0xFFEF4444),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            if (isDownloadSelectionMode) {
                                val activeSeasonInfo = subject.seasonList.find { it.season == viewModel.selectedSeason }
                                val currentResDigits = selectedDownloadQuality.filter { it.isDigit() }
                                val maxEpForQuality = activeSeasonInfo?.resolutionEpCounts?.get(currentResDigits) ?: activeSeasonInfo?.resolutionEpCounts?.get(selectedDownloadQuality.lowercase())
                                val availableEpisodesForQuality = androidx.compose.runtime.remember(viewModel.episodesList, selectedDownloadQuality, activeSeasonInfo) {
                                    if (maxEpForQuality != null && maxEpForQuality > 0) {
                                        viewModel.episodesList.filter { it.episodeNumber <= maxEpForQuality }
                                    } else {
                                        viewModel.episodesList
                                    }
                                }

                                // Multi-select download list (Filtered by selected video quality)
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)
                                ) {
                                    availableEpisodesForQuality.forEach { ep ->
                                        val isSelected = selectedDownloadEpisodes.any { it.episodeId == ep.episodeId }
                                        Card(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    if (isSelected) {
                                                        selectedDownloadEpisodes.removeAll { it.episodeId == ep.episodeId }
                                                    } else {
                                                        selectedDownloadEpisodes.add(ep)
                                                    }
                                                },
                                            shape = RoundedCornerShape(10.dp),
                                            colors = CardDefaults.cardColors(
                                                containerColor = if (isSelected) Color(0xFF271B1B) else Color(0xFF1E1E22)
                                            ),
                                            border = if (isSelected) androidx.compose.foundation.BorderStroke(1.dp, CinematicRed) else null
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                // Left Side: Episode Name only (Clean, no length, no size)
                                                Text(
                                                    text = "Episode ${ep.episodeNumber.toString().padStart(2, '0')}",
                                                    color = Color.White,
                                                    fontSize = 15.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                                )

                                                // Right Side: Circle indicator (Turns Red when clicked)
                                                Box(
                                                    modifier = Modifier
                                                        .size(24.dp)
                                                        .clip(CircleShape)
                                                        .background(if (isSelected) CinematicRed else Color.Transparent)
                                                        .then(
                                                            if (!isSelected) {
                                                                Modifier.border(2.dp, Color(0xFF6B7280), CircleShape)
                                                            } else {
                                                                Modifier
                                                            }
                                                        ),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    if (isSelected) {
                                                        Icon(
                                                            imageVector = Icons.Filled.Check,
                                                            contentDescription = "Selected",
                                                            tint = Color.White,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                // Normal 4-Column Watch Grid (with range chips for long series > 50 episodes)
                                val allEpisodes = viewModel.episodesList
                                val pageSize = if (allEpisodes.size > 200) 100 else 50
                                val usePaging = allEpisodes.size > 50
                                val totalPages = if (usePaging) (allEpisodes.size + pageSize - 1) / pageSize else 1
                                var selectedEpPage by remember(subject.id, viewModel.selectedSeason, allEpisodes.size) {
                                    val curIdx = allEpisodes.indexOfFirst { it.episodeId == viewModel.currentEpisode?.episodeId }
                                    mutableStateOf(if (curIdx >= 0 && usePaging) curIdx / pageSize else 0)
                                }
                                androidx.compose.runtime.LaunchedEffect(viewModel.currentEpisode?.episodeId, allEpisodes.size) {
                                    if (usePaging) {
                                        val curIdx = allEpisodes.indexOfFirst { it.episodeId == viewModel.currentEpisode?.episodeId }
                                        if (curIdx >= 0) {
                                            selectedEpPage = curIdx / pageSize
                                        }
                                    }
                                }

                                if (usePaging) {
                                    val rangeListState = androidx.compose.foundation.lazy.rememberLazyListState()
                                    androidx.compose.runtime.LaunchedEffect(selectedEpPage) {
                                        if (selectedEpPage in 0 until totalPages) {
                                            rangeListState.animateScrollToItem(selectedEpPage)
                                        }
                                    }
                                    LazyRow(
                                        state = rangeListState,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 12.dp)
                                    ) {
                                        items(totalPages) { pageIdx ->
                                            val start = pageIdx * pageSize
                                            val end = minOf(start + pageSize, allEpisodes.size)
                                            val firstNum = allEpisodes[start].episodeNumber
                                            val lastNum = allEpisodes[end - 1].episodeNumber
                                            val isSelectedPage = selectedEpPage == pageIdx
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (isSelectedPage) Color(0xFF115E59) else Color(0xFF26262A))
                                                    .then(
                                                        if (isSelectedPage) Modifier.border(1.dp, Color(0xFF2DD4BF), RoundedCornerShape(8.dp)) else Modifier
                                                    )
                                                    .clickable { selectedEpPage = pageIdx }
                                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = "$firstNum–$lastNum",
                                                    color = if (isSelectedPage) Color(0xFF2DD4BF) else Color(0xFF9CA3AF),
                                                    fontWeight = if (isSelectedPage) FontWeight.Bold else FontWeight.Medium,
                                                    fontSize = 12.sp
                                                )
                                            }
                                        }
                                    }
                                }

                                val safePage = selectedEpPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                                val displayedEpisodes = if (usePaging) {
                                    val start = safePage * pageSize
                                    val end = minOf(start + pageSize, allEpisodes.size)
                                    allEpisodes.subList(start, end)
                                } else {
                                    allEpisodes
                                }
                                val historyEntries by viewModel.historyList.collectAsState()
                                val cleanSubIdForHistory = subject.id.removePrefix("anifam_").removePrefix("moviebox_").removePrefix("castle_").removePrefix("mxplayer_")
                                val epProgressMap = remember(historyEntries, subject.id) {
                                    val map = mutableMapOf<Pair<Int, Int>, Float>()
                                    for (h in historyEntries) {
                                        if (h.isTvShow && (h.subjectId == subject.id || h.subjectId == cleanSubIdForHistory || h.id.contains("_${cleanSubIdForHistory}_S"))) {
                                            val frac = if (h.totalTime > 0L) (h.seeTime.toFloat() / h.totalTime.toFloat()).coerceIn(0f, 1f) else if (h.seeTime > 5000L) 0.25f else 0f
                                            if (frac > 0f) {
                                                val key = Pair(h.season, h.episode)
                                                val prev = map[key] ?: 0f
                                                if (frac > prev) map[key] = frac
                                            }
                                        }
                                    }
                                    map
                                }
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 20.dp)
                                ) {
                                    item {
                                        Card(
                                            modifier = Modifier
                                                .width(56.dp)
                                                .height(46.dp)
                                                .clickable { showAllEpisodesGrid = true },
                                            shape = RoundedCornerShape(8.dp),
                                            colors = CardDefaults.cardColors(containerColor = Color(0xFF222227))
                                        ) {
                                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                Text("All", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                            }
                                        }
                                    }
                                    items(displayedEpisodes, key = { it.episodeId }) { ep ->
                                        val isCurrentEp = viewModel.currentEpisode?.episodeId == ep.episodeId
                                        val epProgress = epProgressMap[Pair(ep.seasonNumber, ep.episodeNumber)] ?: 0f
                                        Card(
                                            modifier = Modifier
                                                .width(56.dp)
                                                .height(46.dp)
                                                .clickable { viewModel.selectEpisode(ep) },
                                            shape = RoundedCornerShape(8.dp),
                                            colors = CardDefaults.cardColors(
                                                containerColor = if (isCurrentEp) Color(0xFF115E59) else Color(0xFF222227)
                                            )
                                        ) {
                                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = ep.episodeNumber.toString().padStart(2, '0'),
                                                    color = if (isCurrentEp) Color(0xFF2DD4BF) else Color.White,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 14.sp
                                                )
                                                if (!isCurrentEp && epProgress > 0f) {
                                                    Box(
                                                        modifier = Modifier
                                                            .align(Alignment.BottomStart)
                                                            .padding(horizontal = 6.dp, vertical = 3.dp)
                                                            .fillMaxWidth(epProgress.coerceIn(0.18f, 1f))
                                                            .height(2.5.dp)
                                                            .clip(RoundedCornerShape(2.dp))
                                                            .background(if (epProgress >= 0.85f) Color(0xFF2DD4BF) else CinematicRed)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // 5. More Like This Row (reusing existing recommendations, excluding current show)
                            val filteredRecs = remember(viewModel.detailRecommendations, subject.id) {
                                viewModel.detailRecommendations.filter { rec ->
                                    rec.id != subject.id && !rec.name.equals(subject.name, ignoreCase = true)
                                }
                            }
                            if (filteredRecs.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "More Like This",
                                    color = TextPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(bottom = 10.dp)
                                )
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.padding(bottom = 24.dp)
                                ) {
                                    items(filteredRecs, key = { it.id }) { recMovie ->
                                        MovieGridItem(recMovie, titleMaxLines = 2) {
                                            viewModel.playInfo = null
                                            viewModel.selectSubject(recMovie)
                                        }
                                    }
                                }
                            }
                        }
                        }
                        if (isDownloadSelectionMode && subject.isTvShow) {
                            Spacer(modifier = Modifier.height(92.dp))
                        }
                        Spacer(modifier = Modifier.navigationBarsPadding())
                    }
            }

            // Sticky Bottom Action Bar for Download All / Selected (Always visible on screen, no need to scroll to bottom!)
            if (activeSheet == null && viewModel.activeW2GRoom == null && isDownloadSelectionMode && subject.isTvShow) {
                Card(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(12.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF232328)),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                    elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Select All toggle
                        val activeSeasonInfoBottom = subject.seasonList.find { it.season == viewModel.selectedSeason }
                        val currentResDigitsBottom = selectedDownloadQuality.filter { it.isDigit() }
                        val maxEpForQualityBottom = activeSeasonInfoBottom?.resolutionEpCounts?.get(currentResDigitsBottom) ?: activeSeasonInfoBottom?.resolutionEpCounts?.get(selectedDownloadQuality.lowercase())
                        val availableEpisodesBottom = if (maxEpForQualityBottom != null && maxEpForQualityBottom > 0) {
                            viewModel.episodesList.filter { it.episodeNumber <= maxEpForQualityBottom }
                        } else {
                            viewModel.episodesList
                        }

                        val allSelected = selectedDownloadEpisodes.size == availableEpisodesBottom.size && availableEpisodesBottom.isNotEmpty()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    if (allSelected) {
                                        selectedDownloadEpisodes.clear()
                                    } else {
                                        selectedDownloadEpisodes.clear()
                                        selectedDownloadEpisodes.addAll(availableEpisodesBottom)
                                    }
                                }
                                .padding(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(if (allSelected) CinematicRed else Color.Transparent)
                                    .then(
                                        if (!allSelected) Modifier.border(2.dp, Color(0xFF9CA3AF), CircleShape) else Modifier
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (allSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = "All Selected",
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Select All",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        // Prominent Download Button
                        Button(
                            onClick = {
                                if (selectedDownloadEpisodes.isNotEmpty()) {
                                    val listToDownload = selectedDownloadEpisodes.toList()
                                    viewModel.downloadEpisodesBatch(context, listToDownload, targetQuality = selectedDownloadQuality)
                                    isDownloadSelectionMode = false
                                    selectedDownloadEpisodes.clear()
                                } else {
                                    Toast.makeText(context, "Please select at least 1 episode", Toast.LENGTH_SHORT).show()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (selectedDownloadEpisodes.isNotEmpty()) CinematicRed else Color(0xFF3F3F46)
                            ),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Download,
                                contentDescription = "Download",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (selectedDownloadEpisodes.isNotEmpty()) "Download (${selectedDownloadEpisodes.size})" else "Download",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }

        } // Close screen-wrapping Column


        // Custom Slide-Up 2-Column Grid Bottom Sheet Overlay (Root Level)
        if (activeSheet != null && isFullscreen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .clickable { activeSheet = null }
            ) {
                if (activeSheet == "episodes") {
                    // Fullscreen Right Slide-In Side Sheet (Matches Reference Image 4 & Detail Page)
                    Card(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .width(360.dp)
                            .clickable(enabled = false) {},
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF141418)),
                        shape = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .padding(16.dp)
                        ) {
                            // Header: Icon + Episodes + Count + Close Button
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.PlaylistPlay,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Episodes",
                                        color = Color.White,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = Color.White.copy(alpha = 0.15f)
                                    ) {
                                        Text(
                                            text = "${viewModel.episodesList.size}",
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                IconButton(onClick = { activeSheet = null }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White)
                                }
                            }

                            // Season Selector Chips (if > 1 season)
                            if (viewModel.seasonsList.size > 1) {
                                LazyRow(
                                    modifier = Modifier.padding(vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(viewModel.seasonsList) { seasonNum ->
                                        val isSel = viewModel.selectedSeason == seasonNum
                                        Surface(
                                            shape = RoundedCornerShape(16.dp),
                                            color = if (isSel) CinematicRed else Color(0xFF222228),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(16.dp))
                                                .clickable { viewModel.loadEpisodesForSeason(seasonNum) }
                                        ) {
                                            Text(
                                                text = "Season $seasonNum",
                                                color = Color.White,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                }
                            } else {
                                Spacer(modifier = Modifier.height(10.dp))
                            }

                            // Episodes List
                            val epListState = androidx.compose.foundation.lazy.rememberLazyListState()
                            LaunchedEffect(viewModel.selectedSeason) {
                                epListState.scrollToItem(0)
                            }
                            LazyColumn(
                                state = epListState,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                            ) {
                                items(viewModel.episodesList) { ep ->
                                    val isCurrent = viewModel.currentEpisode?.let { cur ->
                                        cur.episodeNumber == ep.episodeNumber && cur.seasonNumber == ep.seasonNumber
                                    } == true
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (isCurrent) Color(0xFF222228) else Color(0xFF19191D),
                                        border = if (isCurrent) BorderStroke(1.5.dp, CinematicRed) else null,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                viewModel.selectEpisode(ep)
                                                activeSheet = null
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            // Content Poster / Episode Still Thumbnail (Matches Detail Page)
                                            Box(
                                                modifier = Modifier
                                                    .size(width = 76.dp, height = 48.dp)
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(Color(0xFF26262E)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                val thumbModel = ep.stillPath.ifEmpty { subject.poster }
                                                if (thumbModel.isNotEmpty()) {
                                                    AsyncImage(
                                                        model = thumbModel,
                                                        contentDescription = ep.title,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.fillMaxSize()
                                                    )
                                                }
                                                if (isCurrent) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .background(Color.Black.copy(alpha = 0.45f)),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Filled.PlayArrow,
                                                            contentDescription = "Playing",
                                                            tint = Color.White,
                                                            modifier = Modifier.size(24.dp)
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Episode ${ep.episodeNumber}",
                                                    color = if (isCurrent) CinematicRed else AccentAmber,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                val titleText = if (ep.title.isNotBlank()) ep.title else "Episode ${ep.episodeNumber}"
                                                Text(
                                                    text = titleText,
                                                    color = Color.White,
                                                    fontSize = 13.sp,
                                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (isCurrent) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Icon(
                                                    imageVector = Icons.Filled.PlayCircleFilled,
                                                    contentDescription = "Playing",
                                                    tint = CinematicRed,
                                                    modifier = Modifier.size(24.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                val isPlayerSheet = isFullscreen && (activeSheet == "subtitle" || activeSheet == "quality" || activeSheet == "speed" || activeSheet == "language" || activeSheet == "season" || activeSheet == "player_settings")
                Card(
                    modifier = Modifier
                        .align(if (isPlayerSheet) Alignment.Center else Alignment.BottomCenter)
                        .padding(if (isPlayerSheet) 24.dp else 0.dp)
                        .fillMaxWidth(if (isPlayerSheet) 0.6f else 1f)
                        .fillMaxHeight(if (isPlayerSheet) 0.85f else 0.6f)
                        .clickable(enabled = false) {}, // prevent click-through
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E20)),
                    shape = if (isPlayerSheet) RoundedCornerShape(16.dp) else RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (!isPlayerSheet) Modifier.navigationBarsPadding() else Modifier)
                            .padding(20.dp)
                    ) {
                        // Header row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = when (activeSheet) {
                                    "player_settings" -> "Playback Settings"
                                    "language" -> "Select language"
                                    "season" -> "${viewModel.seasonsList.size} seasons"
                                    "subtitle" -> "Select subtitle"
                                    "quality" -> "Select quality"
                                    "speed" -> "Playback speed"
                                    "episodes" -> "All episodes"
                                    else -> ""
                                },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFE2E8F0)
                            )
                            IconButton(onClick = { activeSheet = null }) {
                                Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color(0xFF94A3B8))
                            }
                        }
                        
                        if (activeSheet == "player_settings") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                // 0. Cast to TV
                                var castButton2 by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<androidx.mediarouter.app.MediaRouteButton?>(null) }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { castButton2?.performClick() }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.Tv, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(16.dp))
                                        Text("Cast to TV", color = Color.White, fontSize = 14.sp)
                                        AndroidView(
                                            factory = { ctx ->
                                                val themeCtx = android.view.ContextThemeWrapper(ctx, androidx.appcompat.R.style.Theme_AppCompat)
                                                androidx.mediarouter.app.MediaRouteButton(themeCtx).apply {
                                                    com.google.android.gms.cast.framework.CastButtonFactory.setUpMediaRouteButton(themeCtx, this)
                                                    castButton2 = this
                                                    alpha = 0f
                                                }
                                            },
                                            modifier = Modifier.size(1.dp)
                                        )
                                    }
                                    Text(
                                        text = if (isCastConnected) "Connected (Playing on TV)" else "Not connected",
                                        color = if (isCastConnected) Color(0xFF10B981) else CinematicRed,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                // 1. Audio Dub Language
                                val currentDub = viewModel.selectedResource?.name ?: if (viewModel.isAniFam) "Sub" else "Original"
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { activeSheet = "language" }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.VolumeUp, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(16.dp))
                                        Text(if (viewModel.isAniFam) "Audio / Track" else "Audio Dub Language", color = Color.White, fontSize = 14.sp)
                                    }
                                    Text(currentDub, color = CinematicRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                }

                                // 2. Subtitles
                                val currentSub = viewModel.selectedSubtitle?.language ?: "Off"
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { activeSheet = "subtitle" }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.ClosedCaption, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(16.dp))
                                        Text("Subtitles", color = Color.White, fontSize = 14.sp)
                                    }
                                    Text(currentSub, color = CinematicRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                }

                                // 3. Playback Speed
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { activeSheet = "speed" }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.Speed, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(16.dp))
                                        Text("Playback Speed", color = Color.White, fontSize = 14.sp)
                                    }
                                    Text("${selectedSpeed}x", color = CinematicRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                }

                                // 4. Quality Resolution
                                val currentQuality = viewModel.selectedStream?.quality ?: "Auto"
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { activeSheet = "quality" }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.Settings, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(16.dp))
                                        Text("Video Quality", color = Color.White, fontSize = 14.sp)
                                    }
                                    Text(currentQuality, color = CinematicRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                }

                                // 5. Episodes List (if TV Show)
                                if (subject.isTvShow) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { activeSheet = "episodes" }
                                            .padding(vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Filled.MenuBook, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                            Spacer(modifier = Modifier.width(16.dp))
                                            Text("Episodes List", color = Color.White, fontSize = 14.sp)
                                        }
                                        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(20.dp))
                                    }
                                }
                            }
                        } else {
                            // Scrollable Option Grid list (2-column or 4-column depending on sheet type)
                            val itemsList = when (activeSheet) {
                                        "language" -> effectiveDetectors.ifEmpty { subject.resourceDetectors }
                                        "season" -> viewModel.seasonsList
                                        "subtitle" -> listOf("None") + playInfo.subTitleList.map { it.language }
                                        "quality" -> playInfo.streamList
                                        "speed" -> listOf("0.5x", "0.75x", "1.0x (Normal)", "1.25x", "1.5x", "2.0x")
                                        "episodes" -> viewModel.episodesList
                                        else -> emptyList()
                                    }
                            
                            val cols = if (activeSheet == "episodes") 4 else 2
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                        ) {
                            val chunked = itemsList.chunked(cols)
                            items(chunked.size) { index ->
                                val rowItems = chunked[index]
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    rowItems.forEach { item ->
                                        val isSelected = when (activeSheet) {
                                            "language" -> viewModel.selectedResource == item
                                            "season" -> viewModel.selectedSeason == item
                                            "subtitle" -> if (item == "None") viewModel.selectedSubtitle == null else viewModel.selectedSubtitle?.language == item
                                            "quality" -> viewModel.selectedStream?.quality == (item as com.example.data.model.StreamItem).quality
                                            "speed" -> {
                                                val currentSpeed = exoPlayer.playbackParameters.speed
                                                val itemSpeed = when (item as String) {
                                                    "0.5x" -> 0.5f
                                                    "0.75x" -> 0.75f
                                                    "1.0x (Normal)" -> 1.0f
                                                    "1.25x" -> 1.25f
                                                    "1.5x" -> 1.5f
                                                    "2.0x" -> 2.0f
                                                    else -> 1.0f
                                                }
                                                Math.abs(currentSpeed - itemSpeed) < 0.05f
                                            }
                                            "episodes" -> viewModel.currentEpisode?.episodeId == (item as com.example.data.model.Episode).episodeId
                                            else -> false
                                        }
                                        
                                        Button(
                                            onClick = {
                                                when (activeSheet) {
                                                    "language" -> switchLanguage(item as com.example.data.model.ResourceDetector)
                                                    "season" -> viewModel.loadEpisodesForSeason(item as Int)
                                                    "subtitle" -> {
                                                        if (item == "None") {
                                                            viewModel.selectedSubtitle = null
                                                        } else {
                                                            val found = playInfo.subTitleList.find { it.language == item }
                                                            if (found != null) viewModel.selectedSubtitle = found
                                                        }
                                                    }
                                                    "quality" -> {
                                                        val prevPos = exoPlayer.currentPosition
                                                        if (prevPos > 0) {
                                                            viewModel.playbackProgressMs = prevPos
                                                        }
                                                        val streamItem = item as com.example.data.model.StreamItem
                                                        viewModel.selectedStream = streamItem
                                                        viewModel.setDefaultStreamQualityPref(streamItem.quality)
                                                        android.widget.Toast.makeText(context, "Quality: ${streamItem.quality}", android.widget.Toast.LENGTH_SHORT).show()
                                                    }
                                                    "speed" -> {
                                                        val speedVal = when (item as String) {
                                                            "0.5x" -> 0.5f
                                                            "0.75x" -> 0.75f
                                                            "1.0x (Normal)" -> 1.0f
                                                            "1.25x" -> 1.25f
                                                            "1.5x" -> 1.5f
                                                            "2.0x" -> 2.0f
                                                            else -> 1.0f
                                                        }
                                                        selectedSpeed = speedVal
                                                    }
                                                    "episodes" -> {
                                                        viewModel.selectEpisode(item as com.example.data.model.Episode)
                                                    }
                                                }
                                                activeSheet = null
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = if (isSelected) Color(0xFF115E59) else Color(0xFF2D2D30)
                                            ),
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(48.dp)
                                        ) {
                                            Text(
                                                text = when (activeSheet) {
                                                    "language" -> (item as com.example.data.model.ResourceDetector).name
                                                    "season" -> "Season ${(item as Int).toString().padStart(2, '0')}"
                                                    "subtitle" -> item as String
                                                    "quality" -> (item as com.example.data.model.StreamItem).quality
                                                    "speed" -> item as String
                                                    "episodes" -> (item as com.example.data.model.Episode).episodeNumber.toString().padStart(2, '0')
                                                    else -> ""
                                                },
                                                color = if (isSelected) Color(0xFF2DD4BF) else Color.White,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                    // Handle odd elements padding
                                    if (rowItems.size < cols) {
                                        Spacer(modifier = Modifier.weight((cols - rowItems.size).toFloat()))
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
        }
    }
}
    if (showPlayerDownloadQualitySheet) {
        val playerDownloadQualities = remember(playInfo.streamList) {
            viewModel.filterDownloadableStreams(playInfo.streamList)
        }
        val downloadTitle = if (subject.isTvShow) {
            "${subject.name} S${viewModel.selectedSeason}E${viewModel.currentEpisode?.episodeNumber}"
        } else {
            subject.name
        }
        DownloadQualityPickerSheet(
            title = "Select Download Quality",
            subtitle = downloadTitle,
            qualities = playerDownloadQualities,
            isLoading = false,
            errorMessage = "No downloadable qualities available",
            onSelectQuality = { selectedItem ->
                showPlayerDownloadQualitySheet = false
                val dlUrl = selectedItem.url.takeIf {
                    it.isNotEmpty() && !it.contains("b164fbfb4347792950bdfbfb563d39d9.mp4")
                } ?: streamUrl
                val cookies = selectedItem.cookie.ifEmpty { viewModel.selectedStream?.cookie ?: "" }
                viewModel.startDownload(
                    context,
                    subject,
                    downloadTitle,
                    dlUrl,
                    cookies,
                    playInfo.subTitleList,
                    castleAudio = selectedItem.castleAudio,
                    targetQuality = selectedItem.quality
                )
            },
            onDismiss = { showPlayerDownloadQualitySheet = false }
        )
    }
}


fun mapLanguageCodeToName(raw: String): String {
    val clean = raw.trim().lowercase()
    val code = clean.substringBefore("-").substringBefore("_").trim()
    return when (code) {
        "en", "eng", "english" -> "English"
        "bn", "ben", "bangla", "bengali" -> "বাংলা"
        "ar", "ara", "arabic" -> "العَرَبِيةُ"
        "ur", "urd", "urdu" -> "اُردُو"
        "hi", "hin", "hindi" -> "हिन्दी"
        "pa", "pan", "punjabi" -> "ਪੰਜਾਬੀ"
        "ta", "tam", "tamil" -> "தமிழ்"
        "te", "tel", "telugu" -> "తెలుగు"
        "kn", "kan", "kannada" -> "ಕನ್ನಡ"
        "ml", "mal", "malayalam" -> "മലയാളം"
        "gu", "guj", "gujarati" -> "ગુજરાતી"
        "fil", "tl", "tgl", "tagalog", "filipino" -> "Filipino"
        "fr", "fra", "fre", "french" -> "Français"
        "id", "ind", "indonesian" -> "Indonesian"
        "ms", "may", "msa", "malay" -> "Malay"
        "pt", "por", "portuguese" -> "Português"
        "ru", "rus", "russian" -> "Русский"
        "th", "tha", "thai" -> "ภาษาไทย"
        "vi", "vie", "vietnamese" -> "tiếng Việt"
        "zh", "zho", "chi", "chinese" -> "中文"
        "ja", "jpn", "japanese" -> "日本語"
        "ko", "kor", "korean" -> "한국어"
        "es", "spa", "spanish" -> "Español"
        "de", "deu", "ger", "german" -> "Deutsch"
        "it", "ita", "italian" -> "Italiano"
        "tr", "tur", "turkish" -> "Türkçe"
        "el", "ell", "greek" -> "Ελληνικά"
        "he", "heb", "hebrew" -> "עברית"
        "pl", "pol", "polish" -> "Polski"
        "nl", "nld", "dut", "dutch" -> "Nederlands"
        "in" -> "Indonesian"
        else -> raw.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }
}

fun detectSubtitleLanguage(
    file: java.io.File,
    fallbackIndex: Int,
    playInfoList: List<com.example.data.model.SubtitleItem>? = null
): String {
    try {
        if (!playInfoList.isNullOrEmpty()) {
            val name = file.nameWithoutExtension
            val numMatch = Regex("(?i)sub_?(\\d+)").find(name)
            if (numMatch != null) {
                val idx = numMatch.groupValues[1].toIntOrNull()
                if (idx != null && idx < playInfoList.size) {
                    val lang = playInfoList[idx].language.trim()
                    if (lang.isNotBlank()) return lang
                }
            }
        }

        if (!file.exists() || file.length() == 0L) return "Subtitle ${fallbackIndex + 1}"

        val maxBytes = 24576
        val buffer = ByteArray(maxBytes.coerceAtMost(file.length().toInt()))
        file.inputStream().use { it.read(buffer) }
        val text = String(buffer, Charsets.UTF_8)

        val headerMatch = Regex("(?i)(?:Language|lang):\\s*([a-zA-Z\\-_]+)").find(text)
        if (headerMatch != null) {
            val code = headerMatch.groupValues[1].lowercase().trim()
            val mapped = mapLanguageCodeToName(code)
            if (mapped.isNotBlank() && !mapped.equals(code, ignoreCase = true)) return mapped
        }

        var arabicCount = 0
        var bengaliCount = 0
        var punjabiCount = 0
        var devanagariCount = 0
        var tamilCount = 0
        var teluguCount = 0
        var kannadaCount = 0
        var malayalamCount = 0
        var thaiCount = 0
        var cyrillicCount = 0
        var hangulCount = 0
        var kanaCount = 0
        var cjkCount = 0
        var greekCount = 0
        var hebrewCount = 0

        for (ch in text) {
            when (ch.code) {
                in 0x0600..0x06FF, in 0x0750..0x077F, in 0xFB50..0xFDFF, in 0xFE70..0xFEFF -> arabicCount++
                in 0x0980..0x09FF -> bengaliCount++
                in 0x0A00..0x0A7F -> punjabiCount++
                in 0x0900..0x097F -> devanagariCount++
                in 0x0B80..0x0BFF -> tamilCount++
                in 0x0C00..0x0C7F -> teluguCount++
                in 0x0C80..0x0CFF -> kannadaCount++
                in 0x0D00..0x0D7F -> malayalamCount++
                in 0x0E00..0x0E7F -> thaiCount++
                in 0x0400..0x04FF -> cyrillicCount++
                in 0xAC00..0xD7AF -> hangulCount++
                in 0x3040..0x30FF -> kanaCount++
                in 0x4E00..0x9FFF -> cjkCount++
                in 0x0370..0x03FF -> greekCount++
                in 0x0590..0x05FF -> hebrewCount++
            }
        }

        if (bengaliCount > 10) return "বাংলা"
        if (punjabiCount > 10) return "ਪੰਜਾਬੀ"
        if (devanagariCount > 10) return "हिन्दी"
        if (tamilCount > 10) return "தமிழ்"
        if (teluguCount > 10) return "తెలుగు"
        if (kannadaCount > 10) return "ಕನ್ನಡ"
        if (malayalamCount > 10) return "മലയാളം"
        if (arabicCount > 10) {
            val lower = text.lowercase()
            return if (lower.contains("کو") || lower.contains("کے") || lower.contains("میں") || lower.contains("ہے")) "اُردُو" else "العَرَبِيةُ"
        }
        if (thaiCount > 10) return "ภาษาไทย"
        if (cyrillicCount > 10) return "Русский"
        if (hangulCount > 10) return "한국어"
        if (kanaCount > 10) return "日本語"
        if (cjkCount > 10) return "中文"
        if (greekCount > 10) return "Ελληνικά"
        if (hebrewCount > 10) return "עברית"

        val lower = text.lowercase()
        if (Regex("[àáạảãâầấậẩẫăằắặẳẵèéẹẻẽêềếệểễìíịỉĩòóọỏõôồốộổỗơờớợởỡùúụủũưừứựửữỳýỵỷỹđ]").containsMatchIn(lower)) {
            return "tiếng Việt"
        }
        if (lower.contains("¿") || lower.contains("¡") || (lower.contains(" el ") && lower.contains(" que ") && lower.contains(" por "))) {
            return "Español"
        }
        if (lower.contains("ç") || (lower.contains(" vous ") && lower.contains(" dans ") && lower.contains(" pour "))) {
            return "Français"
        }
        if (lower.contains("ß") || (lower.contains(" nicht ") && lower.contains(" und ") && lower.contains(" ich "))) {
            return "Deutsch"
        }
        if (lower.contains("ã") || lower.contains("õ") || (lower.contains(" você ") && lower.contains(" não "))) {
            return "Português"
        }
        if (lower.contains(" yang ") && (lower.contains(" tidak ") || lower.contains(" dengan ") || lower.contains(" mereka "))) {
            return "Indonesian"
        }
        if (lower.contains(" ang ") && (lower.contains(" mga ") || lower.contains(" hindi ") || lower.contains(" para sa "))) {
            return "Filipino"
        }
        if (lower.contains(" the ") || lower.contains(" you ") || lower.contains(" to ") || lower.contains(" that ") || lower.contains(" is ") || lower.contains(" it ")) {
            return "English"
        }
    } catch (_: Exception) {}
    return "Subtitle ${fallbackIndex + 1}"
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun OfflinePlayerScreen(
    fileToPlay: java.io.File,
    viewModel: com.example.ui.viewmodel.MovieViewModel? = null,
    onDismiss: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var activeFileToPlay by remember(fileToPlay) { mutableStateOf(fileToPlay) }

    val nextOfflineEpisodeFile = remember(activeFileToPlay) {
        val parent = activeFileToPlay.parentFile
        val videoFiles = parent?.listFiles { f ->
            f.isFile && (f.extension.equals("mp4", ignoreCase = true) || f.extension.equals("mkv", ignoreCase = true))
        }?.sortedBy { it.name } ?: emptyList()
        val currentIndex = videoFiles.indexOfFirst { it.absolutePath == activeFileToPlay.absolutePath }
        if (currentIndex != -1 && currentIndex < videoFiles.size - 1) {
            videoFiles[currentIndex + 1]
        } else null
    }

    val epMatch = Regex("_S(\\d+)E(\\d+)").find(activeFileToPlay.nameWithoutExtension)
    val displayTitle = if (epMatch != null) {
        val showPrefix = activeFileToPlay.nameWithoutExtension.substringBefore("_S").replace("_", " ")
        "$showPrefix - S${epMatch.groupValues[1]} E${epMatch.groupValues[2]}"
    } else {
        activeFileToPlay.nameWithoutExtension.replace("_", " ")
    }

    // Discover local subtitle files in this episode's folder
    val localSubtitles = remember(activeFileToPlay) {
        val parent = activeFileToPlay.parentFile
        val found = mutableListOf<Pair<java.io.File, String>>()
        val searchDirs = listOfNotNull(parent, parent?.parentFile).distinct()

        // 1. Try reading subtitles.json from episode or show folder
        for (dir in searchDirs) {
            val jsonFile = java.io.File(dir, "subtitles.json")
            if (jsonFile.exists() && jsonFile.length() > 0) {
                try {
                    val content = jsonFile.readText()
                    val arr = org.json.JSONArray(content)
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val lang = obj.optString("language", "")
                        val fileName = obj.optString("fileName", "")
                        if (lang.isNotBlank() && fileName.isNotBlank()) {
                            val candidate = java.io.File(dir, fileName)
                            val altCandidate = if (parent != null && parent != dir) java.io.File(parent, fileName) else null
                            val resolvedFile = when {
                                candidate.exists() && candidate.length() > 0 -> candidate
                                altCandidate != null && altCandidate.exists() && altCandidate.length() > 0 -> altCandidate
                                else -> null
                            }
                            if (resolvedFile != null) {
                                found.add(Pair(resolvedFile, lang))
                            }
                        }
                    }
                    if (found.isNotEmpty()) break
                } catch (_: Exception) {}
            }
        }

        // 2. If no subtitles found via subtitles.json, scan subtitle files on disk
        if (found.isEmpty() && parent != null) {
            val files = parent.listFiles { f ->
                f.isFile && (f.extension.equals("vtt", ignoreCase = true) || f.extension.equals("srt", ignoreCase = true))
            }?.sortedBy { it.name } ?: emptyList()

            for ((index, f) in files.withIndex()) {
                val name = f.nameWithoutExtension
                val isLegacyNumeric = name.matches(Regex("(?i)^sub_\\d+$")) || name.matches(Regex("^\\d+$"))

                val display = if (isLegacyNumeric) {
                    detectSubtitleLanguage(f, index, viewModel?.playInfo?.subTitleList)
                } else {
                    val rawLang = if (name.contains("__")) {
                        name.substringAfterLast("__")
                    } else if (name.contains("_") && !name.startsWith("sub_")) {
                        name.substringAfterLast("_")
                    } else {
                        name
                    }
                    mapLanguageCodeToName(rawLang)
                }
                found.add(Pair(f, display))
            }

            // Persist detected subtitles into subtitles.json so future loads are instant
            if (found.isNotEmpty()) {
                try {
                    val arr = org.json.JSONArray()
                    for ((file, lang) in found) {
                        val item = org.json.JSONObject()
                        item.put("language", lang)
                        item.put("fileName", file.name)
                        arr.put(item)
                    }
                    val jsonFile = java.io.File(parent, "subtitles.json")
                    jsonFile.writeText(arr.toString())
                } catch (_: Throwable) {}
            }
        }

        // Make display names unique if duplicates occur, retaining clean names
        val uniqueFound = mutableListOf<Pair<java.io.File, String>>()
        val countMap = mutableMapOf<String, Int>()
        for ((file, lang) in found) {
            val count = countMap.getOrDefault(lang, 0) + 1
            countMap[lang] = count
            val finalName = if (count > 1) "$lang ($count)" else lang
            uniqueFound.add(Pair(file, finalName))
        }
        uniqueFound
    }

    var selectedOfflineSub by remember(activeFileToPlay, localSubtitles) {
        mutableStateOf(
            localSubtitles.find { it.second.contains("eng", ignoreCase = true) } ?: localSubtitles.firstOrNull()
        )
    }
    val latestSelectedOfflineSub by androidx.compose.runtime.rememberUpdatedState(selectedOfflineSub)
    var selectedOfflineSpeed by remember { mutableStateOf(1.0f) }
    var activeOfflineSheet by remember { mutableStateOf<String?>(null) } // "player_settings", "subtitle", "speed"

    var isOfflineControllerVisible by remember { mutableStateOf(true) }
    var isOfflinePlaying by remember { mutableStateOf(true) }
    var currentOfflineProgressMs by remember { mutableStateOf(0L) }
    var offlineDurationMs by remember { mutableStateOf(0L) }
    var isOfflineBuffering by remember { mutableStateOf(false) }
    var isOfflineSeeking by remember { mutableStateOf(false) }
    var offlineSeekPositionMs by remember { mutableStateOf(0L) }
    var offlineSeekFraction by remember { mutableStateOf(0f) }
    var lastOfflineSeekFinishedTime by remember { mutableStateOf(0L) }

    val offlinePosterFile = remember(activeFileToPlay) {
        val candidateDirs = listOfNotNull(activeFileToPlay.parentFile, activeFileToPlay.parentFile?.parentFile)
        for (d in candidateDirs) {
            val p = java.io.File(d, "poster.jpg")
            if (p.exists() && p.length() > 0) return@remember p
        }
        null
    }

    // Double-Tap Gesture Indicator States
    var offlineDoubleTapSide by remember { mutableStateOf<String?>(null) }
    var offlineDoubleTapText by remember { mutableStateOf<String?>(null) }
    var offlineGestureTrigger by remember { mutableStateOf(0L) }
    var isOfflineLongPressFastForwarding by remember { mutableStateOf(false) }
    var offlineSpeedBeforeLongPress by remember { mutableStateOf(1.0f) }
    var isOfflineScreenLocked by remember { mutableStateOf(false) }
    var isOfflineNightMode by remember { mutableStateOf(false) }
    var isOfflineHardwareDecoder by remember { mutableStateOf(true) }
    var offlineResizeMode by remember { mutableStateOf(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var offlinePlayerViewRef by remember { mutableStateOf<androidx.media3.ui.PlayerView?>(null) }

    val audioManager = remember(context) {
        context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
    }
    var loudnessEnhancer by remember { mutableStateOf<android.media.audiofx.LoudnessEnhancer?>(null) }

    var gestureIndicatorType by remember { mutableStateOf<String?>(null) }
    var gestureIndicatorValue by remember { mutableStateOf(0) }
    var gestureIndicatorDismissTrigger by remember { mutableStateOf(0L) }
    var gestureDragInitialVolume by remember { mutableStateOf(0) }
    var gestureDragInitialBrightness by remember { mutableStateOf(0.5f) }

    LaunchedEffect(gestureIndicatorDismissTrigger) {
        if (gestureIndicatorDismissTrigger > 0L) {
            delay(1000)
            gestureIndicatorType = null
        }
    }

    val offlineConfiguration = androidx.compose.ui.platform.LocalConfiguration.current
    val isOfflineFullscreen = offlineConfiguration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val offlineActivity = context as? android.app.Activity
    val isOfflineInPip = offlineActivity?.isInPictureInPictureMode ?: false

    BackHandler {
        if (activeOfflineSheet != null) {
            activeOfflineSheet = null
        } else {
            offlineActivity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            offlineActivity?.window?.decorView?.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
            onDismiss()
        }
    }

    val offlinePrefs = remember(context) { context.getSharedPreferences("offline_playback_prefs", android.content.Context.MODE_PRIVATE) }
    val progressKey = remember(activeFileToPlay) { "resume_pos_${activeFileToPlay.absolutePath}" }
    val savedPositionMs = remember(activeFileToPlay) { offlinePrefs.getLong(progressKey, 0L) }
    var hasRestoredSavedPosition by remember(activeFileToPlay) { mutableStateOf(false) }

    val exoPlayer = remember(activeFileToPlay) {
        val mediaItemBuilder = androidx.media3.common.MediaItem.Builder()
            .setUri(android.net.Uri.fromFile(activeFileToPlay))

        if (localSubtitles.isNotEmpty()) {
            val defaultSub = localSubtitles.find { it.second.contains("eng", ignoreCase = true) } ?: localSubtitles.firstOrNull()
            val subConfigs = localSubtitles.map { (subFile, display) ->
                val isVttContent = try {
                    subFile.bufferedReader().use { reader ->
                        val firstLine = reader.readLine()?.trimStart('\uFEFF', ' ', '\t') ?: ""
                        firstLine.startsWith("WEBVTT", ignoreCase = true)
                    }
                } catch (_: Exception) { false }
                val mimeType = if (subFile.extension.equals("vtt", ignoreCase = true) || isVttContent) {
                    androidx.media3.common.MimeTypes.TEXT_VTT
                } else {
                    androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
                }
                androidx.media3.common.MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(subFile))
                    .setMimeType(mimeType)
                    .setLanguage(display)
                    .setLabel(display)
                    .setSelectionFlags(if (subFile == defaultSub?.first) androidx.media3.common.C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
            }
            mediaItemBuilder.setSubtitleConfigurations(subConfigs)
        }

        androidx.media3.exoplayer.ExoPlayer.Builder(context).build().apply {
            setMediaItem(mediaItemBuilder.build())
            prepare()
            if (savedPositionMs > 5000L) {
                seekTo(savedPositionMs)
            }
            playWhenReady = true
        }
    }

    DisposableEffect(exoPlayer) {
        try {
            val audioSessionId = exoPlayer.audioSessionId
            if (audioSessionId != androidx.media3.common.C.AUDIO_SESSION_ID_UNSET) {
                val enhancer = android.media.audiofx.LoudnessEnhancer(audioSessionId)
                enhancer.enabled = true
                loudnessEnhancer = enhancer
            }
        } catch (_: Exception) {}
        onDispose {
            try {
                loudnessEnhancer?.release()
            } catch (_: Exception) {}
            loudnessEnhancer = null
        }
    }

    fun applyOfflineSubtitleSelection(
        player: androidx.media3.exoplayer.ExoPlayer,
        target: Pair<java.io.File, String>?
    ) {
        if (target == null) {
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
                .build()
            return
        }
        val paramsBuilder = player.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(target.second)

        val textTracks = player.currentTracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT }
        var matched = false
        for (group in textTracks) {
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                if (format.label.equals(target.second, ignoreCase = true) ||
                    format.language.equals(target.second, ignoreCase = true) ||
                    format.id.equals(target.second, ignoreCase = true)
                ) {
                    paramsBuilder.setOverrideForType(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, i))
                    matched = true
                    break
                }
            }
            if (matched) break
        }
        if (!matched && textTracks.isNotEmpty()) {
            val targetIdx = localSubtitles.indexOfFirst { it.first.absolutePath == target.first.absolutePath }
            if (targetIdx in textTracks.indices) {
                paramsBuilder.setOverrideForType(androidx.media3.common.TrackSelectionOverride(textTracks[targetIdx].mediaTrackGroup, 0))
            }
        }
        player.trackSelectionParameters = paramsBuilder.build()
    }

    // Default subtitles: automatically enable English or first available subtitle if present
    LaunchedEffect(exoPlayer, localSubtitles) {
        applyOfflineSubtitleSelection(exoPlayer, selectedOfflineSub)
    }

    DisposableEffect(fileToPlay) {
        offlineActivity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        offlineActivity?.window?.decorView?.systemUiVisibility = (
            android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
            or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        )
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                isOfflineBuffering = (state == androidx.media3.common.Player.STATE_BUFFERING)
                if (state == androidx.media3.common.Player.STATE_READY) {
                    val dur = exoPlayer.duration
                    if (dur > 0) offlineDurationMs = dur
                }
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                val dur = exoPlayer.duration
                if (dur > 0) offlineDurationMs = dur
            }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                applyOfflineSubtitleSelection(exoPlayer, latestSelectedOfflineSub)
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                isOfflinePlaying = playWhenReady
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            try {
                val lastPos = exoPlayer.currentPosition
                val totalDur = exoPlayer.duration
                if (totalDur > 0 && lastPos > 5000L && lastPos < (totalDur - 10000L)) {
                    offlinePrefs.edit().putLong(progressKey, lastPos).apply()
                } else if (totalDur > 0 && lastPos >= (totalDur - 10000L)) {
                    // Cleared if completed/nearly finished
                    offlinePrefs.edit().remove(progressKey).apply()
                }
            } catch (_: Exception) {}
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            offlineActivity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            offlineActivity?.window?.decorView?.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    // Keep orientation strictly locked to horizontal landscape & keep system bars hidden
    LaunchedEffect(Unit) {
        if (offlineActivity != null) {
            offlineActivity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            offlineActivity.window.decorView.systemUiVisibility = (
                android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        }
    }

    // Progress ticker & auto-save playback position
    LaunchedEffect(isOfflinePlaying) {
        if (isOfflinePlaying) {
            var tickerCounter = 0
            while (true) {
                if (!isOfflineSeeking && System.currentTimeMillis() - lastOfflineSeekFinishedTime > 1200L) {
                    val pos = exoPlayer.currentPosition
                    val dur = exoPlayer.duration
                    if (dur > 0) {
                        currentOfflineProgressMs = pos
                        offlineDurationMs = dur
                        // Save progress every 5 seconds
                        tickerCounter++
                        if (tickerCounter % 5 == 0 && pos > 5000L && pos < (dur - 10000L)) {
                            offlinePrefs.edit().putLong(progressKey, pos).apply()
                        }
                    }
                }
                delay(1000)
            }
        }
    }

    // Auto-hide controller
    LaunchedEffect(isOfflineControllerVisible, isOfflinePlaying, isOfflineSeeking) {
        if (isOfflineControllerVisible && isOfflinePlaying && !isOfflineSeeking) {
            delay(4000)
            isOfflineControllerVisible = false
        }
    }

    // Reset gesture animation
    LaunchedEffect(offlineGestureTrigger) {
        if (offlineGestureTrigger > 0L) {
            delay(750)
            offlineDoubleTapSide = null
            offlineDoubleTapText = null
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                val view = android.view.LayoutInflater.from(ctx).inflate(com.example.R.layout.texture_player_view, null) as androidx.media3.ui.PlayerView
                offlinePlayerViewRef = view
                view.keepScreenOn = true
                view.isHapticFeedbackEnabled = false
                view.isSoundEffectsEnabled = false
                view.useController = false
                view.resizeMode = offlineResizeMode
                view.apply {
                    subtitleView?.setViewType(androidx.media3.ui.SubtitleView.VIEW_TYPE_CANVAS)
                    val cleanStyle = androidx.media3.ui.CaptionStyleCompat(
                        android.graphics.Color.WHITE,
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                        androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        android.graphics.Color.BLACK,
                        null
                    )
                    subtitleView?.setStyle(cleanStyle)
                    player = exoPlayer
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        if (isOfflineNightMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f))
            )
        }

        // Universal Gestures Layer (Vertical Drag: Left=Brightness, Right=Volume (up to 200%), Tap=Toggle UI, Double tap Left=-5s, Center=Pause/Play, Right=+10s)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(isOfflineScreenLocked) {
                    if (isOfflineScreenLocked) return@pointerInput
                    val width = size.width
                    val height = size.height
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            val isLeft = offset.x < width * 0.5f
                            if (isLeft) {
                                // Left side: Brightness
                                val activity = context as? android.app.Activity
                                val cur = activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f }
                                    ?: try {
                                        android.provider.Settings.System.getInt(
                                            context.contentResolver,
                                            android.provider.Settings.System.SCREEN_BRIGHTNESS
                                        ) / 255f
                                    } catch (_: Exception) { 0.5f }
                                gestureDragInitialBrightness = cur
                                gestureIndicatorType = "brightness"
                                gestureIndicatorValue = (cur * 100).roundToInt()
                            } else {
                                // Right side: Volume (up to 200%)
                                val curVol = audioManager?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) ?: 0
                                val maxVol = audioManager?.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) ?: 15
                                val currentGain: Int = try { loudnessEnhancer?.targetGain?.toInt() ?: 0 } catch (_: Exception) { 0 }
                                val initialPct: Int = if (currentGain > 0) {
                                    100 + (currentGain / 10).coerceIn(1, 100)
                                } else if (maxVol > 0) {
                                    ((curVol.toFloat() / maxVol.toFloat()) * 100f).roundToInt()
                                } else {
                                    0
                                }
                                gestureDragInitialVolume = initialPct
                                gestureIndicatorType = "volume"
                                gestureIndicatorValue = initialPct
                            }
                            gestureIndicatorDismissTrigger = System.currentTimeMillis()
                        },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            if (gestureIndicatorType == "brightness") {
                                val activity = context as? android.app.Activity
                                val delta = -dragAmount / (height * 0.75f)
                                gestureDragInitialBrightness = (gestureDragInitialBrightness + delta).coerceIn(0.01f, 1.0f)
                                val lp = activity?.window?.attributes
                                if (lp != null) {
                                    lp.screenBrightness = gestureDragInitialBrightness
                                    activity.window.attributes = lp
                                }
                                gestureIndicatorValue = (gestureDragInitialBrightness * 100).roundToInt()
                            } else if (gestureIndicatorType == "volume") {
                                val deltaPct = (-dragAmount / (height * 0.75f)) * 200f
                                gestureDragInitialVolume = (gestureDragInitialVolume + deltaPct.roundToInt()).coerceIn(0, 200)
                                val maxVol = audioManager?.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) ?: 15
                                if (gestureDragInitialVolume <= 100) {
                                    try { loudnessEnhancer?.setTargetGain(0) } catch (_: Exception) {}
                                    val targetSysVol = ((gestureDragInitialVolume / 100f) * maxVol).roundToInt()
                                    audioManager?.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, targetSysVol, 0)
                                } else {
                                    audioManager?.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, maxVol, 0)
                                    val boostPct = gestureDragInitialVolume - 100
                                    val gainMb = boostPct * 10
                                    try {
                                        loudnessEnhancer?.setTargetGain(gainMb)
                                        loudnessEnhancer?.enabled = true
                                    } catch (_: Exception) {}
                                }
                                gestureIndicatorValue = gestureDragInitialVolume
                            }
                            gestureIndicatorDismissTrigger = System.currentTimeMillis()
                        },
                        onDragEnd = {
                            gestureIndicatorDismissTrigger = System.currentTimeMillis()
                        },
                        onDragCancel = {
                            gestureIndicatorDismissTrigger = System.currentTimeMillis()
                        }
                    )
                }
                .pointerInput(isOfflineScreenLocked) {
                    if (isOfflineScreenLocked) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var isHolding = false
                        var hasMovedOrDragged = false
                        val touchSlop = viewConfiguration.touchSlop

                        try {
                            val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                            withTimeout(longPressTimeout) {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    if (change == null || !change.pressed) {
                                        hasMovedOrDragged = true
                                        break
                                    }
                                    if ((change.position - down.position).getDistance() > touchSlop ||
                                        event.changes.count { it.pressed } > 1 ||
                                        gestureIndicatorType != null
                                    ) {
                                        hasMovedOrDragged = true
                                        break
                                    }
                                }
                            }
                        } catch (_: androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException) {
                            // Long press triggered only if user held still without dragging
                            if (!hasMovedOrDragged && gestureIndicatorType == null && exoPlayer.isPlaying) {
                                isHolding = true
                                offlineSpeedBeforeLongPress = exoPlayer.playbackParameters.speed
                                exoPlayer.setPlaybackSpeed(2.0f)
                                isOfflineLongPressFastForwarding = true
                            }
                        }

                        if (isHolding) {
                            // Keep playing at 2.0x until pointer is released
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || !change.pressed) {
                                    break
                                }
                            }
                            // Pointer released: restore previous playback speed
                            exoPlayer.setPlaybackSpeed(offlineSpeedBeforeLongPress)
                            isOfflineLongPressFastForwarding = false
                        }
                    }
                }
                .pointerInput(isOfflineScreenLocked) {
                    detectTapGestures(
                        onTap = {
                            isOfflineControllerVisible = !isOfflineControllerVisible
                        },
                        onDoubleTap = if (isOfflineScreenLocked) null else { tapOffset: androidx.compose.ui.geometry.Offset ->
                            val width = size.width.toFloat()
                            val x = tapOffset.x
                            val leftBoundary = width * 0.35f
                            val rightBoundary = width * 0.65f

                            when {
                                x < leftBoundary -> {
                                    // Left: rewind 5s
                                    val current = exoPlayer.currentPosition
                                    val target = (current - 5000L).coerceAtLeast(0L)
                                    exoPlayer.seekTo(target)
                                    offlineDoubleTapSide = "left"
                                    offlineDoubleTapText = "-5s"
                                    offlineGestureTrigger = System.currentTimeMillis()
                                }
                                x > rightBoundary -> {
                                    // Right: forward 10s
                                    val current = exoPlayer.currentPosition
                                    val dur = exoPlayer.duration
                                    val target = if (dur > 0) (current + 10000L).coerceAtMost(dur) else current + 10000L
                                    exoPlayer.seekTo(target)
                                    offlineDoubleTapSide = "right"
                                    offlineDoubleTapText = "+10s"
                                    offlineGestureTrigger = System.currentTimeMillis()
                                }
                                else -> {
                                    // Center: toggle play / pause
                                    if (exoPlayer.isPlaying) {
                                        exoPlayer.pause()
                                        isOfflinePlaying = false
                                        offlineDoubleTapSide = "center"
                                        offlineDoubleTapText = "PAUSE"
                                    } else {
                                        exoPlayer.play()
                                        isOfflinePlaying = true
                                        offlineDoubleTapSide = "center"
                                        offlineDoubleTapText = "PLAY"
                                    }
                                    offlineGestureTrigger = System.currentTimeMillis()
                                }
                            }
                        }
                    )
                }
        )

        // Double-Tap Animated Feedback Badges
        androidx.compose.animation.AnimatedVisibility(
            visible = offlineDoubleTapSide != null,
            enter = fadeIn(tween(150)) + scaleIn(tween(150)),
            exit = fadeOut(tween(250)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                when (offlineDoubleTapSide) {
                    "left" -> {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(0.38f)
                                .align(Alignment.CenterStart)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color.White.copy(alpha = 0.22f), Color.Transparent)
                                )
                            ),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Filled.Replay5, contentDescription = "Rewind 5s", tint = Color.White, modifier = Modifier.size(46.dp))
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(text = offlineDoubleTapText ?: "-5s", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    "right" -> {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(0.38f)
                                .align(Alignment.CenterEnd)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color.Transparent, Color.White.copy(alpha = 0.22f))
                                )
                            ),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Filled.Forward10, contentDescription = "Forward 10s", tint = Color.White, modifier = Modifier.size(46.dp))
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(text = offlineDoubleTapText ?: "+10s", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    "center" -> {
                        Box(
                            modifier = Modifier
                                .size(80.dp)
                                .align(Alignment.Center)
                                .background(Color.Black.copy(alpha = 0.65f), shape = RoundedCornerShape(20.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    if (isOfflinePlaying) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                    contentDescription = "Play/Pause",
                                    tint = Color.White,
                                    modifier = Modifier.size(40.dp)
                                )
                                Text(
                                    text = offlineDoubleTapText ?: "",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // Long-Press 2X Speed HUD Pill Overlay (YouTube / MX Player style)
        androidx.compose.animation.AnimatedVisibility(
            visible = isOfflineLongPressFastForwarding,
            enter = fadeIn(tween(120)) + scaleIn(tween(120)),
            exit = fadeOut(tween(200)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 28.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black.copy(alpha = 0.75f))
                    .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.FastForward,
                        contentDescription = "2x Speed",
                        tint = Color(0xFF2DD4BF),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "2X Speed",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    )
                }
            }
        }

        // Swipe Gesture HUD Overlay (Compact top pill: Volume 0-200% & Brightness 0-100%)
        GestureIndicatorHud(
            gestureIndicatorType = gestureIndicatorType,
            gestureIndicatorValue = gestureIndicatorValue,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 28.dp)
        )

        // Custom Playback Controller Overlay (matching normal player)
        androidx.compose.animation.AnimatedVisibility(
            visible = isOfflineControllerVisible && !isOfflineInPip,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            if (isOfflineScreenLocked) {
                // Locked Fullscreen Mode
                Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 24.dp)
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.65f))
                            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                            .clickable { isOfflineScreenLocked = false },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = "Unlock Screen",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Top Bar: Back, Title, Night Mode, Screen Lock, HW Decoder, Settings
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopStart)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Black.copy(alpha = 0.8f), Color.Transparent)
                                )
                            )
                            .statusBarsPadding()
                            .clickable(enabled = false) {}
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f, fill = false)
                        ) {
                            IconButton(onClick = {
                                offlineActivity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                                offlineActivity?.window?.decorView?.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
                                onDismiss()
                            }) {
                                Icon(Icons.Filled.ArrowBack, contentDescription = "Close Player", tint = Color.White)
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = displayTitle,
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Night Mode Eye Protection Filter
                            IconButton(onClick = { isOfflineNightMode = !isOfflineNightMode }) {
                                Icon(
                                    imageVector = if (isOfflineNightMode) Icons.Filled.Brightness2 else Icons.Outlined.Brightness2,
                                    contentDescription = "Night Mode",
                                    tint = if (isOfflineNightMode) Color(0xFFFBBF24) else Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }

                            // Lock Screen Controls
                            IconButton(onClick = { isOfflineScreenLocked = true }) {
                                Icon(
                                    imageVector = Icons.Filled.LockOpen,
                                    contentDescription = "Lock Screen",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }

                            // Hardware / Software Decoder Mode Toggle
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 6.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color.White.copy(alpha = 0.15f))
                                    .clickable { isOfflineHardwareDecoder = !isOfflineHardwareDecoder }
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = if (isOfflineHardwareDecoder) "HW" else "SW",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // Center Buffering Spinner
                    if (isOfflineBuffering) {
                        CircularProgressIndicator(
                            color = CinematicRed,
                            modifier = Modifier.align(Alignment.Center).size(48.dp)
                        )
                    }

                    // Floating "Next Episode" Button in the last 5 minutes (300,000ms) for downloaded videos
                    val offlineRemainingMs = offlineDurationMs - currentOfflineProgressMs
                    if (nextOfflineEpisodeFile != null && offlineDurationMs > 0 && offlineRemainingMs in 1L..300_000L) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 24.dp, bottom = 96.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(Color.Black.copy(alpha = 0.85f))
                                .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(24.dp))
                                .clickable {
                                    activeFileToPlay = nextOfflineEpisodeFile
                                }
                                .padding(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "Next Episode",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Icon(
                                    imageVector = Icons.Filled.SkipNext,
                                    contentDescription = "Next Episode",
                                    tint = CinematicRed,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    // Bottom Controls: Floating Seek Preview + Timeline + Quick Actions Row
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomStart)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                                )
                            )
                            .navigationBarsPadding()
                            .clickable(enabled = false) {}
                    ) {
                        // Floating Seek Preview Popup
                        androidx.compose.animation.AnimatedVisibility(
                            visible = isOfflineSeeking,
                            enter = fadeIn(tween(120)) + scaleIn(tween(120)),
                            exit = fadeOut(tween(120))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.Bottom
                            ) {
                                Spacer(modifier = Modifier.size(32.dp))
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 8.dp)
                                ) {
                                    SeekPreviewPopup(
                                        seekMs = offlineSeekPositionMs,
                                        fraction = offlineSeekFraction,
                                        previewSource = fileToPlay
                                    )
                                }
                                Spacer(modifier = Modifier.width(120.dp))
                            }
                        }

                        // Play/Pause + Time Progress Row (Matching main PlayerScreen)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    if (exoPlayer.isPlaying) {
                                        exoPlayer.pause()
                                        isOfflinePlaying = false
                                    } else {
                                        exoPlayer.play()
                                        isOfflinePlaying = true
                                    }
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = if (isOfflinePlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = "Play/Pause",
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Text(
                                text = formatTime(if (isOfflineSeeking) offlineSeekPositionMs else currentOfflineProgressMs),
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )

                            VideoProgressBar(
                                currentPositionMs = if (isOfflineSeeking) offlineSeekPositionMs else currentOfflineProgressMs,
                                durationMs = offlineDurationMs,
                                onSeek = { offlineSeekPositionMs = it },
                                onSeekFinished = { targetMs ->
                                    lastOfflineSeekFinishedTime = System.currentTimeMillis()
                                    currentOfflineProgressMs = targetMs
                                    exoPlayer.seekTo(targetMs)
                                },
                                onSeekingChanged = { seeking, ms, frac ->
                                    isOfflineSeeking = seeking
                                    if (seeking) {
                                        isOfflineControllerVisible = true
                                    }
                                    offlineSeekPositionMs = ms
                                    offlineSeekFraction = frac
                                },
                                enabled = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 12.dp)
                            )

                            Text(
                                text = formatTime(offlineDurationMs),
                                color = Color.White.copy(alpha = 0.8f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        // Fullscreen Quick Actions Row (Subtitle, Speed, Aspect Ratio, PIP)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            // 1. Subtitle
                            val subLabel = selectedOfflineSub?.second?.take(8) ?: "Off"
                            FullscreenQuickActionButton(
                                icon = Icons.Filled.Subtitles,
                                label = subLabel,
                                onClick = { activeOfflineSheet = "subtitle" }
                            )

                            // 2. Playback Speed
                            val currentSpeed = exoPlayer.playbackParameters.speed
                            val speedLabel = if (currentSpeed == 1.0f) "1.0x" else "${currentSpeed}x"
                            FullscreenQuickActionButton(
                                icon = Icons.Filled.Speed,
                                label = speedLabel,
                                onClick = { activeOfflineSheet = "speed" }
                            )

                            // 3. Aspect Ratio / Fit / Zoom / Stretch
                            val fitText = when (offlineResizeMode) {
                                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom"
                                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Stretch"
                                else -> "Fit"
                            }
                            FullscreenQuickActionButton(
                                icon = Icons.Filled.AspectRatio,
                                label = fitText,
                                onClick = {
                                    offlineResizeMode = when (offlineResizeMode) {
                                        androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                        androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
                                        else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    }
                                    offlinePlayerViewRef?.resizeMode = offlineResizeMode
                                }
                            )

                            // 4. Picture-In-Picture Mode
                            FullscreenQuickActionButton(
                                icon = Icons.Filled.PictureInPictureAlt,
                                label = "PIP",
                                onClick = {
                                    if (offlineActivity != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                        offlineActivity.enterPictureInPictureMode(
                                            android.app.PictureInPictureParams.Builder().build()
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }

        // Offline Playback Settings Sheet (Subtitles & Playback Speed only)
        if (activeOfflineSheet != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .clickable { activeOfflineSheet = null }
            ) {
                Card(
                    modifier = Modifier
                        .align(if (isOfflineFullscreen) Alignment.Center else Alignment.BottomCenter)
                        .padding(if (isOfflineFullscreen) 24.dp else 0.dp)
                        .fillMaxWidth(if (isOfflineFullscreen) 0.6f else 1f)
                        .fillMaxHeight(if (isOfflineFullscreen) 0.85f else 0.6f)
                        .clickable(enabled = false) {},
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E20)),
                    shape = if (isOfflineFullscreen) RoundedCornerShape(16.dp) else RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (!isOfflineFullscreen) Modifier.navigationBarsPadding() else Modifier)
                            .padding(20.dp)
                    ) {
                        // Header row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = when (activeOfflineSheet) {
                                    "player_settings" -> "Playback Settings"
                                    "subtitle" -> "Select subtitle"
                                    "speed" -> "Playback speed"
                                    else -> ""
                                },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFE2E8F0)
                            )
                            IconButton(onClick = { activeOfflineSheet = null }) {
                                Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color(0xFF94A3B8))
                            }
                        }

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 12.dp),
                            color = Color.Gray.copy(alpha = 0.2f)
                        )

                        if (activeOfflineSheet == "player_settings") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                // 1. Subtitles
                                val currentSubText = selectedOfflineSub?.second ?: "Off"
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { activeOfflineSheet = "subtitle" }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.ClosedCaption, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(16.dp))
                                        Text("Subtitles", color = Color.White, fontSize = 14.sp)
                                    }
                                    Text(currentSubText, color = CinematicRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                }

                                // 2. Playback Speed
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { activeOfflineSheet = "speed" }
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.Speed, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(16.dp))
                                        Text("Playback Speed", color = Color.White, fontSize = 14.sp)
                                    }
                                    Text("${selectedOfflineSpeed}x", color = CinematicRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        } else if (activeOfflineSheet == "subtitle") {
                            val subtitleOptions = listOf<Pair<java.io.File?, String>>(Pair(null, "None")) + localSubtitles.map { Pair(it.first, it.second) }
                            val chunked = subtitleOptions.chunked(2)
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                            ) {
                                items(chunked.size) { index ->
                                    val rowItems = chunked[index]
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        rowItems.forEach { subItem ->
                                            val isSelected = (subItem.first == selectedOfflineSub?.first)
                                            Button(
                                                onClick = {
                                                    selectedOfflineSub = if (subItem.first == null) null else Pair(subItem.first!!, subItem.second)
                                                    applyOfflineSubtitleSelection(exoPlayer, selectedOfflineSub)
                                                    activeOfflineSheet = null
                                                },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = if (isSelected) Color(0xFF115E59) else Color(0xFF2D2D30)
                                                ),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(48.dp)
                                            ) {
                                                Text(
                                                    text = subItem.second,
                                                    color = if (isSelected) Color(0xFF2DD4BF) else Color.White,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        if (rowItems.size == 1) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        } else if (activeOfflineSheet == "speed") {
                            val speedOptions = listOf("0.5x", "0.75x", "1.0x (Normal)", "1.25x", "1.5x", "2.0x")
                            val chunked = speedOptions.chunked(2)
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                            ) {
                                items(chunked.size) { index ->
                                    val rowItems = chunked[index]
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        rowItems.forEach { item ->
                                            val speedVal = when (item) {
                                                "0.5x" -> 0.5f
                                                "0.75x" -> 0.75f
                                                "1.0x (Normal)" -> 1.0f
                                                "1.25x" -> 1.25f
                                                "1.5x" -> 1.5f
                                                "2.0x" -> 2.0f
                                                else -> 1.0f
                                            }
                                            val isSelected = Math.abs(selectedOfflineSpeed - speedVal) < 0.05f
                                            Button(
                                                onClick = {
                                                    selectedOfflineSpeed = speedVal
                                                    exoPlayer.setPlaybackSpeed(speedVal)
                                                    activeOfflineSheet = null
                                                },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = if (isSelected) Color(0xFF115E59) else Color(0xFF2D2D30)
                                                ),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(48.dp)
                                            ) {
                                                Text(
                                                    text = item,
                                                    color = if (isSelected) Color(0xFF2DD4BF) else Color.White,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                        }
                                        if (rowItems.size == 1) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun W2GPartyPlayerBottomView(
    room: com.example.data.model.W2GRoomDetail,
    viewModel: MovieViewModel,
    context: android.content.Context,
    onSyncWithHost: () -> Unit = {}
) {
    var chatMessageInput by remember { mutableStateOf("") }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    androidx.compose.runtime.LaunchedEffect(viewModel.w2gMessages.size) {
        if (viewModel.w2gMessages.isNotEmpty()) {
            listState.animateScrollToItem(viewModel.w2gMessages.size - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F0F12))
    ) {
        // 1. Status Bar directly below video player (matches AniFam official W2G UI)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF141418))
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // [LIVE] badge
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xFF22C55E))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "LIVE",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            if (!viewModel.isHostingW2G && viewModel.isGuestWatchingOnOwn) {
                // "Watching on your own" + [Sync with host] button (matches AniFam official app)
                Text(
                    text = "Watching on your own",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.weight(1f))

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFFEF4444),
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onSyncWithHost() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Sync with host",
                            tint = Color.White,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Sync with host",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            } else {
                // [HOST] or [GUEST] badge
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (viewModel.isHostingW2G) Color(0xFFEF4444) else Color(0xFF3B82F6))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (viewModel.isHostingW2G) "HOST" else "GUEST",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                // Playback control description
                Text(
                    text = if (viewModel.isHostingW2G) "You control playback for everyone" else "Playback is synced to the host",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            // Viewers count
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Group,
                    contentDescription = "Members",
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "${room.members ?: 1}",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // Host Avatar & Room Code strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Host Avatar with live indicator dot
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.size(34.dp)) {
                    val hostAvatar = room.host?.fullAvatarUrl ?: ""
                    if (hostAvatar.isNotEmpty()) {
                        AsyncImage(
                            model = hostAvatar,
                            contentDescription = room.host?.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0xFF27272A), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = (room.host?.name ?: "H").take(1).uppercase(),
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    // Red dot indicator
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(Color(0xFFEF4444), CircleShape)
                            .border(1.5.dp, Color(0xFF0F0F12), CircleShape)
                            .align(Alignment.BottomEnd)
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = room.host?.name ?: "Host",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Room Code with Copy
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF1E1F24))
                    .clickable {
                        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        val clip = android.content.ClipData.newPlainText("Room Code", room.public_id)
                        clipboard?.setPrimaryClip(clip)
                        Toast.makeText(context, "Code copied: ${room.public_id}", Toast.LENGTH_SHORT).show()
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "Code: ${room.public_id}",
                    color = Color(0xFFF87171),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.5.sp
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.ContentCopy,
                    contentDescription = "Copy Code",
                    tint = TextSecondary,
                    modifier = Modifier.size(13.dp)
                )
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.06f), thickness = 0.8.dp)

        // 2. Chat messages area (taking full vertical height weight(1f))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (viewModel.w2gMessages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 40.dp),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Text(
                        text = "No messages yet. Say hi!",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 13.sp
                    )
                }
            } else {
                androidx.compose.foundation.lazy.LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(viewModel.w2gMessages) { msg ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top
                        ) {
                            val avatar = msg.user?.fullAvatarUrl ?: ""
                            if (avatar.isNotEmpty()) {
                                AsyncImage(
                                    model = avatar,
                                    contentDescription = msg.user?.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .background(Color(0xFFEF4444), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = (msg.user?.name ?: "U").take(1).uppercase(),
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = msg.user?.name ?: "Member",
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Surface(
                                    color = Color(0xFF1E1F24),
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = msg.body,
                                        color = TextPrimary,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Bottom comment bar (pinned right above phone's back / navigation bar)
        Surface(
            color = Color(0xFF0F0F12),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Pill input box
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(Color(0xFF1E1F24), CircleShape)
                        .border(1.dp, Color.White.copy(alpha = 0.1f), CircleShape)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = chatMessageInput,
                        onValueChange = {
                            if (it.length <= (room.chat?.max_length ?: 200)) {
                                chatMessageInput = it
                            }
                        },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            color = Color.White,
                            fontSize = 14.sp
                        ),
                        singleLine = true,
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(CinematicRed),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { innerTextField ->
                            if (chatMessageInput.isEmpty()) {
                                Text(
                                    text = if (viewModel.w2gSlowModeRemaining > 0) "Slow mode (${viewModel.w2gSlowModeRemaining}s)..." else "Message",
                                    color = Color.White.copy(alpha = 0.4f),
                                    fontSize = 14.sp
                                )
                            }
                            innerTextField()
                        }
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                // Send Button with red paper plane or slow mode countdown
                val isSendEnabled = chatMessageInput.isNotBlank() && viewModel.w2gSlowModeRemaining == 0
                IconButton(
                    onClick = {
                        val toSend = chatMessageInput.trim()
                        if (toSend.isNotEmpty()) {
                            viewModel.sendW2GMessage(
                                text = toSend,
                                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
                            )
                            chatMessageInput = ""
                        }
                    },
                    enabled = isSendEnabled,
                    modifier = Modifier.size(40.dp)
                ) {
                    if (viewModel.w2gSlowModeRemaining > 0) {
                        Text(
                            text = "${viewModel.w2gSlowModeRemaining}s",
                            color = TextSecondary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Send,
                            contentDescription = "Send",
                            tint = if (chatMessageInput.isNotBlank()) Color(0xFFEF4444) else Color.White.copy(alpha = 0.25f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}
