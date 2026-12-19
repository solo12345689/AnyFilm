package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.data.model.CategorySection
import com.example.data.model.CollectionDetail
import com.example.data.model.MovieSubject
import com.example.data.model.StaffProfile
import com.example.ui.theme.*
import com.example.ui.viewmodel.MovieViewModel

@Composable
fun MovieBoxSectionRow(
    section: CategorySection,
    index: Int,
    onSeeAll: () -> Unit,
    onItemClick: (MovieSubject) -> Unit
) {
    val context = LocalContext.current
    val shape = section.cardShape.uppercase()
    val showHeader = (index > 0 || shape == "CHIP" || shape == "STAR" || shape == "SQUARE" || shape == "WIDE" || shape == "TALL_CARD") && section.title.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (index == 0) 6.dp else 18.dp)
    ) {
        if (showHeader) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = section.title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (shape == "PORTRAIT" || shape == "RANKED") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onSeeAll)
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "All",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextSecondary
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Icon(
                            imageVector = Icons.Filled.ChevronRight,
                            contentDescription = "All",
                            tint = TextSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }

        val uniqueItems = section.items.distinctBy { it.id }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(if (shape == "CHIP") 10.dp else 12.dp)
        ) {
            when (shape) {
                "CHIP" -> {
                    items(uniqueItems, key = { it.id }) { item ->
                        val isAllChip = item.name.equals("All", ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .width(if (isAllChip) 58.dp else 116.dp)
                                .height(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ObsidianCard)
                                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                                .clickable { onItemClick(item) },
                            contentAlignment = if (isAllChip) Alignment.Center else Alignment.CenterStart
                        ) {
                            if (item.poster.isNotBlank()) {
                                OptimizedSectionImage(
                                    url = item.poster,
                                    blurHash = item.blurHash,
                                    averageHue = item.averageHue,
                                    contentDescription = item.name,
                                    targetWidth = 360,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.55f))
                                )
                            }
                            Text(
                                text = item.name,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }
                }

                "WIDE" -> {
                    items(uniqueItems, key = { it.id }) { item ->
                        val imgUrl = item.backdrop?.takeIf { it.isNotBlank() } ?: item.poster
                        Box(
                            modifier = Modifier
                                .width(220.dp)
                                .height(114.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ObsidianCard)
                                .clickable { onItemClick(item) }
                        ) {
                            if (imgUrl.isNotBlank()) {
                                OptimizedSectionImage(
                                    url = imgUrl,
                                    blurHash = item.blurHash,
                                    averageHue = item.averageHue,
                                    contentDescription = item.name,
                                    targetWidth = 540,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                                        )
                                    )
                            )
                            if (item.name.isNotBlank()) {
                                Text(
                                    text = item.name,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }

                "SQUARE" -> {
                    items(uniqueItems, key = { it.id }) { item ->
                        Box(
                            modifier = Modifier
                                .size(132.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ObsidianCard)
                                .clickable { onItemClick(item) }
                        ) {
                            if (item.poster.isNotBlank()) {
                                OptimizedSectionImage(
                                    url = item.poster,
                                    blurHash = item.blurHash,
                                    averageHue = item.averageHue,
                                    contentDescription = item.name,
                                    targetWidth = 360,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            if (item.name.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .align(Alignment.BottomCenter)
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))
                                            )
                                        )
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = item.name,
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                "STAR" -> {
                    items(uniqueItems, key = { it.id }) { item ->
                        Box(
                            modifier = Modifier
                                .size(104.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ObsidianCard)
                                .clickable { onItemClick(item) }
                        ) {
                            if (item.poster.isNotBlank()) {
                                OptimizedSectionImage(
                                    url = item.poster,
                                    blurHash = item.blurHash,
                                    averageHue = item.averageHue,
                                    contentDescription = item.name,
                                    targetWidth = 360,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.BottomCenter)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                                        )
                                    )
                                    .padding(horizontal = 6.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = item.name.uppercase(),
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 2,
                                    lineHeight = 13.sp,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                "TALL_CARD" -> {
                    items(uniqueItems, key = { it.id }) { item ->
                        Box(
                            modifier = Modifier
                                .width(106.dp)
                                .height(138.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ObsidianCard)
                                .clickable { onItemClick(item) }
                        ) {
                            if (item.poster.isNotBlank()) {
                                OptimizedSectionImage(
                                    url = item.poster,
                                    blurHash = item.blurHash,
                                    averageHue = item.averageHue,
                                    contentDescription = item.name,
                                    targetWidth = 360,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }

                "RANKED" -> {
                    itemsIndexed(uniqueItems, key = { _, it -> it.id }) { rankIdx, movie ->
                        Box(modifier = Modifier.width(115.dp)) {
                            MovieGridItem(movie) { onItemClick(movie) }
                            Text(
                                text = "${rankIdx + 1}",
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 36.sp,
                                fontWeight = FontWeight.Black,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 6.dp, bottom = 28.dp)
                            )
                        }
                    }
                }

                else -> {
                    items(uniqueItems, key = { it.id }) { movie ->
                        MovieGridItem(movie) { onItemClick(movie) }
                    }
                }
            }
        }
    }
}

@Composable
private fun OptimizedSectionImage(
    url: String,
    blurHash: String?,
    averageHue: String?,
    contentDescription: String,
    targetWidth: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val optimalUrl = remember(url, targetWidth) {
        com.example.util.ImageOptimizer.getOptimalUrl(url, targetWidth)
    }
    val hueColor = remember(averageHue) {
        com.example.util.ImageOptimizer.parseAverageHue(averageHue, ObsidianCard)
    }
    val placeholderPainter = remember(blurHash, hueColor) {
        com.example.util.ImageOptimizer.getBlurHashPainter(blurHash, 20, 20) ?: ColorPainter(hueColor)
    }
    AsyncImage(
        model = ImageRequest.Builder(context)
            .data(optimalUrl)
            .memoryCacheKey(optimalUrl)
            .diskCacheKey(optimalUrl)
            .crossfade(120)
            .build(),
        placeholder = placeholderPainter,
        error = placeholderPainter,
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier
    )
}

@Composable
fun MovieBoxFilterSheet(
    initialChannelId: Int,
    initialGenre: String,
    initialCountry: String,
    viewModel: MovieViewModel,
    onSelectSubject: (MovieSubject) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedChannel by remember { mutableIntStateOf(initialChannelId) }
    var selectedGenre by remember { mutableStateOf(initialGenre.ifBlank { "All" }) }
    var selectedCountry by remember { mutableStateOf(initialCountry.ifBlank { "All" }) }
    var selectedYear by remember { mutableStateOf("All") }
    var results by remember { mutableStateOf<List<MovieSubject>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isLoadingMore by remember { mutableStateOf(false) }
    var currentPage by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(true) }
    var activeDropdown by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    val genres = remember {
        listOf("All", "Action", "Adventure", "Animation", "Comedy", "Crime", "Drama", "Fantasy", "Horror", "Mystery", "Romance", "Sci-Fi", "Thriller")
    }
    val countries = remember {
        listOf("All", "United States", "United Kingdom", "France", "Japan", "China", "Korea", "India", "Other")
    }
    val years = remember {
        listOf("All", "2026", "2025", "2024", "2023", "2022", "2021", "2020", "2010s", "2000s", "1990s", "1980s")
    }

    LaunchedEffect(selectedChannel, selectedGenre, selectedCountry, selectedYear) {
        isLoading = true
        isLoadingMore = false
        currentPage = 1
        hasMore = true
        val page1 = viewModel.loadFilterItems(
            channelId = selectedChannel,
            genre = selectedGenre,
            country = selectedCountry,
            year = selectedYear,
            page = 1
        )
        results = page1.distinctBy { it.id }
        hasMore = page1.isNotEmpty()
        isLoading = false
        if (results.isNotEmpty()) listState.scrollToItem(0)
    }

    LaunchedEffect(listState, results.size, hasMore, isLoading, isLoadingMore) {
        snapshotFlow {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 2
        }.collect { atBottom ->
            if (atBottom && hasMore && !isLoading && !isLoadingMore) {
                isLoadingMore = true
                val nextPage = currentPage + 1
                val more = viewModel.loadFilterItems(
                    channelId = selectedChannel,
                    genre = selectedGenre,
                    country = selectedCountry,
                    year = selectedYear,
                    page = nextPage
                )
                if (more.isNotEmpty()) {
                    results = (results + more).distinctBy { it.id }
                    currentPage = nextPage
                    hasMore = more.isNotEmpty()
                } else {
                    hasMore = false
                }
                isLoadingMore = false
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianDark)
                .statusBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Text(
                    text = "Filter",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                listOf(1 to "Movie", 1006 to "Anime", 2 to "TV").forEach { (chId, label) ->
                    val isSel = selectedChannel == chId
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.clickable {
                            selectedChannel = chId
                            if (chId == 1006) selectedGenre = "All"
                        }
                    ) {
                        Text(
                            text = label,
                            color = if (isSel) Color.White else TextSecondary,
                            fontSize = 16.sp,
                            fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .width(32.dp)
                                .height(3.dp)
                                .background(if (isSel) Color(0xFF10B981) else Color.Transparent, RoundedCornerShape(2.dp))
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (selectedChannel != 1006) {
                    FilterDropdownChip(
                        label = if (selectedGenre == "All") "Genre" else selectedGenre,
                        active = selectedGenre != "All",
                        onClick = { activeDropdown = "genre" }
                    )
                }
                FilterDropdownChip(
                    label = if (selectedCountry == "All") "Country" else selectedCountry,
                    active = selectedCountry != "All",
                    onClick = { activeDropdown = "country" }
                )
                FilterDropdownChip(
                    label = if (selectedYear == "All") "Year" else selectedYear,
                    active = selectedYear != "All",
                    onClick = { activeDropdown = "year" }
                )
            }

            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CinematicRed)
                }
            } else if (results.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No results found", color = TextSecondary, fontSize = 14.sp)
                }
            } else {
                val chunked = results.chunked(3)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(chunked) { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowItems.forEach { movie ->
                                Box(modifier = Modifier.weight(1f)) {
                                    MovieGridItem(movie, modifier = Modifier.fillMaxWidth()) {
                                        onSelectSubject(movie)
                                    }
                                }
                            }
                            repeat(3 - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    if (isLoadingMore) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = CinematicRed, modifier = Modifier.size(28.dp))
                            }
                        }
                    }
                }
            }
        }

        if (activeDropdown != null) {
            val (title, opts, current) = when (activeDropdown) {
                "genre" -> Triple("Genre", genres, selectedGenre)
                "country" -> Triple("Country", countries, selectedCountry)
                else -> Triple("Year", years, selectedYear)
            }
            AlertDialog(
                onDismissRequest = { activeDropdown = null },
                containerColor = ObsidianCard,
                title = { Text(title, color = Color.White, fontWeight = FontWeight.Bold) },
                text = {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(opts) { opt ->
                            val isSel = opt == current
                            Text(
                                text = opt,
                                color = if (isSel) Color(0xFF10B981) else Color.White,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 15.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        when (activeDropdown) {
                                            "genre" -> selectedGenre = opt
                                            "country" -> selectedCountry = opt
                                            "year" -> selectedYear = opt
                                        }
                                        activeDropdown = null
                                    }
                                    .padding(vertical = 10.dp)
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activeDropdown = null }) {
                        Text("Close", color = TextSecondary)
                    }
                }
            )
        }
    }
}

@Composable
private fun FilterDropdownChip(label: String, active: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(ObsidianCard)
            .border(1.dp, if (active) Color(0xFF10B981) else Color.White.copy(alpha = 0.2f), RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(modifier = Modifier.width(2.dp))
        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
    }
}

@Composable
fun MovieBoxCollectionSheet(
    id: String,
    kind: String,
    title: String,
    fallbackBanner: String,
    viewModel: MovieViewModel,
    onSelectSubject: (MovieSubject) -> Unit,
    onDismiss: () -> Unit
) {
    var detail by remember { mutableStateOf<CollectionDetail?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    val context = LocalContext.current

    LaunchedEffect(id, kind) {
        isLoading = true
        detail = viewModel.loadCollectionDetail(id, kind, title, fallbackBanner)
        isLoading = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianDark)
                .statusBarsPadding()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .background(ObsidianCard)
            ) {
                val banner = detail?.bannerUrl?.takeIf { it.isNotBlank() } ?: fallbackBanner
                if (banner.isNotBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(context).data(banner).crossfade(100).build(),
                        contentDescription = title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(0.35f), ObsidianDark)))
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Text(
                    text = detail?.title ?: title,
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.align(Alignment.BottomStart).padding(16.dp)
                )
            }

            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CinematicRed)
                }
            } else {
                val itemsList = detail?.items ?: emptyList()
                if (itemsList.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No items in this collection", color = TextSecondary, fontSize = 14.sp)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        itemsIndexed(itemsList, key = { _, it -> it.id }) { idx, movie ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(ObsidianCard)
                                    .clickable { onSelectSubject(movie) }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(92.dp)
                                        .height(126.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                ) {
                                    AsyncImage(
                                        model = ImageRequest.Builder(context).data(movie.poster).crossfade(100).build(),
                                        contentDescription = movie.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .background(if (idx < 3) CinematicRed else Color.Black.copy(0.7f), RoundedCornerShape(bottomEnd = 8.dp))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = if (idx < 3) "TOP 0${idx + 1}" else "${idx + 1}".padStart(2, '0'),
                                            color = Color.White,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = movie.name,
                                            color = Color.White,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (!movie.rating.isNullOrBlank()) {
                                            Icon(Icons.Filled.Star, contentDescription = null, tint = Color(0xFFFBBF24), modifier = Modifier.size(14.dp))
                                            Spacer(modifier = Modifier.width(2.dp))
                                            Text(movie.rating, color = Color(0xFFFBBF24), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    if (movie.description.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = movie.description,
                                            color = TextSecondary,
                                            fontSize = 12.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xFF10B981))
                                            .padding(horizontal = 14.dp, vertical = 6.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Play", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
fun MovieBoxStaffSheet(
    staffId: String,
    fallbackName: String,
    fallbackAvatar: String,
    viewModel: MovieViewModel,
    onSelectSubject: (MovieSubject) -> Unit,
    onDismiss: () -> Unit
) {
    var profile by remember { mutableStateOf<StaffProfile?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    val context = LocalContext.current

    LaunchedEffect(staffId) {
        isLoading = true
        profile = viewModel.loadStaffProfile(staffId, fallbackName, fallbackAvatar)
        isLoading = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianDark)
                .statusBarsPadding()
        ) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .background(ObsidianCard)
                ) {
                    val av = profile?.avatar?.takeIf { it.isNotBlank() } ?: fallbackAvatar
                    if (av.isNotBlank()) {
                        AsyncImage(
                            model = ImageRequest.Builder(context).data(av).crossfade(100).build(),
                            contentDescription = fallbackName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Brush.verticalGradient(listOf(Color.Black.copy(0.3f), ObsidianDark)))
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                    Column(modifier = Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                        Text(
                            text = profile?.name ?: fallbackName,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = profile?.role?.ifBlank { "Actor" } ?: "Actor",
                            color = TextSecondary,
                            fontSize = 13.sp
                        )
                    }
                }
            }

            if (isLoading) {
                item {
                    Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CinematicRed)
                    }
                }
            } else {
                val p = profile
                if (p != null && p.bio.isNotBlank()) {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text("Info", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(p.bio, color = TextSecondary, fontSize = 13.sp, lineHeight = 18.sp)
                        }
                    }
                }
                val filmography = p?.filmography ?: emptyList()
                item {
                    Text(
                        text = "Filmography (${filmography.size})",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
                items(filmography.chunked(3)) { rowItems ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowItems.forEach { movie ->
                            Box(modifier = Modifier.weight(1f)) {
                                MovieGridItem(movie, modifier = Modifier.fillMaxWidth()) {
                                    onSelectSubject(movie)
                                }
                            }
                        }
                        repeat(3 - rowItems.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
