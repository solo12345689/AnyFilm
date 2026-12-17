package com.example.ui.music

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.data.local.MusicPlaylistEntity
import com.example.data.local.MusicPlaylistTrackEntity
import com.example.data.model.MusicBrowseItem
import com.example.data.model.MusicPlaylist
import com.example.data.model.MusicSource
import com.example.data.model.MusicTrack
import com.example.data.preferences.PreferencesManager
import com.example.music.MusicPlayerController
import com.example.ui.viewmodel.MovieViewModel
import com.example.ui.viewmodel.MusicViewModel

@Composable
fun MusicRootShell(
    movieViewModel: MovieViewModel,
    onOpenSettings: () -> Unit,
    musicViewModel: MusicViewModel = viewModel()
) {
    val context = LocalContext.current
    var currentTab by remember { mutableIntStateOf(0) } // 0=Home, 1=Search, 2=Your Library
    var showFullPlayer by remember { mutableStateOf(false) }
    var trackForPlaylistSheet by remember { mutableStateOf<MusicTrack?>(null) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var pendingTrackAfterCreate by remember { mutableStateOf<MusicTrack?>(null) }
    var activeUserPlaylistId by remember { mutableStateOf<Long?>(null) }
    var showLikedSongs by remember { mutableStateOf(false) }
    var showRecentlyPlayed by remember { mutableStateOf(false) }
    var showProviderDialog by remember { mutableStateOf(false) }

    val currentTrack by MusicPlayerController.currentTrack.collectAsState()
    val isPlaying by MusicPlayerController.isPlaying.collectAsState()
    val isBuffering by MusicPlayerController.isBuffering.collectAsState()
    val positionMs by MusicPlayerController.positionMs.collectAsState()
    val durationMs by MusicPlayerController.durationMs.collectAsState()

    val userPlaylists by musicViewModel.userPlaylists.collectAsState()
    val allPlaylistTracks by musicViewModel.allPlaylistTracks.collectAsState()
    val likedTracks by musicViewModel.likedTracks.collectAsState()
    val recentHistory by musicViewModel.recentHistory.collectAsState()

    val isCurrentLiked = remember(currentTrack, likedTracks) {
        val t = currentTrack ?: return@remember false
        val dbId = "${t.source.id}_${t.id}"
        likedTracks.any { it.trackId == dbId }
    }

    BackHandler(enabled = showFullPlayer || musicViewModel.selectedPlaylist != null || musicViewModel.selectedMoodCategory != null || activeUserPlaylistId != null || showLikedSongs || showRecentlyPlayed) {
        when {
            showFullPlayer -> showFullPlayer = false
            musicViewModel.selectedPlaylist != null -> musicViewModel.closePlaylist()
            musicViewModel.selectedMoodCategory != null -> musicViewModel.closeMoodCategory()
            activeUserPlaylistId != null -> activeUserPlaylistId = null
            showLikedSongs -> showLikedSongs = false
            showRecentlyPlayed -> showRecentlyPlayed = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MusicSurfaceDark)
    ) {
        Scaffold(
            containerColor = MusicSurfaceDark,
            bottomBar = {
                Column(modifier = Modifier.background(Color(0xFF0E0E12))) {
                    currentTrack?.let { ct ->
                        val progress = if (durationMs > 0) positionMs.toFloat() / durationMs.toFloat() else 0f
                        MusicMiniPlayer(
                            track = ct,
                            isPlaying = isPlaying,
                            isBuffering = isBuffering,
                            isLiked = isCurrentLiked,
                            progress = progress,
                            onTogglePlay = { MusicPlayerController.togglePlayPause(context) },
                            onToggleLike = { MusicPlayerController.toggleLike(context, ct, isCurrentLiked) },
                            onClick = { showFullPlayer = true }
                        )
                    }
                    NavigationBar(
                        containerColor = Color(0xFF0E0E12),
                        tonalElevation = 0.dp
                    ) {
                        NavigationBarItem(
                            selected = currentTab == 0 && musicViewModel.selectedPlaylist == null && activeUserPlaylistId == null && !showLikedSongs && !showRecentlyPlayed,
                            onClick = {
                                currentTab = 0
                                musicViewModel.closePlaylist()
                                musicViewModel.closeMoodCategory()
                                activeUserPlaylistId = null
                                showLikedSongs = false
                                showRecentlyPlayed = false
                            },
                            icon = {
                                Icon(if (currentTab == 0) Icons.Filled.Home else Icons.Outlined.Home, contentDescription = "Home")
                            },
                            label = { Text("Home", fontSize = 11.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = Color.White,
                                unselectedIconColor = Color.White.copy(alpha = 0.55f),
                                unselectedTextColor = Color.White.copy(alpha = 0.55f),
                                indicatorColor = Color.Transparent
                            )
                        )
                        NavigationBarItem(
                            selected = currentTab == 1 && musicViewModel.selectedPlaylist == null && activeUserPlaylistId == null && !showLikedSongs && !showRecentlyPlayed,
                            onClick = {
                                currentTab = 1
                                musicViewModel.closePlaylist()
                                musicViewModel.closeMoodCategory()
                                activeUserPlaylistId = null
                                showLikedSongs = false
                                showRecentlyPlayed = false
                            },
                            icon = {
                                Icon(if (currentTab == 1) Icons.Filled.Search else Icons.Outlined.Search, contentDescription = "Search")
                            },
                            label = { Text("Search", fontSize = 11.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = Color.White,
                                unselectedIconColor = Color.White.copy(alpha = 0.55f),
                                unselectedTextColor = Color.White.copy(alpha = 0.55f),
                                indicatorColor = Color.Transparent
                            )
                        )
                        NavigationBarItem(
                            selected = currentTab == 2 || activeUserPlaylistId != null || showLikedSongs,
                            onClick = {
                                currentTab = 2
                                musicViewModel.closePlaylist()
                                musicViewModel.closeMoodCategory()
                                showRecentlyPlayed = false
                            },
                            icon = {
                                Icon(if (currentTab == 2) Icons.Filled.LibraryMusic else Icons.Outlined.LibraryMusic, contentDescription = "Your Library")
                            },
                            label = { Text("Your Library", fontSize = 11.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = Color.White,
                                unselectedIconColor = Color.White.copy(alpha = 0.55f),
                                unselectedTextColor = Color.White.copy(alpha = 0.55f),
                                indicatorColor = Color.Transparent
                            )
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                val remotePlaylist = musicViewModel.selectedPlaylist
                val activeUserPl = userPlaylists.firstOrNull { it.id == activeUserPlaylistId }

                when {
                    remotePlaylist != null -> {
                        MusicPlaylistDetailView(
                            playlist = remotePlaylist,
                            isLoading = musicViewModel.isPlaylistLoading,
                            currentTrackId = currentTrack?.id,
                            onBack = { musicViewModel.closePlaylist() },
                            onPlayAll = { shuffle ->
                                val list = remotePlaylist.tracks
                                if (list.isNotEmpty()) {
                                    if (shuffle && !MusicPlayerController.shuffleEnabled.value) {
                                        MusicPlayerController.toggleShuffle()
                                    }
                                    val first = if (shuffle) list.random() else list.first()
                                    MusicPlayerController.playTrack(context, first, list, remotePlaylist.title)
                                }
                            },
                            onTrackClick = { track ->
                                MusicPlayerController.playTrack(context, track, remotePlaylist.tracks, remotePlaylist.title)
                            },
                            onAddToPlaylist = { trackForPlaylistSheet = it }
                        )
                    }
                    musicViewModel.selectedMoodCategory != null -> {
                        val cat = musicViewModel.selectedMoodCategory!!
                        MusicCategoryDetailView(
                            title = cat.title,
                            accentColor = Color(cat.colorArgb.toInt()),
                            sections = musicViewModel.moodCategorySections,
                            isLoading = musicViewModel.isMoodCategoryLoading,
                            currentTrackId = currentTrack?.id,
                            onBack = { musicViewModel.closeMoodCategory() },
                            onPlayTrack = { track, list, label ->
                                MusicPlayerController.playTrack(context, track, list, label)
                            },
                            onOpenPlaylist = { musicViewModel.openPlaylist(it) }
                        )
                    }
                    showRecentlyPlayed -> {
                        val tracks = recentHistory.map {
                            MusicTrack(
                                id = it.trackId.removePrefix("${it.source}_"),
                                source = MusicSource.fromId(it.source),
                                title = it.title,
                                artist = it.artist,
                                album = it.album,
                                artworkUrl = it.artworkUrl,
                                durationSec = it.durationSec
                            )
                        }
                        MusicPlaylistDetailView(
                            playlist = MusicPlaylist(
                                id = "recently_played",
                                source = MusicSource.YTMUSIC,
                                title = "Recently Played",
                                subtitle = "${tracks.size} songs",
                                artworkUrl = tracks.firstOrNull()?.artworkUrl ?: "",
                                trackCount = tracks.size,
                                tracks = tracks
                            ),
                            isLoading = false,
                            currentTrackId = currentTrack?.id,
                            onBack = { showRecentlyPlayed = false },
                            onPlayAll = { shuffle ->
                                if (tracks.isNotEmpty()) {
                                    val first = if (shuffle) tracks.random() else tracks.first()
                                    MusicPlayerController.playTrack(context, first, tracks, "Recently Played")
                                }
                            },
                            onTrackClick = { track ->
                                MusicPlayerController.playTrack(context, track, tracks, "Recently Played")
                            },
                            onAddToPlaylist = { trackForPlaylistSheet = it },
                            removeFromPlaylist = { track ->
                                MusicPlayerController.removeFromHistory(context, track)
                            },
                            removeActionLabel = "Remove from Recently Played"
                        )
                    }
                    showLikedSongs -> {
                        val tracks = likedTracks.map {
                            MusicTrack(
                                id = it.trackId.removePrefix("${it.source}_"),
                                source = MusicSource.fromId(it.source),
                                title = it.title,
                                artist = it.artist,
                                album = it.album,
                                artworkUrl = it.artworkUrl,
                                durationSec = it.durationSec
                            )
                        }
                        MusicPlaylistDetailView(
                            playlist = MusicPlaylist(
                                id = "liked",
                                source = MusicSource.YTMUSIC,
                                title = "Liked Songs",
                                subtitle = "${tracks.size} songs",
                                artworkUrl = tracks.firstOrNull()?.artworkUrl ?: "",
                                trackCount = tracks.size,
                                tracks = tracks
                            ),
                            isLoading = false,
                            currentTrackId = currentTrack?.id,
                            onBack = { showLikedSongs = false },
                            onPlayAll = { shuffle ->
                                if (tracks.isNotEmpty()) {
                                    val first = if (shuffle) tracks.random() else tracks.first()
                                    MusicPlayerController.playTrack(context, first, tracks, "Liked Songs")
                                }
                            },
                            onTrackClick = { track ->
                                MusicPlayerController.playTrack(context, track, tracks, "Liked Songs")
                            },
                            onAddToPlaylist = { trackForPlaylistSheet = it }
                        )
                    }
                    activeUserPl != null -> {
                        val plTracks = allPlaylistTracks
                            .filter { it.playlistId == activeUserPl.id }
                            .map {
                                MusicTrack(
                                    id = it.trackId.removePrefix("${it.source}_"),
                                    source = MusicSource.fromId(it.source),
                                    title = it.title,
                                    artist = it.artist,
                                    album = it.album,
                                    artworkUrl = it.artworkUrl,
                                    durationSec = it.durationSec
                                )
                            }
                        var showRenameDialog by remember { mutableStateOf(false) }
                        if (showRenameDialog) {
                            CreatePlaylistDialog(
                                initialTitle = activeUserPl.name,
                                confirmLabel = "Save",
                                dialogTitle = "Rename Playlist",
                                onDismiss = { showRenameDialog = false },
                                onConfirm = { newName ->
                                    MusicPlayerController.renamePlaylist(context, activeUserPl.id, newName)
                                    showRenameDialog = false
                                }
                            )
                        }
                        MusicPlaylistDetailView(
                            playlist = MusicPlaylist(
                                id = activeUserPl.id.toString(),
                                source = MusicSource.YTMUSIC,
                                title = activeUserPl.name,
                                subtitle = "${plTracks.size} songs",
                                artworkUrl = plTracks.firstOrNull()?.artworkUrl ?: "",
                                trackCount = plTracks.size,
                                tracks = plTracks
                            ),
                            isLoading = false,
                            currentTrackId = currentTrack?.id,
                            onBack = { activeUserPlaylistId = null },
                            onPlayAll = { shuffle ->
                                if (plTracks.isNotEmpty()) {
                                    val first = if (shuffle) plTracks.random() else plTracks.first()
                                    MusicPlayerController.playTrack(context, first, plTracks, activeUserPl.name)
                                }
                            },
                            onTrackClick = { track ->
                                MusicPlayerController.playTrack(context, track, plTracks, activeUserPl.name)
                            },
                            onAddToPlaylist = { trackForPlaylistSheet = it },
                            onRenamePlaylist = { showRenameDialog = true },
                            onDeletePlaylist = {
                                MusicPlayerController.deletePlaylist(context, activeUserPl.id)
                                activeUserPlaylistId = null
                            },
                            removeFromPlaylist = { track ->
                                MusicPlayerController.toggleTrackInPlaylist(context, activeUserPl.id, track, alreadyIn = true)
                            }
                        )
                    }
                    currentTab == 0 -> {
                        MusicHomeTab(
                            viewModel = musicViewModel,
                            currentTrackId = currentTrack?.id,
                            recentHistory = recentHistory,
                            onPlayTrack = { track, list, label ->
                                MusicPlayerController.playTrack(context, track, list, label)
                            },
                            onOpenPlaylist = { musicViewModel.openPlaylist(it) },
                            onAddToPlaylist = { trackForPlaylistSheet = it },
                            onOpenRecentlyPlayed = { showRecentlyPlayed = true }
                        )
                    }
                    currentTab == 1 -> {
                        MusicSearchTab(
                            viewModel = musicViewModel,
                            currentTrackId = currentTrack?.id,
                            onPlayTrack = { track, list ->
                                MusicPlayerController.playTrack(context, track, list, "Search")
                            },
                            onOpenPlaylist = { musicViewModel.openPlaylist(it) },
                            onAddToPlaylist = { trackForPlaylistSheet = it }
                        )
                    }
                    else -> {
                        MusicLibraryTab(
                            playlists = userPlaylists,
                            allPlaylistTracks = allPlaylistTracks,
                            likedCount = likedTracks.size,
                            onCreatePlaylist = {
                                pendingTrackAfterCreate = null
                                showCreatePlaylistDialog = true
                            },
                            onOpenLikedSongs = { showLikedSongs = true },
                            onOpenUserPlaylist = { activeUserPlaylistId = it.id },
                            onOpenSettings = { showProviderDialog = true }
                        )
                    }
                }
            }
        }

        if (showFullPlayer && currentTrack != null) {
            MusicFullPlayerScreen(
                isLiked = isCurrentLiked,
                onCollapse = { showFullPlayer = false },
                onAddToPlaylist = { trackForPlaylistSheet = it }
            )
        }

        trackForPlaylistSheet?.let { tr ->
            AddToPlaylistSheet(
                track = tr,
                playlists = userPlaylists,
                allPlaylistTracks = allPlaylistTracks,
                onDismiss = { trackForPlaylistSheet = null },
                onCreateNew = {
                    pendingTrackAfterCreate = tr
                    showCreatePlaylistDialog = true
                }
            )
        }

        if (showCreatePlaylistDialog) {
            CreatePlaylistDialog(
                onDismiss = { showCreatePlaylistDialog = false },
                onConfirm = { name ->
                    MusicPlayerController.createPlaylist(context, name, pendingTrackAfterCreate)
                    pendingTrackAfterCreate = null
                    showCreatePlaylistDialog = false
                }
            )
        }

        if (showProviderDialog) {
            AlertDialog(
                onDismissRequest = { showProviderDialog = false },
                containerColor = Color(0xFF1A1A22),
                title = { Text("Select Provider", color = Color.White, fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val providers = listOf(
                            Triple(PreferencesManager.PROVIDER_MOVIEBOX, "MovieBox", R.drawable.ic_provider_moviebox),
                            Triple(PreferencesManager.PROVIDER_ANIFAM, "AniFam", R.drawable.ic_provider_anifam),
                            Triple(PreferencesManager.PROVIDER_CASTLE, "Castle", R.drawable.ic_provider_castle),
                            Triple(PreferencesManager.PROVIDER_MUSIC, "Music", R.drawable.ic_provider_music)
                        )
                        providers.forEach { prov ->
                            val isSelected = movieViewModel.activeProvider == prov.first
                            val isMovieBox = prov.first == PreferencesManager.PROVIDER_MOVIEBOX
                            val isUnlocked = isMovieBox || movieViewModel.refreshPremiumUnlockStatus()
                            val onSelect = {
                                if (isUnlocked) {
                                    movieViewModel.switchProvider(prov.first)
                                    showProviderDialog = false
                                } else {
                                    movieViewModel.pendingProviderSwitch = prov.first
                                    movieViewModel.showSupportDialog = true
                                    showProviderDialog = false
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isSelected) SpotifyGreen.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.05f))
                                    .clickable { onSelect() }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Image(
                                        painter = painterResource(id = prov.third),
                                        contentDescription = prov.second,
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(prov.second, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                        if (!isMovieBox && movieViewModel.remoteAdsEnabled) {
                                            Text(
                                                text = if (isUnlocked) "Unlocked (${movieViewModel.getRemainingUnlockTimeFormatted()})" else "12h Pass (Free)",
                                                fontSize = 11.sp,
                                                color = if (isUnlocked) SpotifyGreen else Color.White.copy(alpha = 0.6f)
                                            )
                                        }
                                    }
                                }
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { onSelect() },
                                    colors = RadioButtonDefaults.colors(selectedColor = SpotifyGreen)
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showProviderDialog = false }) {
                        Text("Close", color = Color.White.copy(alpha = 0.75f))
                    }
                }
            )
        }
    }
}

@Composable
private fun MusicHomeTab(
    viewModel: MusicViewModel,
    currentTrackId: String?,
    recentHistory: List<com.example.data.local.MusicHistoryEntity>,
    onPlayTrack: (MusicTrack, List<MusicTrack>, String) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    onAddToPlaylist: (MusicTrack) -> Unit,
    onOpenRecentlyPlayed: () -> Unit
) {
    val platforms = listOf(
        Triple(MusicSource.YTMUSIC, "Music", R.drawable.ic_provider_music),
        Triple(MusicSource.JIOSAAVN, "JioSaavn", R.drawable.ic_music_jiosaavn),
        Triple(MusicSource.GAANA, "Gaana", R.drawable.ic_music_gaana),
        Triple(MusicSource.KARAMOE, "Karaoke Mugen", R.drawable.ic_music_karamoe)
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_provider_music),
                        contentDescription = "Music",
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Music",
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Music OTT Platforms row
        item {
            Text(
                text = "Music Platforms",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(platforms) { (src, label, iconRes) ->
                    val selected = viewModel.activeSource == src
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .background(if (selected) SpotifyGreen.copy(alpha = 0.22f) else MusicCardDark)
                            .border(
                                width = 1.dp,
                                color = if (selected) SpotifyGreen else Color.White.copy(alpha = 0.08f),
                                shape = RoundedCornerShape(24.dp)
                            )
                            .clickable { viewModel.selectSource(src) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Image(
                            painter = painterResource(id = iconRes),
                            contentDescription = label,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape),
                            contentScale = ContentScale.Crop
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = label,
                            color = if (selected) SpotifyGreen else Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        // Recently Played
        if (recentHistory.isNotEmpty() && viewModel.activeSource == MusicSource.YTMUSIC) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recently Played",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "All",
                        color = SpotifyGreen,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenRecentlyPlayed)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                val historyTracks = recentHistory.take(12).map {
                    MusicTrack(
                        id = it.trackId.removePrefix("${it.source}_"),
                        source = MusicSource.fromId(it.source),
                        title = it.title,
                        artist = it.artist,
                        album = it.album,
                        artworkUrl = it.artworkUrl,
                        durationSec = it.durationSec
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(historyTracks) { tr ->
                        Column(
                            modifier = Modifier
                                .width(124.dp)
                                .clickable { onPlayTrack(tr, historyTracks, "Recently Played") }
                        ) {
                            MusicArtwork(
                                url = tr.artworkUrl,
                                title = tr.title,
                                modifier = Modifier.size(124.dp),
                                cornerRadius = 8
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = tr.title,
                                color = if (tr.id == currentTrackId) SpotifyGreen else Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = tr.artist,
                                color = Color.White.copy(alpha = 0.6f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }

        if (viewModel.isHomeLoading) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = SpotifyGreen)
                }
            }
        } else if (viewModel.homeSections.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Could not load ${viewModel.activeSource.displayName} catalog.", color = Color.White.copy(alpha = 0.7f))
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { viewModel.loadHome(forceRefresh = true) },
                        colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black)
                    ) {
                        Text("Retry", fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            items(viewModel.homeSections) { section ->
                Text(
                    text = section.title,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
                val sectionTracks = section.items.filterIsInstance<MusicBrowseItem.TrackItem>().map { it.track }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(section.items) { item ->
                        when (item) {
                            is MusicBrowseItem.PlaylistItem -> {
                                val pl = item.playlist
                                Column(
                                    modifier = Modifier
                                        .width(148.dp)
                                        .clickable { onOpenPlaylist(pl) }
                                ) {
                                    MusicArtwork(
                                        url = pl.artworkUrl,
                                        title = pl.title,
                                        modifier = Modifier.size(148.dp),
                                        cornerRadius = 8
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = pl.title,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (pl.subtitle.isNotBlank()) {
                                        Text(
                                            text = pl.subtitle,
                                            color = Color.White.copy(alpha = 0.6f),
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            is MusicBrowseItem.TrackItem -> {
                                val tr = item.track
                                Column(
                                    modifier = Modifier
                                        .width(148.dp)
                                        .clickable {
                                            val q = if (sectionTracks.isNotEmpty()) sectionTracks else listOf(tr)
                                            onPlayTrack(tr, q, section.title)
                                        }
                                ) {
                                    MusicArtwork(
                                        url = tr.artworkUrl,
                                        title = tr.title,
                                        modifier = Modifier.size(148.dp),
                                        cornerRadius = 8
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = tr.title,
                                        color = if (tr.id == currentTrackId) SpotifyGreen else Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = tr.artist,
                                        color = Color.White.copy(alpha = 0.6f),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun MusicSearchTab(
    viewModel: MusicViewModel,
    currentTrackId: String?,
    onPlayTrack: (MusicTrack, List<MusicTrack>) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    onAddToPlaylist: (MusicTrack) -> Unit
) {
    val focusManager = LocalFocusManager.current
    var input by remember { mutableStateOf(viewModel.searchQuery) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        Text(
            text = "Search",
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .height(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
                tint = Color.Black,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (input.isEmpty()) {
                    Text(
                        text = "What do you want to listen to?",
                        color = Color(0xFF555555),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = Color.Black,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        focusManager.clearFocus()
                        viewModel.performSearch(input)
                    }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (input.isNotBlank()) {
                IconButton(
                    onClick = {
                        input = ""
                        viewModel.performSearch("")
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Clear",
                        tint = Color.Black,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (viewModel.isSearching) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = SpotifyGreen)
            }
        } else if (input.isBlank() && viewModel.searchTracks.isEmpty() && viewModel.searchPlaylists.isEmpty() && viewModel.searchGroupedTracks.isEmpty()) {
            val groups = viewModel.moodCategoryGroups
            if (groups.isEmpty()) {
                LaunchedEffect(Unit) { viewModel.loadMoodCategories() }
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = SpotifyGreen)
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    groups.forEach { (groupTitle, cats) ->
                        item {
                            Text(
                                text = groupTitle,
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                            )
                        }
                        items(cats.chunked(2)) { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                pair.forEach { cat ->
                                    val rawColor = Color(cat.colorArgb.toInt())
                                    val bgColor = if (rawColor.alpha == 0f) Color(0xFF455A64) else rawColor
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(92.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(bgColor)
                                            .clickable {
                                                focusManager.clearFocus()
                                                viewModel.openMoodCategory(cat)
                                            }
                                    ) {
                                        Text(
                                            text = cat.title,
                                            color = Color.White,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .padding(12.dp)
                                                .fillMaxWidth(0.75f)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(62.dp)
                                                .align(Alignment.BottomEnd)
                                                .offset(x = 12.dp, y = 14.dp)
                                                .rotate(22f)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(Color.Black.copy(alpha = 0.25f))
                                        )
                                    }
                                }
                                if (pair.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                if (viewModel.searchPlaylists.isNotEmpty()) {
                    item {
                        Text(
                            text = "Playlists & Albums",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(viewModel.searchPlaylists) { pl ->
                                Column(
                                    modifier = Modifier
                                        .width(132.dp)
                                        .clickable { onOpenPlaylist(pl) }
                                ) {
                                    MusicArtwork(pl.artworkUrl, pl.title, Modifier.size(132.dp), 8)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(pl.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }

                if (viewModel.searchGroupedTracks.isNotEmpty()) {
                    viewModel.searchGroupedTracks.forEach { (src, tracks) ->
                        item {
                            val iconRes = when (src) {
                                MusicSource.YTMUSIC -> R.drawable.ic_provider_music
                                MusicSource.JIOSAAVN -> R.drawable.ic_music_jiosaavn
                                MusicSource.GAANA -> R.drawable.ic_music_gaana
                                MusicSource.KARAMOE -> R.drawable.ic_music_karamoe
                            }
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Image(
                                    painter = painterResource(id = iconRes),
                                    contentDescription = src.displayName,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape),
                                    contentScale = ContentScale.Crop
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = src.displayName,
                                    color = Color.White,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(tracks, key = { "${it.source.id}_${it.id}" }) { tr ->
                                    Column(
                                        modifier = Modifier
                                            .width(136.dp)
                                            .clickable { onPlayTrack(tr, tracks) }
                                    ) {
                                        MusicArtwork(tr.artworkUrl, tr.title, Modifier.size(136.dp), 8)
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = tr.title,
                                            color = if (tr.id == currentTrackId) SpotifyGreen else Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = tr.artist,
                                            color = Color.White.copy(alpha = 0.6f),
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (viewModel.searchTracks.isNotEmpty()) {
                    item {
                        Text(
                            text = "Songs",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                    }
                    items(viewModel.searchTracks, key = { "${it.source.id}_${it.id}" }) { tr ->
                        MusicTrackRow(
                            track = tr,
                            isCurrent = tr.id == currentTrackId,
                            onClick = { onPlayTrack(tr, viewModel.searchTracks) },
                            onAddToPlaylist = onAddToPlaylist
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MusicLibraryTab(
    playlists: List<MusicPlaylistEntity>,
    allPlaylistTracks: List<MusicPlaylistTrackEntity>,
    likedCount: Int,
    onCreatePlaylist: () -> Unit,
    onOpenLikedSongs: () -> Unit,
    onOpenUserPlaylist: (MusicPlaylistEntity) -> Unit,
    onOpenSettings: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Your Library", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Row {
                    IconButton(onClick = onCreatePlaylist) {
                        Icon(Icons.Filled.Add, contentDescription = "Create Playlist", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = Color.White)
                    }
                }
            }
        }

        // Liked Songs pinned row
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenLikedSongs)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFFC4EFD9)))),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Favorite, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column {
                    Text("Liked Songs", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("Playlist • $likedCount songs", color = Color.White.copy(alpha = 0.65f), fontSize = 13.sp)
                }
            }
        }

        // User-created playlists
        items(playlists, key = { it.id }) { pl ->
            val tracks = allPlaylistTracks.filter { it.playlistId == pl.id }
            val ctx = LocalContext.current
            var menuExpanded by remember { mutableStateOf(false) }
            var showRename by remember { mutableStateOf(false) }

            if (showRename) {
                CreatePlaylistDialog(
                    initialTitle = pl.name,
                    confirmLabel = "Save",
                    dialogTitle = "Rename Playlist",
                    onDismiss = { showRename = false },
                    onConfirm = { newName ->
                        MusicPlayerController.renamePlaylist(ctx, pl.id, newName)
                        showRename = false
                    }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenUserPlaylist(pl) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MusicArtwork(
                    url = tracks.firstOrNull()?.artworkUrl ?: "",
                    title = pl.name,
                    modifier = Modifier.size(56.dp),
                    cornerRadius = 8
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(pl.name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Playlist • ${tracks.size} songs", color = Color.White.copy(alpha = 0.65f), fontSize = 13.sp)
                }
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Playlist options", tint = Color.White.copy(alpha = 0.7f))
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = MusicCardDark
                    ) {
                        DropdownMenuItem(
                            text = { Text("Rename", color = Color.White) },
                            leadingIcon = { Icon(Icons.Filled.Edit, null, tint = Color.White) },
                            onClick = {
                                menuExpanded = false
                                showRename = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = Color(0xFFFF6B6B)) },
                            leadingIcon = { Icon(Icons.Filled.DeleteOutline, null, tint = Color(0xFFFF6B6B)) },
                            onClick = {
                                menuExpanded = false
                                MusicPlayerController.deletePlaylist(ctx, pl.id)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MusicPlaylistDetailView(
    playlist: MusicPlaylist,
    isLoading: Boolean,
    currentTrackId: String?,
    onBack: () -> Unit,
    onPlayAll: (shuffle: Boolean) -> Unit,
    onTrackClick: (MusicTrack) -> Unit,
    onAddToPlaylist: (MusicTrack) -> Unit,
    onRenamePlaylist: (() -> Unit)? = null,
    onDeletePlaylist: (() -> Unit)? = null,
    removeFromPlaylist: ((MusicTrack) -> Unit)? = null,
    removeActionLabel: String = "Remove from playlist"
) {
    var menuExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF284735), MusicSurfaceDark, MusicSurfaceDark)
                )
            )
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                if (onRenamePlaylist != null || onDeletePlaylist != null) {
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Playlist options", tint = Color.White)
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            containerColor = MusicCardDark
                        ) {
                            onRenamePlaylist?.let { rename ->
                                DropdownMenuItem(
                                    text = { Text("Rename playlist", color = Color.White) },
                                    onClick = {
                                        menuExpanded = false
                                        rename()
                                    }
                                )
                            }
                            onDeletePlaylist?.let { del ->
                                DropdownMenuItem(
                                    text = { Text("Delete playlist", color = Color(0xFFFF6B6B)) },
                                    onClick = {
                                        menuExpanded = false
                                        del()
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                MusicArtwork(
                    url = playlist.artworkUrl,
                    title = playlist.title,
                    modifier = Modifier.size(200.dp),
                    cornerRadius = 10
                )
                Spacer(modifier = Modifier.height(16.dp))
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = playlist.title,
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (playlist.tracks.isNotEmpty()) "${playlist.tracks.size} songs" else playlist.subtitle,
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 13.sp
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { playlist.tracks.firstOrNull()?.let(onAddToPlaylist) }) {
                            Icon(Icons.Filled.PlaylistAdd, contentDescription = "Add", tint = Color.White)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { onPlayAll(true) }) {
                            Icon(Icons.Filled.Shuffle, contentDescription = "Shuffle Play", tint = SpotifyGreen, modifier = Modifier.size(26.dp))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(SpotifyGreen)
                                .clickable { onPlayAll(false) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = Color.Black, modifier = Modifier.size(32.dp))
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (isLoading) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = SpotifyGreen)
                }
            }
        } else {
            items(playlist.tracks, key = { "${it.source.id}_${it.id}" }) { tr ->
                MusicTrackRow(
                    track = tr,
                    isCurrent = tr.id == currentTrackId,
                    onClick = { onTrackClick(tr) },
                    onAddToPlaylist = onAddToPlaylist,
                    extraMenuAction = removeFromPlaylist?.let { fn -> removeActionLabel to { fn(tr) } }
                )
            }
        }
    }
}

@Composable
private fun MusicCategoryDetailView(
    title: String,
    accentColor: Color,
    sections: List<com.example.data.model.MusicHomeSection>,
    isLoading: Boolean,
    currentTrackId: String?,
    onBack: () -> Unit,
    onPlayTrack: (MusicTrack, List<MusicTrack>, String) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(accentColor.copy(alpha = 0.55f), MusicSurfaceDark, MusicSurfaceDark)
                )
            )
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (isLoading) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = SpotifyGreen)
                }
            }
        } else if (sections.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("No playlists found for $title.", color = Color.White.copy(alpha = 0.7f))
                }
            }
        } else {
            items(sections) { section ->
                Text(
                    text = section.title,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
                val sectionTracks = section.items.filterIsInstance<MusicBrowseItem.TrackItem>().map { it.track }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(section.items) { item ->
                        when (item) {
                            is MusicBrowseItem.PlaylistItem -> {
                                val pl = item.playlist
                                Column(
                                    modifier = Modifier
                                        .width(148.dp)
                                        .clickable { onOpenPlaylist(pl) }
                                ) {
                                    MusicArtwork(pl.artworkUrl, pl.title, Modifier.size(148.dp), 8)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(pl.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (pl.subtitle.isNotBlank()) {
                                        Text(pl.subtitle, color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            is MusicBrowseItem.TrackItem -> {
                                val tr = item.track
                                Column(
                                    modifier = Modifier
                                        .width(148.dp)
                                        .clickable {
                                            val q = if (sectionTracks.isNotEmpty()) sectionTracks else listOf(tr)
                                            onPlayTrack(tr, q, section.title)
                                        }
                                ) {
                                    MusicArtwork(tr.artworkUrl, tr.title, Modifier.size(148.dp), 8)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = tr.title,
                                        color = if (tr.id == currentTrackId) SpotifyGreen else Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(tr.artist, color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}
