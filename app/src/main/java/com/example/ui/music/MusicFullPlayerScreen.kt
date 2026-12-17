package com.example.ui.music

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.MusicTrack
import com.example.music.MusicPlayerController
import com.example.music.RepeatMode
import kotlin.math.abs

@Composable
fun MusicFullPlayerScreen(
    isLiked: Boolean,
    onCollapse: () -> Unit,
    onAddToPlaylist: (MusicTrack) -> Unit
) {
    val context = LocalContext.current
    val track by MusicPlayerController.currentTrack.collectAsState()
    val queue by MusicPlayerController.queue.collectAsState()
    val currentIndex by MusicPlayerController.currentIndex.collectAsState()
    val playingFrom by MusicPlayerController.playingFromLabel.collectAsState()
    val isPlaying by MusicPlayerController.isPlaying.collectAsState()
    val isBuffering by MusicPlayerController.isBuffering.collectAsState()
    val positionMs by MusicPlayerController.positionMs.collectAsState()
    val durationMs by MusicPlayerController.durationMs.collectAsState()
    val shuffleEnabled by MusicPlayerController.shuffleEnabled.collectAsState()
    val repeatMode by MusicPlayerController.repeatMode.collectAsState()
    val lyrics by MusicPlayerController.lyrics.collectAsState()
    val isLyricsLoading by MusicPlayerController.isLyricsLoading.collectAsState()
    val errorMsg by MusicPlayerController.errorMessage.collectAsState()

    val current = track ?: return

    var lyricsExpanded by remember(current.id) { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val palettes = remember {
        listOf(
            Color(0xFF3E2D5C),
            Color(0xFF284735),
            Color(0xFF4A2B2B),
            Color(0xFF1F3B4D),
            Color(0xFF473A24)
        )
    }
    val tintColor = palettes[abs(current.id.hashCode()) % palettes.size]

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(tintColor, Color(0xFF141318), Color(0xFF0E0E12))
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp)
        ) {
            // Top bar
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(onClick = onCollapse) {
                        Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Collapse", tint = Color.White, modifier = Modifier.size(30.dp))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                        Text(
                            text = "PLAYING FROM",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.sp
                        )
                        Text(
                            text = playingFrom,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Options", tint = Color.White)
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            containerColor = MusicCardDark
                        ) {
                            DropdownMenuItem(
                                text = { Text("Add to playlist", color = Color.White) },
                                leadingIcon = { Icon(Icons.Filled.PlaylistAdd, null, tint = Color.White) },
                                onClick = {
                                    menuExpanded = false
                                    onAddToPlaylist(current)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Share", color = Color.White) },
                                leadingIcon = { Icon(Icons.Filled.Share, null, tint = Color.White) },
                                onClick = {
                                    menuExpanded = false
                                    shareMusicTrack(context, current)
                                }
                            )
                        }
                    }
                }
            }

            // Artwork
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp, vertical = 18.dp),
                    contentAlignment = Alignment.Center
                ) {
                    MusicArtwork(
                        url = current.artworkUrl,
                        title = current.title,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f),
                        cornerRadius = 14
                    )
                }
            }

            // Title + Artist + Heart
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = current.title,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = current.artist,
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { MusicPlayerController.toggleLike(context, current, isLiked) }) {
                        Icon(
                            imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                            contentDescription = "Like",
                            tint = if (isLiked) SpotifyGreen else Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
                if (errorMsg != null) {
                    Text(
                        text = errorMsg!!,
                        color = Color(0xFFFF8A80),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
                    )
                }
            }

            // Seekbar (Spotify-style thin track + circular green thumb)
            item {
                val safeDuration = durationMs.coerceAtLeast(1L)
                var draggingPos by remember(current.id) { mutableStateOf<Float?>(null) }
                var barWidthPx by remember { mutableIntStateOf(1) }
                val sliderVal = (draggingPos ?: (positionMs.toFloat() / safeDuration.toFloat())).coerceIn(0f, 1f)

                Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(24.dp)
                            .onSizeChanged { barWidthPx = it.width.coerceAtLeast(1) }
                            .pointerInput(current.id, safeDuration) {
                                detectTapGestures { offset ->
                                    val frac = (offset.x / barWidthPx.toFloat()).coerceIn(0f, 1f)
                                    MusicPlayerController.seekTo((frac * safeDuration).toLong())
                                }
                            }
                            .pointerInput(current.id, safeDuration) {
                                detectHorizontalDragGestures(
                                    onDragStart = { offset ->
                                        draggingPos = (offset.x / barWidthPx.toFloat()).coerceIn(0f, 1f)
                                    },
                                    onHorizontalDrag = { change, _ ->
                                        change.consume()
                                        draggingPos = (change.position.x / barWidthPx.toFloat()).coerceIn(0f, 1f)
                                    },
                                    onDragEnd = {
                                        draggingPos?.let { MusicPlayerController.seekTo((it * safeDuration).toLong()) }
                                        draggingPos = null
                                    },
                                    onDragCancel = { draggingPos = null }
                                )
                            },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        // Background track
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color.White.copy(alpha = 0.25f))
                        )
                        // Active track
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(sliderVal)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(SpotifyGreen)
                        )
                        // Circular thumb
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            val thumbSize = 13.dp
                            val offsetX = (maxWidth - thumbSize) * sliderVal
                            Box(
                                modifier = Modifier
                                    .offset(x = offsetX)
                                    .size(thumbSize)
                                    .clip(CircleShape)
                                    .background(SpotifyGreen)
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatDurationMs(if (draggingPos != null) (draggingPos!! * safeDuration).toLong() else positionMs),
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 12.sp
                        )
                        Text(
                            text = formatDurationMs(durationMs),
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 12.sp
                        )
                    }
                }
            }

            // Transport controls: Shuffle, Prev, -10s, Play/Pause, +10s, Next, Repeat
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    IconButton(onClick = { MusicPlayerController.toggleShuffle() }) {
                        Icon(
                            imageVector = Icons.Filled.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (shuffleEnabled) SpotifyGreen else Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    IconButton(onClick = { MusicPlayerController.skipPrevious(context) }) {
                        Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(34.dp))
                    }
                    IconButton(onClick = { MusicPlayerController.seekBy(-10_000L) }) {
                        Icon(Icons.Filled.Replay10, contentDescription = "Rewind 10s", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                    Box(
                        modifier = Modifier
                            .size(66.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                            .clickable { MusicPlayerController.togglePlayPause(context) },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isBuffering) {
                            CircularProgressIndicator(color = Color.Black, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
                        } else {
                            Icon(
                                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = "Play/Pause",
                                tint = Color.Black,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                    IconButton(onClick = { MusicPlayerController.seekBy(10_000L) }) {
                        Icon(Icons.Filled.Forward10, contentDescription = "Forward 10s", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                    IconButton(onClick = { MusicPlayerController.skipNext(context) }) {
                        Icon(Icons.Filled.SkipNext, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(34.dp))
                    }
                    IconButton(onClick = { MusicPlayerController.cycleRepeatMode() }) {
                        Icon(
                            imageVector = if (repeatMode == RepeatMode.ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                            contentDescription = "Repeat",
                            tint = if (repeatMode != RepeatMode.OFF) SpotifyGreen else Color.White.copy(alpha = 0.75f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            // Utility row: Cast/Devices, Share, Queue
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_CAST_SETTINGS))
                        } catch (_: Exception) {
                        }
                    }) {
                        Icon(Icons.Filled.Devices, contentDescription = "Devices", tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(22.dp))
                    }
                    Row {
                        IconButton(onClick = { shareMusicTrack(context, current) }) {
                            Icon(Icons.Filled.Share, contentDescription = "Share", tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { onAddToPlaylist(current) }) {
                            Icon(Icons.Filled.PlaylistAdd, contentDescription = "Add to playlist", tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }

            // Lyrics Card (Screenshot 2)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(tintColor.copy(alpha = 0.65f))
                        .padding(16.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Lyrics", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        if (lyrics != null) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.Black.copy(alpha = 0.28f))
                                    .clickable { lyricsExpanded = !lyricsExpanded }
                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (lyricsExpanded) "Show less" else "Show more",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    when {
                        isLyricsLoading -> {
                            Text("Looking for lyrics...", color = Color.White.copy(alpha = 0.75f), fontSize = 15.sp)
                        }
                        lyrics == null -> {
                            Text("No lyrics available for this track.", color = Color.White.copy(alpha = 0.65f), fontSize = 14.sp)
                        }
                        lyrics!!.syncedLines.isNotEmpty() -> {
                            val allLines = lyrics!!.syncedLines
                            val activeIdx = allLines.indexOfLast { it.timeMs <= positionMs }.coerceAtLeast(0)
                            val linesToShow = if (lyricsExpanded) {
                                allLines
                            } else {
                                allLines.drop((activeIdx - 1).coerceAtLeast(0)).take(6)
                            }
                            linesToShow.forEach { line ->
                                val isCurrentLine = line == allLines.getOrNull(activeIdx)
                                Text(
                                    text = line.text,
                                    color = if (isCurrentLine) Color.White else Color.White.copy(alpha = 0.58f),
                                    fontSize = 17.sp,
                                    fontWeight = if (isCurrentLine) FontWeight.Bold else FontWeight.SemiBold,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { MusicPlayerController.seekTo(line.timeMs) }
                                        .padding(vertical = 4.dp)
                                )
                            }
                        }
                        else -> {
                            val textToShow = if (lyricsExpanded) {
                                lyrics!!.plainText
                            } else {
                                lyrics!!.plainText.lineSequence().take(6).joinToString("\n")
                            }
                            Text(
                                text = textToShow,
                                color = Color.White.copy(alpha = 0.9f),
                                fontSize = 16.sp,
                                lineHeight = 24.sp
                            )
                        }
                    }
                }
            }

            // Up Next header (Screenshot 2)
            item {
                Text(
                    text = "Up next",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp)
                )
            }

            val upNextTracks = if (currentIndex + 1 < queue.size) queue.drop(currentIndex + 1) else emptyList()
            if (upNextTracks.isEmpty()) {
                item {
                    Text(
                        text = "Queue is empty",
                        color = Color.White.copy(alpha = 0.5f),
                        fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            } else {
                itemsIndexed(upNextTracks, key = { idx, t -> "${t.source.id}_${t.id}_$idx" }) { _, itemTrack ->
                    MusicTrackRow(
                        track = itemTrack,
                        isCurrent = false,
                        onClick = {
                            MusicPlayerController.playTrack(context, itemTrack, queue, playingFrom)
                        },
                        onAddToPlaylist = onAddToPlaylist
                    )
                }
            }
        }
    }
}
