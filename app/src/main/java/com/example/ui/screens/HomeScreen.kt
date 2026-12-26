package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.stickyHeader
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WifiOff
import kotlinx.coroutines.launch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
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
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import com.example.data.network.OttPlatform
import com.example.data.network.TmdbOttService
import com.example.data.model.CategorySection
import com.example.data.model.MovieSubject
import com.example.data.model.RankingCategory
import com.example.ui.components.DashboardShimmerScreen
import com.example.ui.components.MovieGridItem
import com.example.ui.theme.*
import com.example.ui.viewmodel.MovieViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(viewModel: MovieViewModel) {
    val trending by viewModel.trendingMovies.collectAsState()
    val categoryMovies by viewModel.categoryMovies.collectAsState()
    val categorySections by viewModel.categorySections.collectAsState()
    val favorites by viewModel.favoritesList.collectAsState()

    var selectedCatalogSection by remember { mutableStateOf<CategorySection?>(null) }
    var filterSheetConfig by remember { mutableStateOf<Triple<Int, String, String>?>(null) }
    var selectedCollectionItem by remember { mutableStateOf<Pair<CategorySection, MovieSubject>?>(null) }
    var selectedStaffItem by remember { mutableStateOf<MovieSubject?>(null) }
    var selectedOttPlatform by remember { mutableStateOf<OttPlatform?>(null) }

    val validSections = remember(categorySections) {
        categorySections.filter { sec ->
            sec.items.isNotEmpty() &&
            !sec.type.contains("BANNER", ignoreCase = true) &&
            !sec.title.contains("Banner", ignoreCase = true) &&
            !sec.type.contains("SPOTLIGHT", ignoreCase = true) &&
            !sec.title.contains("Spotlight", ignoreCase = true) &&
            !sec.title.contains("Short", ignoreCase = true) &&
            !sec.title.contains("Join Us", ignoreCase = true) &&
            !sec.title.contains("Watch on TV", ignoreCase = true) &&
            !sec.title.contains("Get Free Premium", ignoreCase = true) &&
            !sec.title.contains("Diwali", ignoreCase = true) &&
            !sec.title.contains("Offer", ignoreCase = true) &&
            !sec.type.contains("SINGLE_IMAGE", ignoreCase = true)
        }
    }

    val bannerMovies = remember(categorySections, categoryMovies, validSections) {
        val bannerSec = categorySections.firstOrNull { 
            it.type.contains("BANNER", ignoreCase = true) || it.title.contains("Banner", ignoreCase = true) ||
            it.type.contains("SPOTLIGHT", ignoreCase = true) || it.title.contains("Spotlight", ignoreCase = true)
        }
        val filteredBannerItems = bannerSec?.items?.filter { b ->
            b.id.isNotBlank() && b.id != "0" &&
            !b.name.contains("Diwali", ignoreCase = true) &&
            !b.name.contains("Offer", ignoreCase = true) &&
            !b.name.contains("Premium", ignoreCase = true) &&
            !b.name.contains("TV", ignoreCase = true) &&
            !b.name.contains("Join", ignoreCase = true)
        } ?: emptyList()

        if (filteredBannerItems.isNotEmpty()) {
            filteredBannerItems
        } else if (categoryMovies.isNotEmpty()) {
            categoryMovies.take(5)
        } else if (validSections.isNotEmpty()) {
            validSections.first().items.take(5)
        } else {
            emptyList()
        }
    }

    if (selectedCatalogSection != null) {
        AllCatalogScreen(
            section = selectedCatalogSection,
            viewModel = viewModel,
            onBack = { selectedCatalogSection = null }
        )
    } else if (selectedOttPlatform != null) {
        OttHubScreen(
            platform = selectedOttPlatform!!,
            viewModel = viewModel,
            onBack = { selectedOttPlatform = null }
        )
    } else if (viewModel.isDashboardLoading || (viewModel.isCategoryLoading && bannerMovies.isEmpty() && validSections.isEmpty() && categoryMovies.isEmpty())) {
        DashboardShimmerScreen()
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianDark)
        ) {
            stickyHeader {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ObsidianDark)
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(id = com.example.R.drawable.moviehouse_launcher_mark),
                        contentDescription = "MovieHouse",
                        modifier = Modifier.size(38.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "MOVIEHOUSE",
                            color = TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.4.sp
                        )
                        Text(
                            text = "Your cinema, your way",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            // Hero Slider/Banner Section (Auto-cycling Carousel)
            if (bannerMovies.isNotEmpty()) {
                item {
                    val pagerState = androidx.compose.foundation.pager.rememberPagerState(pageCount = { bannerMovies.size })

                    LaunchedEffect(pagerState, bannerMovies) {
                        while (bannerMovies.isNotEmpty()) {
                            kotlinx.coroutines.delay(4500)
                            val nextPage = (pagerState.currentPage + 1) % bannerMovies.size
                            pagerState.animateScrollToPage(nextPage)
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp)
                    ) {
                        androidx.compose.foundation.pager.HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize()
                        ) { page ->
                            val heroMovie = bannerMovies[page]
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable { viewModel.selectSubject(heroMovie) }
                            ) {
                                val optimalHeroUrl = androidx.compose.runtime.remember(heroMovie.backdrop, heroMovie.poster) {
                                    val sourceUrl = heroMovie.backdrop?.ifBlank { null } ?: heroMovie.poster
                                    com.example.util.ImageOptimizer.getOptimalUrl(sourceUrl, 1080)
                                }
                                val heroAmbient = androidx.compose.runtime.remember(heroMovie.averageHue) {
                                    com.example.util.ImageOptimizer.parseAverageHue(heroMovie.averageHue)
                                }
                                val heroPlaceholder = androidx.compose.runtime.remember(heroMovie.blurHash, heroAmbient) {
                                    com.example.util.ImageOptimizer.getBlurHashPainter(heroMovie.blurHash, 30, 20)
                                        ?: androidx.compose.ui.graphics.painter.ColorPainter(heroAmbient)
                                }

                                AsyncImage(
                                    model = coil.request.ImageRequest.Builder(LocalContext.current)
                                        .data(optimalHeroUrl)
                                        .precision(coil.size.Precision.EXACT)
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = heroMovie.name,
                                    placeholder = heroPlaceholder,
                                    error = heroPlaceholder,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )

                                // Multi-stop gradient: soft top vignette + deep bottom fade
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(
                                                    Color.Black.copy(alpha = 0.45f),
                                                    Color.Transparent,
                                                    Color.Transparent,
                                                    ObsidianDark.copy(alpha = 0.5f),
                                                    ObsidianDark.copy(alpha = 0.85f),
                                                    ObsidianDark
                                                )
                                            )
                                        )
                                )

                                Column(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(start = 16.dp, end = 16.dp, bottom = 18.dp)
                                ) {
                                    // Metadata Row (Year & Rating, without distracting red badge)
                                    val hasMetadata = !heroMovie.year.isNullOrBlank() || !heroMovie.rating.isNullOrBlank()
                                    if (hasMetadata) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (!heroMovie.year.isNullOrBlank()) {
                                                Text(
                                                    text = heroMovie.year,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = TextSecondary
                                                )
                                            }

                                            if (!heroMovie.year.isNullOrBlank() && !heroMovie.rating.isNullOrBlank()) {
                                                Text(text = "•", fontSize = 12.sp, color = TextSecondary)
                                            }

                                            if (!heroMovie.rating.isNullOrBlank()) {
                                                Text(
                                                    text = "★ ${heroMovie.rating}",
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = AccentAmber
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }

                                    // Hero Title
                                    Text(
                                        text = heroMovie.name,
                                        fontSize = 26.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = TextPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    // Genre Row
                                    if (heroMovie.genres.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = heroMovie.genres.joinToString(" • "),
                                            fontSize = 13.sp,
                                            color = TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(14.dp))

                                    // Dual Action Buttons (Play + Watchlist)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        // Primary Play Button
                                        Button(
                                            onClick = { viewModel.selectSubject(heroMovie) },
                                            colors = ButtonDefaults.buttonColors(containerColor = CinematicRed),
                                            shape = RoundedCornerShape(24.dp),
                                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.PlayArrow,
                                                contentDescription = "Play",
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Play", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        }

                                        // Secondary Watchlist Button
                                        val isFav = favorites.any {
                                            it.id == heroMovie.id || it.id == "moviebox_${heroMovie.id}" ||
                                            it.id.removePrefix("moviebox_") == heroMovie.id.removePrefix("moviebox_")
                                        }
                                        OutlinedButton(
                                            onClick = { viewModel.toggleFavorite(heroMovie) },
                                            shape = RoundedCornerShape(24.dp),
                                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                containerColor = Color.White.copy(alpha = 0.12f),
                                                contentColor = Color.White
                                            ),
                                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                                        ) {
                                            Icon(
                                                imageVector = if (isFav) Icons.Filled.Check else Icons.Filled.Add,
                                                contentDescription = if (isFav) "In Watchlist" else "Add to Watchlist",
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = if (isFav) "In Watchlist" else "Watchlist",
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 14.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. OTT Platform Icons row (MovieBox & Castle separated)
            if (viewModel.isMovieBox) {
                item {
                    OttPlatformRow(
                        platforms = TmdbOttService.movieBoxPlatforms,
                        onPlatformClick = { platform ->
                            selectedOttPlatform = platform
                        }
                    )
                }
            } else if (viewModel.isCastle) {
                item {
                    OttPlatformRow(
                        platforms = TmdbOttService.castlePlatforms,
                        onPlatformClick = { platform ->
                            selectedOttPlatform = platform
                        }
                    )
                }
            }

            // Horizontal Category filter chips (Immediately beneath OTT Row)
            item {
                Column(modifier = Modifier.padding(top = 16.dp)) {
                    val categories by viewModel.activeCategories.collectAsState()

                    LaunchedEffect(categories) {
                        if (categories.isNotEmpty() && categories.none { it.first == viewModel.selectedCategoryTab }) {
                            viewModel.loadCategoryList(categories.first().first)
                        }
                    }

                    // Hide category tab row when only 1 category exists
                    if (categories.size > 1) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = if (categories.size <= 4) Arrangement.SpaceBetween else Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                        ) {
                            items(categories) { cat ->
                                FilterChip(
                                    selected = viewModel.selectedCategoryTab == cat.first,
                                    onClick = { viewModel.loadCategoryList(cat.first) },
                                    label = { Text(cat.second) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = CinematicRed,
                                        selectedLabelColor = Color.White,
                                        containerColor = ObsidianCard,
                                        labelColor = TextSecondary
                                    ),
                                    border = null
                                )
                            }
                        }
                    }
                }
            }

            // Category Content & Thematic Sections
            if (validSections.size > 1) {
                validSections.forEachIndexed { index, section ->
                    item {
                        MovieBoxSectionRow(
                            section = section,
                            index = index,
                            onSeeAll = { selectedCatalogSection = section },
                            onItemClick = { clicked ->
                                val secShape = section.cardShape.uppercase()
                                val iType = clicked.itemType.uppercase()
                                val isMovieDetail = clicked.deepLink.contains("/movie/detail", ignoreCase = true)
                                val isCategoryCollection = clicked.deepLink.contains("/home/category", ignoreCase = true) ||
                                    clicked.deepLink.contains("categoryType=", ignoreCase = true)
                                when {
                                    secShape == "CHIP" || iType == "FILTER" -> {
                                        val label = clicked.name.trim()
                                        var chId = when (viewModel.selectedCategoryTab) {
                                            8 -> 1006
                                            2, 5 -> 2
                                            else -> 1
                                        }
                                        val knownCountries = setOf("Japan", "United States", "United Kingdom", "France", "China", "Korea", "India")
                                        var country = if (label in knownCountries) label else "All"
                                        var genre = if (label != "All" && label !in knownCountries) label else "All"
                                        when {
                                            label.equals("All", ignoreCase = true) -> {
                                                genre = "All"
                                                country = "All"
                                            }
                                            label.equals("All Movies", ignoreCase = true) -> {
                                                chId = 1
                                                genre = "All"
                                                country = "All"
                                            }
                                            label.equals("All Dramas", ignoreCase = true) || label.equals("All Series", ignoreCase = true) -> {
                                                chId = 2
                                                genre = "All"
                                                country = "All"
                                            }
                                        }
                                        val dl = clicked.deepLink
                                        if (dl.contains("filterType=")) {
                                            try {
                                                val ftRaw = android.net.Uri.parse(dl).getQueryParameter("filterType")
                                                if (!ftRaw.isNullOrBlank()) {
                                                    val ftJson = org.json.JSONObject(ftRaw)
                                                    val ftCountry = ftJson.optString("country", "")
                                                    val ftGenre = ftJson.optString("genre", "")
                                                    if (ftCountry.isNotBlank() && !ftCountry.equals("All", ignoreCase = true)) {
                                                        country = ftCountry
                                                    }
                                                    if (ftGenre.isNotBlank() && !ftGenre.equals("All", ignoreCase = true) && chId != 1006) {
                                                        genre = ftGenre
                                                    }
                                                }
                                            } catch (_: Exception) {}
                                        }
                                        filterSheetConfig = Triple(chId, genre, country)
                                    }
                                    secShape == "STAR" || iType == "STAFF" -> selectedStaffItem = clicked
                                    isCategoryCollection || iType == "COLLECTION" ||
                                        (!isMovieDetail && iType != "SUBJECT" && (secShape == "SQUARE" || secShape == "WIDE" || secShape == "TALL_CARD")) -> {
                                        selectedCollectionItem = section to clicked
                                    }
                                    else -> viewModel.selectSubject(clicked)
                                }
                            }
                        )
                    }
                }
            } else {
                val singleList = if (validSections.size == 1) validSections[0].items else categoryMovies
                if (singleList.isNotEmpty()) {
                    val chunked = singleList.chunked(3)
                    items(chunked) { rowItems ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowItems.forEach { movie ->
                                Box(modifier = Modifier.weight(1f)) {
                                    MovieGridItem(movie, modifier = Modifier.fillMaxWidth()) {
                                        viewModel.selectSubject(movie)
                                    }
                                }
                            }
                            repeat(3 - rowItems.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                } else if (viewModel.isCategoryLoading) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                color = CinematicRed,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                } else {
                    item {
                        Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 80.dp, bottom = 40.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.WifiOff,
                                contentDescription = "Connection issue",
                                tint = TextSecondary,
                                modifier = Modifier.size(54.dp)
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "Unable to load feed",
                                color = TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Check network or switch provider in Settings",
                                color = TextSecondary,
                                fontSize = 13.sp
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = { viewModel.refreshAllTabs(forceNetwork = true) },
                                colors = ButtonDefaults.buttonColors(containerColor = CinematicRed),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = "Retry", modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Retry", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

            // Bottom space padding
            item {
                Spacer(modifier = Modifier.height(80.dp))
            }
        }
    }

    filterSheetConfig?.let { (chId, genre, country) ->
        MovieBoxFilterSheet(
            initialChannelId = chId,
            initialGenre = genre,
            initialCountry = country,
            viewModel = viewModel,
            onSelectSubject = {
                filterSheetConfig = null
                viewModel.selectSubject(it)
            },
            onDismiss = { filterSheetConfig = null }
        )
    }

    selectedCollectionItem?.let { (sec, item) ->
        val rawId = Regex("""[?&](?:id|opId|playlistId|rankingListId|categoryType)=([^&]+)""")
            .find(item.deepLink)?.groupValues?.getOrNull(1)
            ?: item.id.ifBlank { sec.rankingListId }
        val kind = when {
            item.deepLink.contains("ranking", ignoreCase = true) || sec.cardShape == "RANKED" -> "RANKING"
            item.deepLink.contains("playlist", ignoreCase = true) -> "PLAYLIST"
            item.deepLink.contains("/home/category", ignoreCase = true) || item.deepLink.contains("categoryType=", ignoreCase = true) -> "CATEGORY"
            else -> "COLLECTION"
        }
        MovieBoxCollectionSheet(
            id = rawId,
            kind = kind,
            title = item.name.ifBlank { sec.title },
            fallbackBanner = item.backdrop ?: item.poster,
            viewModel = viewModel,
            onSelectSubject = {
                selectedCollectionItem = null
                viewModel.selectSubject(it)
            },
            onDismiss = { selectedCollectionItem = null }
        )
    }

    selectedStaffItem?.let { staff ->
        MovieBoxStaffSheet(
            staffId = staff.id,
            fallbackName = staff.name,
            fallbackAvatar = staff.poster,
            viewModel = viewModel,
            onSelectSubject = {
                selectedStaffItem = null
                viewModel.selectSubject(it)
            },
            onDismiss = { selectedStaffItem = null }
        )
    }
}

/**
 * Sleek OTT Platform Row placed directly below Hero Banner
 */
@Composable
fun OttPlatformRow(
    platforms: List<OttPlatform>,
    onPlatformClick: (OttPlatform) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 4.dp)
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(platforms, key = { it.id }) { platform ->
                Surface(
                    onClick = { onPlatformClick(platform) },
                    shape = RoundedCornerShape(14.dp),
                    color = Color.Transparent,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(14.dp))
                ) {
                    Image(
                        painter = painterResource(id = platform.iconRes),
                        contentDescription = platform.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}



@Composable
fun AllCatalogScreen(
    section: CategorySection? = null,
    viewModel: MovieViewModel,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val coroutineScope = rememberCoroutineScope()
    var catalogItems by remember(section) { mutableStateOf<List<com.example.data.model.MovieSubject>>(emptyList()) }
    var rankingCategories by remember(section) { mutableStateOf<List<RankingCategory>>(emptyList()) }
    var selectedRankingCatType by remember(section) {
        val dl = section?.deepLink ?: ""
        val initial = when {
            dl.contains("category=") -> dl.substringAfter("category=").substringBefore("&")
            dl.contains("categoryType=") -> dl.substringAfter("categoryType=").substringBefore("&")
            else -> null
        }
        mutableStateOf(initial)
    }
    var isLoadingCatalog by remember(section) { mutableStateOf(false) }
    var isAppendingPage by remember(section) { mutableStateOf(false) }
    var currentPage by remember(section) { mutableStateOf(1) }
    var canLoadMore by remember(section) { mutableStateOf(true) }

    val isAniFamBrowse = remember(section, viewModel.isAniFam) {
        viewModel.isAniFam && section?.deepLink?.startsWith("anifam://browse") == true
    }

    val isMovieBoxPlaylist = remember(section, viewModel.isAniFam) {
        section != null && !viewModel.isAniFam && (
            section.deepLink.contains("playlist", ignoreCase = true) ||
            section.deepLink.contains("label=", ignoreCase = true) ||
            section.deepLink.contains("recType=", ignoreCase = true)
        )
    }

    val isMovieBoxGenreTop = remember(section, viewModel.isAniFam, isMovieBoxPlaylist) {
        section != null && !viewModel.isAniFam && !isMovieBoxPlaylist && (
            section.deepLink.contains("/home/category", ignoreCase = true) ||
            section.deepLink.contains("categoryType=", ignoreCase = true)
        )
    }

    val isMovieBoxRanking = remember(section, viewModel.isAniFam, isMovieBoxGenreTop, isMovieBoxPlaylist) {
        section != null && !viewModel.isAniFam && !isMovieBoxGenreTop && !isMovieBoxPlaylist && (
            section.deepLink.contains("/rank/all", ignoreCase = true) ||
            section.deepLink.contains("rank_all", ignoreCase = true) ||
            section.type.equals("RANKING", ignoreCase = true) ||
            section.type.equals("RANKING_LIST_MULTI_TAB", ignoreCase = true)
        )
    }

    LaunchedEffect(section) {
        currentPage = 1
        canLoadMore = true
        if (isAniFamBrowse && section != null) {
            isLoadingCatalog = true
            try {
                val fullList = viewModel.getAniFamBrowseForSection(section, page = 1)
                if (fullList.isNotEmpty()) {
                    catalogItems = fullList
                    if (fullList.size < 10) {
                        canLoadMore = false
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally {
                isLoadingCatalog = false
            }
        } else if (isMovieBoxPlaylist && section != null) {
            isLoadingCatalog = true
            try {
                val fullList = viewModel.getPlaylistContentForSection(section)
                if (fullList.isNotEmpty()) {
                    catalogItems = fullList
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally {
                isLoadingCatalog = false
            }
        } else if (isMovieBoxGenreTop && section != null) {
            isLoadingCatalog = true
            try {
                val fullList = viewModel.getGenreTopForSection(section)
                if (fullList.isNotEmpty()) {
                    catalogItems = fullList
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally {
                isLoadingCatalog = false
            }
        } else if (isMovieBoxRanking && section != null) {
            isLoadingCatalog = true
            try {
                val (fullList, cats) = viewModel.getRankingListWithCategoriesForSection(section)
                if (fullList.isNotEmpty()) {
                    catalogItems = fullList
                }
                if (cats.isNotEmpty()) {
                    rankingCategories = cats
                    if (selectedRankingCatType.isNullOrBlank() || cats.none { it.type == selectedRankingCatType }) {
                        selectedRankingCatType = cats.first().type
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            } finally {
                isLoadingCatalog = false
            }
        }
    }

    val displayList = remember(section, catalogItems) {
        if (catalogItems.isNotEmpty()) {
            catalogItems.distinctBy { it.id }
        } else {
            section?.items?.distinctBy { it.id } ?: emptyList()
        }
    }

    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()

    // Smooth, reliable infinite scroll trigger using snapshotFlow without cancellation loops
    LaunchedEffect(gridState, isAniFamBrowse, section) {
        if (!isAniFamBrowse || section == null) return@LaunchedEffect

        snapshotFlow {
            val layoutInfo = gridState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisibleIndex >= totalItems - 6
        }
        .distinctUntilChanged()
        .collect { shouldLoad ->
            if (shouldLoad && canLoadMore && !isAppendingPage && !isLoadingCatalog) {
                isAppendingPage = true
                try {
                    val nextPage = currentPage + 1
                    val moreItems = viewModel.getAniFamBrowseForSection(section, page = nextPage)
                    if (moreItems.isNotEmpty()) {
                        currentPage = nextPage
                        val currentList = if (catalogItems.isNotEmpty()) catalogItems else (section.items ?: emptyList())
                        catalogItems = (currentList + moreItems).distinctBy { it.id }
                        if (moreItems.size < 10) {
                            canLoadMore = false
                        }
                    } else {
                        canLoadMore = false
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    canLoadMore = false
                } finally {
                    isAppendingPage = false
                }
            }
        }
    }

    val screenTitle = section?.title?.ifBlank { "All Content" } ?: "All Content"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianDark)
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = TextPrimary
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = screenTitle,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (isLoadingCatalog || isAppendingPage) {
                Spacer(modifier = Modifier.width(10.dp))
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = CinematicRed,
                    strokeWidth = 2.dp
                )
            }
        }

        // MovieBox-style Ranking split layout when categories are present, otherwise 3-column grid
        if (rankingCategories.isNotEmpty() && section != null) {
            val activeCatName = rankingCategories.firstOrNull { it.type == selectedRankingCatType }?.name ?: screenTitle
            Row(modifier = Modifier.fillMaxSize()) {
                // Left category sidebar
                LazyColumn(
                    modifier = Modifier
                        .width(104.dp)
                        .fillMaxHeight()
                        .background(Color(0xFF141418)),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(rankingCategories, key = { it.type }) { cat ->
                        val isSelected = cat.type == selectedRankingCatType
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isSelected) ObsidianDark else Color.Transparent)
                                .clickable {
                                    if (cat.type != selectedRankingCatType) {
                                        selectedRankingCatType = cat.type
                                        coroutineScope.launch {
                                            isLoadingCatalog = true
                                            try {
                                                val (items, _) = viewModel.getRankingListWithCategoriesForSection(section, cat.type)
                                                catalogItems = items
                                            } finally {
                                                isLoadingCatalog = false
                                            }
                                        }
                                    }
                                }
                                .padding(vertical = 14.dp, horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(18.dp)
                                    .background(
                                        if (isSelected) CinematicRed else Color.Transparent,
                                        RoundedCornerShape(2.dp)
                                    )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = cat.name,
                                color = if (isSelected) CinematicRed else TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Right ranked cards list
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(horizontal = 12.dp)
                ) {
                    Text(
                        text = activeCatName,
                        color = TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(vertical = 10.dp)
                    )
                    if (isLoadingCatalog && displayList.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = CinematicRed)
                        }
                    } else if (displayList.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("No items found", color = TextSecondary, fontSize = 14.sp)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 80.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            itemsIndexed(displayList, key = { _, m -> m.id }) { idx, movie ->
                                val rankNum = (idx + 1).toString().padStart(2, '0')
                                val badgeColor = when (idx) {
                                    0 -> Color(0xFFEC4899)
                                    1 -> Color(0xFFEA580C)
                                    2 -> Color(0xFFF59E0B)
                                    else -> Color(0xFF2563EB)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.selectSubject(movie) },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(86.dp)
                                            .height(120.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(ObsidianCard)
                                    ) {
                                        AsyncImage(
                                            model = com.example.util.ImageOptimizer.getOptimalUrl(movie.poster, 360),
                                            contentDescription = movie.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopStart)
                                                .background(
                                                    badgeColor,
                                                    RoundedCornerShape(bottomEnd = 8.dp)
                                                )
                                                .padding(horizontal = 6.dp, vertical = 3.dp)
                                        ) {
                                            Text(
                                                text = if (idx < 3) "TOP\n$rankNum" else rankNum,
                                                color = Color.White,
                                                fontSize = 9.sp,
                                                lineHeight = 10.sp,
                                                fontWeight = FontWeight.ExtraBold
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(120.dp),
                                        verticalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = movie.name,
                                            color = TextPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (!movie.rating.isNullOrBlank() && movie.rating != "0" && movie.rating != "0.0") {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(
                                                        imageVector = Icons.Filled.Star,
                                                        contentDescription = null,
                                                        tint = AccentAmber,
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(
                                                        text = movie.rating,
                                                        color = AccentAmber,
                                                        fontSize = 13.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                            } else {
                                                Spacer(modifier = Modifier.width(1.dp))
                                            }
                                            Button(
                                                onClick = { viewModel.selectSubject(movie) },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = CinematicRed
                                                ),
                                                shape = RoundedCornerShape(6.dp),
                                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                                modifier = Modifier.height(34.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.PlayArrow,
                                                    contentDescription = "Play",
                                                    tint = Color.White,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = "Play",
                                                    color = Color.White,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else if ((isMovieBoxGenreTop || isMovieBoxPlaylist) && displayList.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 80.dp)
            ) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(170.dp)
                    ) {
                        AsyncImage(
                            model = com.example.util.ImageOptimizer.getOptimalUrl(displayList.first().poster, 720),
                            contentDescription = screenTitle,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Black.copy(alpha = 0.2f), ObsidianDark)
                                    )
                                )
                        )
                        Text(
                            text = screenTitle,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 16.dp)
                        )
                    }
                }
                itemsIndexed(displayList, key = { _, m -> m.id }) { idx, movie ->
                    val rankNum = (idx + 1).toString().padStart(2, '0')
                    val badgeColor = when (idx) {
                        0 -> Color(0xFFEC4899)
                        1 -> Color(0xFFEA580C)
                        2 -> Color(0xFFF59E0B)
                        else -> Color(0xFF2563EB)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.selectSubject(movie) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .width(92.dp)
                                .height(130.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(ObsidianCard)
                        ) {
                            AsyncImage(
                                model = com.example.util.ImageOptimizer.getOptimalUrl(movie.poster, 360),
                                contentDescription = movie.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .background(badgeColor, RoundedCornerShape(bottomEnd = 8.dp))
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = if (idx < 3) "TOP\n$rankNum" else rankNum,
                                    color = Color.White,
                                    fontSize = 9.sp,
                                    lineHeight = 10.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = movie.name,
                                    color = TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (!movie.rating.isNullOrBlank() && movie.rating != "0" && movie.rating != "0.0") {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Filled.Star,
                                            contentDescription = null,
                                            tint = AccentAmber,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = movie.rating,
                                            color = AccentAmber,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                            if (movie.description.isNotBlank()) {
                                Text(
                                    text = movie.description,
                                    color = TextSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = { viewModel.selectSubject(movie) },
                                colors = ButtonDefaults.buttonColors(containerColor = CinematicRed),
                                shape = RoundedCornerShape(6.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = "Play",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Play",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        } else if (displayList.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 100.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                if (isLoadingCatalog) {
                    CircularProgressIndicator(color = CinematicRed)
                } else {
                    Text("No anime found", color = TextSecondary, fontSize = 14.sp)
                }
            }
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 80.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(
                    items = displayList,
                    key = { it.id }
                ) { movie ->
                    MovieGridItem(movie = movie, modifier = Modifier.fillMaxWidth()) {
                        viewModel.selectSubject(movie)
                    }
                }

                if ((isLoadingCatalog || isAppendingPage) && displayList.isNotEmpty()) {
                    item(
                        key = "anifam_catalog_loading_indicator",
                        span = { androidx.compose.foundation.lazy.grid.GridItemSpan(3) }
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = CinematicRed,
                                strokeWidth = 2.dp
                            )
                        }
                    }
                }
            }
        }
    }
}



