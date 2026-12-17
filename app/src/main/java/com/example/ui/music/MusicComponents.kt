package com.example.ui.music

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.local.MusicPlaylistEntity
import com.example.data.local.MusicPlaylistTrackEntity
import com.example.data.model.MusicTrack
import com.example.music.MusicPlayerController

val SpotifyGreen = Color(0xFF1DB954)
val MusicSurfaceDark = Color(0xFF121212)
val MusicCardDark = Color(0xFF1E1E24)
const val ANYFILM_DOWNLOAD_URL = "https://anyfilm.pages.dev/"

fun shareMusicTrack(context: android.content.Context, track: MusicTrack) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(
            Intent.EXTRA_TEXT,
            "Listening to ${track.title} by ${track.artist} on AnyFilm\nDownload AnyFilm: $ANYFILM_DOWNLOAD_URL"
        )
    }
    context.startActivity(Intent.createChooser(send, "Share track"))
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}

@Composable
fun MusicArtwork(
    url: String,
    title: String,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 8
) {
    if (url.isNotBlank()) {
        AsyncImage(
            model = url,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .clip(RoundedCornerShape(cornerRadius.dp))
                .background(MusicCardDark)
        )
    } else {
        val hash = kotlin.math.abs(title.hashCode())
        val c1 = Color(0xFF283593 + (hash % 0x333333))
        val c2 = Color(0xFF121212)
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(cornerRadius.dp))
                .background(Brush.linearGradient(listOf(c1, c2))),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.MusicNote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.75f),
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
fun MusicMiniPlayer(
    track: MusicTrack,
    isPlaying: Boolean,
    isBuffering: Boolean,
    isLiked: Boolean,
    progress: Float,
    onTogglePlay: () -> Unit,
    onToggleLike: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF26232E))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MusicArtwork(
                url = track.artworkUrl,
                title = track.title,
                modifier = Modifier.size(44.dp),
                cornerRadius = 6
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track.artist,
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onToggleLike, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = "Like",
                    tint = if (isLiked) SpotifyGreen else Color.White,
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(onClick = onTogglePlay, modifier = Modifier.size(36.dp)) {
                if (isBuffering) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = "Play/Pause",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp),
            color = Color.White,
            trackColor = Color.White.copy(alpha = 0.2f)
        )
    }
}

@Composable
fun MusicTrackRow(
    track: MusicTrack,
    isCurrent: Boolean,
    onClick: () -> Unit,
    onAddToPlaylist: (MusicTrack) -> Unit,
    extraMenuAction: Pair<String, () -> Unit>? = null
) {
    val context = LocalContext.current
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MusicArtwork(
            url = track.artworkUrl,
            title = track.title,
            modifier = Modifier.size(48.dp),
            cornerRadius = 6
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = if (isCurrent) SpotifyGreen else Color.White,
                fontSize = 15.sp,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = track.artist,
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box {
            IconButton(onClick = { menuExpanded = true }) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "More",
                    tint = Color.White.copy(alpha = 0.7f)
                )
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
                        onAddToPlaylist(track)
                    }
                )
                DropdownMenuItem(
                    text = { Text("Play next", color = Color.White) },
                    leadingIcon = { Icon(Icons.Filled.SkipNext, null, tint = Color.White) },
                    onClick = {
                        menuExpanded = false
                        MusicPlayerController.playNext(context, track)
                    }
                )
                DropdownMenuItem(
                    text = { Text("Add to queue", color = Color.White) },
                    leadingIcon = { Icon(Icons.Filled.QueueMusic, null, tint = Color.White) },
                    onClick = {
                        menuExpanded = false
                        MusicPlayerController.addToQueue(track)
                    }
                )
                if (extraMenuAction != null) {
                    DropdownMenuItem(
                        text = { Text(extraMenuAction.first, color = Color(0xFFFF6B6B)) },
                        leadingIcon = { Icon(Icons.Filled.DeleteOutline, null, tint = Color(0xFFFF6B6B)) },
                        onClick = {
                            menuExpanded = false
                            extraMenuAction.second()
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text("Share", color = Color.White) },
                    leadingIcon = { Icon(Icons.Filled.Share, null, tint = Color.White) },
                    onClick = {
                        menuExpanded = false
                        shareMusicTrack(context, track)
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    track: MusicTrack,
    playlists: List<MusicPlaylistEntity>,
    allPlaylistTracks: List<MusicPlaylistTrackEntity>,
    onDismiss: () -> Unit,
    onCreateNew: () -> Unit
) {
    val context = LocalContext.current
    val dbTrackId = "${track.source.id}_${track.id}"

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1A1A22),
        contentColor = Color.White
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                text = "Add to playlist",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            ListItem(
                headlineContent = { Text("New playlist", color = Color.White, fontWeight = FontWeight.SemiBold) },
                leadingContent = {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(SpotifyGreen.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Filled.Add, null, tint = SpotifyGreen)
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    onDismiss()
                    onCreateNew()
                }
            )
            LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                items(playlists, key = { it.id }) { pl ->
                    val tracksInPl = allPlaylistTracks.filter { it.playlistId == pl.id }
                    val alreadyIn = tracksInPl.any { it.trackId == dbTrackId }
                    ListItem(
                        headlineContent = { Text(pl.name, color = Color.White) },
                        supportingContent = { Text("${tracksInPl.size} songs", color = Color.White.copy(alpha = 0.6f)) },
                        leadingContent = {
                            MusicArtwork(
                                url = tracksInPl.firstOrNull()?.artworkUrl ?: "",
                                title = pl.name,
                                modifier = Modifier.size(44.dp),
                                cornerRadius = 6
                            )
                        },
                        trailingContent = {
                            Checkbox(
                                checked = alreadyIn,
                                onCheckedChange = {
                                    MusicPlayerController.toggleTrackInPlaylist(context, pl.id, track, alreadyIn)
                                },
                                colors = CheckboxDefaults.colors(checkedColor = SpotifyGreen)
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable {
                            MusicPlayerController.toggleTrackInPlaylist(context, pl.id, track, alreadyIn)
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun CreatePlaylistDialog(
    initialTitle: String = "",
    confirmLabel: String = "Create",
    dialogTitle: String = "New Playlist",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E26),
        title = { Text(dialogTitle, color = Color.White, fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text("My Playlist", color = Color.White.copy(alpha = 0.4f)) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = SpotifyGreen,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.3f)
                )
            )
        },
        confirmButton = {
            Button(
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black)
            ) {
                Text(confirmLabel, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.White.copy(alpha = 0.7f))
            }
        }
    )
}
