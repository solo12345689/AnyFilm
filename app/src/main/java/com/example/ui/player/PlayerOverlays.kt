package com.example.ui.player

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



fun formatPreviewTime(ms: Long): String {
    val totalSec = maxOf(0L, ms / 1000L)
    val hrs = totalSec / 3600
    val mins = (totalSec % 3600) / 60
    val secs = totalSec % 60
    return if (hrs > 0) {
        String.format("%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format("%d:%02d", mins, secs)
    }
}

@Composable
fun SeekPreviewPopup(
    seekMs: Long,
    fraction: Float,
    previewPlayer: androidx.media3.exoplayer.ExoPlayer? = null,
    previewSource: Any? = null,
    modifier: Modifier = Modifier
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val previewWidthDp = 136.dp
    val previewHeightDp = 76.dp
    val previewWidthPx = with(density) { previewWidthDp.toPx() }
    val timeBadgeWidthDp = 64.dp
    val timeBadgeWidthPx = with(density) { timeBadgeWidthDp.toPx() }
    var containerWidthPx by remember { mutableStateOf(0f) }

    // Live real-time seeking for preview player
    var lastSeekTriggerTime by remember { mutableStateOf(0L) }
    LaunchedEffect(seekMs, previewPlayer) {
        if (previewPlayer != null) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastSeekTriggerTime > 60L) {
                lastSeekTriggerTime = now
                previewPlayer.seekTo(seekMs)
            } else {
                kotlinx.coroutines.delay(60L)
                lastSeekTriggerTime = android.os.SystemClock.uptimeMillis()
                previewPlayer.seekTo(seekMs)
            }
        }
    }

    // Offline bitmap extraction fallback (for local File)
    val retrieverState = produceState<android.media.MediaMetadataRetriever?>(initialValue = null, key1 = previewSource) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            when (previewSource) {
                is java.io.File -> {
                    if (previewSource.exists()) {
                        try {
                            val r = android.media.MediaMetadataRetriever()
                            r.setDataSource(previewSource.absolutePath)
                            r
                        } catch (_: Throwable) { null }
                    } else null
                }
                else -> null
            }
        }
    }
    val retriever = retrieverState.value

    DisposableEffect(retriever) {
        onDispose {
            try { retriever?.release() } catch (_: Throwable) {}
        }
    }

    val frameCache = remember { android.util.LruCache<Long, android.graphics.Bitmap>(30) }
    var previewBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }

    val roundedBucket = (seekMs / 1000L) * 1000L
    LaunchedEffect(roundedBucket, retriever) {
        if (retriever != null) {
            val cached = frameCache.get(roundedBucket)
            if (cached != null) {
                previewBitmap = cached
            } else {
                withContext(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        val timeUs = maxOf(1000L, seekMs * 1000L)
                        val bmp = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                            retriever.getScaledFrameAtTime(
                                timeUs,
                                android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                280,
                                158
                            )
                        } else {
                            retriever.getFrameAtTime(timeUs, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }
                        if (bmp != null) {
                            frameCache.put(roundedBucket, bmp)
                            withContext(kotlinx.coroutines.Dispatchers.Main) {
                                previewBitmap = bmp
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .onGloballyPositioned { coordinates ->
                containerWidthPx = coordinates.size.width.toFloat()
            }
    ) {
        val effectiveWidth = if (containerWidthPx > 0f) containerWidthPx else with(density) { 360.dp.toPx() }
        val thumbX = effectiveWidth * fraction.coerceIn(0f, 1f)
        val hasPreview = (previewPlayer != null || previewBitmap != null)
        val popupWidthPx = if (hasPreview) previewWidthPx else timeBadgeWidthPx
        val halfWidth = popupWidthPx / 2f
        val rawX = thumbX - halfWidth
        val clampedX = if (effectiveWidth > popupWidthPx) {
            rawX.coerceIn(0f, effectiveWidth - popupWidthPx)
        } else {
            0f
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .offset { androidx.compose.ui.unit.IntOffset(clampedX.roundToInt(), 0) }
        ) {
            // 1. Thumbnail Card (16:9) using TextureView preview_card_player_view
            if (hasPreview) {
                Box(
                    modifier = Modifier
                        .size(previewWidthDp, previewHeightDp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF16161A))
                        .border(1.5.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (previewBitmap != null) {
                        Image(
                            bitmap = previewBitmap!!.asImageBitmap(),
                            contentDescription = "Seek Frame",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    if (previewPlayer != null) {
                        AndroidView(
                            factory = { ctx ->
                                val view = android.view.LayoutInflater.from(ctx)
                                    .inflate(com.example.R.layout.preview_card_player_view, null) as androidx.media3.ui.PlayerView
                                view.player = previewPlayer
                                view
                            },
                            update = { view ->
                                if (view.player != previewPlayer) {
                                    view.player = previewPlayer
                                }
                            },
                            onRelease = { view ->
                                view.player = null
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }

            // 2. Floating Time Badge Pill (YouTube/Netflix style)
            Box(
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.90f), RoundedCornerShape(5.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(5.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = formatPreviewTime(seekMs),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun VideoProgressBar(
    currentPositionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    onSeekFinished: (Long) -> Unit,
    onSeekingChanged: ((Boolean, Long, Float) -> Unit)? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    activeColor: Color = Color(0xFFE50914),
    inactiveColor: Color = Color.White.copy(alpha = 0.35f),
    thumbColor: Color = Color(0xFFE50914)
) {
    val totalMs = maxOf(1L, durationMs)
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf(0f) }

    val currentFraction = if (isDragging) {
        dragFraction
    } else {
        (currentPositionMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    }

    val currentTotalMs by rememberUpdatedState(totalMs)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentOnSeekFinished by rememberUpdatedState(onSeekFinished)
    val currentOnSeekingChanged by rememberUpdatedState(onSeekingChanged)

    Box(
        modifier = modifier
            .height(32.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    isDragging = true
                    var fraction = (down.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    dragFraction = fraction
                    var targetMs = (fraction * currentTotalMs).toLong()
                    currentOnSeek(targetMs)
                    currentOnSeekingChanged?.invoke(true, targetMs, fraction)

                    val pointerId = down.id
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId }
                        if (change == null || !change.pressed) {
                            break
                        }
                        change.consume()
                        fraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                        dragFraction = fraction
                        targetMs = (fraction * currentTotalMs).toLong()
                        currentOnSeek(targetMs)
                        currentOnSeekingChanged?.invoke(true, targetMs, fraction)
                    }

                    isDragging = false
                    currentOnSeekingChanged?.invoke(false, targetMs, fraction)
                    currentOnSeekFinished(targetMs)
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(16.dp)
        ) {
            val centerY = size.height / 2f
            val trackHeight = 2.5.dp.toPx()
            val thumbRadius = if (isDragging) 6.5.dp.toPx() else 4.5.dp.toPx()
            val activeWidth = size.width * currentFraction

            // Inactive (background) Track
            drawLine(
                color = inactiveColor,
                start = Offset(0f, centerY),
                end = Offset(size.width, centerY),
                strokeWidth = trackHeight,
                cap = StrokeCap.Round
            )

            // Active (played) Track
            if (activeWidth > 0f) {
                drawLine(
                    color = if (enabled) activeColor else Color.LightGray.copy(alpha = 0.6f),
                    start = Offset(0f, centerY),
                    end = Offset(activeWidth.coerceAtMost(size.width), centerY),
                    strokeWidth = trackHeight,
                    cap = StrokeCap.Round
                )
            }

            // Single clean circular thumb dot
            if (enabled) {
                drawCircle(
                    color = thumbColor,
                    radius = thumbRadius,
                    center = Offset(activeWidth.coerceIn(0f, size.width), centerY)
                )
            }
        }
    }
}


@Composable
fun FullscreenQuickActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    badge: String? = null,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
        } else if (badge != null) {
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = Color.White.copy(alpha = 0.18f),
                modifier = Modifier.padding(end = 6.dp)
            ) {
                Text(
                    text = badge,
                    color = Color.White,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

// Human readable time formatter helper (mm:ss)
@Composable
fun GestureIndicatorHud(
    gestureIndicatorType: String?,
    gestureIndicatorValue: Int,
    modifier: Modifier = Modifier
) {
    androidx.compose.animation.AnimatedVisibility(
        visible = gestureIndicatorType != null,
        enter = fadeIn(tween(100)) + scaleIn(tween(100)),
        exit = fadeOut(tween(250)),
        modifier = modifier
    ) {
        val isVol = gestureIndicatorType == "volume"
        val isBoost = isVol && gestureIndicatorValue > 100
        val icon = if (isVol) {
            if (gestureIndicatorValue == 0) Icons.AutoMirrored.Filled.VolumeMute
            else Icons.AutoMirrored.Filled.VolumeUp
        } else {
            when {
                gestureIndicatorValue < 30 -> Icons.Filled.BrightnessLow
                gestureIndicatorValue < 70 -> Icons.Filled.BrightnessMedium
                else -> Icons.Filled.BrightnessHigh
            }
        }
        val themeColor = if (isBoost) Color(0xFFEF4444) else Color.White
        val maxRange = if (isVol) 200f else 100f
        val fillFrac = (gestureIndicatorValue / maxRange).coerceIn(0f, 1f)
        val valueText = if (isBoost) "$gestureIndicatorValue% (Boost)" else "$gestureIndicatorValue%"

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(Color.Black.copy(alpha = 0.78f))
                .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(20.dp))
                .padding(horizontal = 14.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = themeColor,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .width(76.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.22f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fillFrac)
                            .clip(RoundedCornerShape(2.dp))
                            .background(themeColor)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = valueText,
                    color = themeColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

fun formatTime(milliseconds: Long): String {
    val totalSeconds = milliseconds / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format("%02d:%02d", minutes, seconds)
}
