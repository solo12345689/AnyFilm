package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.model.MovieSubject
import com.example.ui.theme.*
import com.example.ui.viewmodel.MovieViewModel

@Composable
fun HomeScreen(viewModel: MovieViewModel) {
    val trending by viewModel.trendingMovies.collectAsState()
    val categorySections by viewModel.categorySections.collectAsState()
    val loading = viewModel.isDashboardLoading || viewModel.isCategoryLoading

    val catalogue = remember(trending, categorySections) {
        (trending + categorySections.flatMap { it.items })
            .filter { it.id.isNotBlank() && it.poster.isNotBlank() }
            .distinctBy { it.id }
    }
    val hero = catalogue.firstOrNull()
    val rows = remember(categorySections) {
        categorySections.filter { section ->
            section.items.isNotEmpty() &&
                !section.title.contains("banner", ignoreCase = true) &&
                !section.title.contains("spotlight", ignoreCase = true) &&
                !section.title.contains("join us", ignoreCase = true)
        }
    }

    LaunchedEffect(Unit) {
        if (catalogue.isEmpty()) viewModel.loadDashboardContent()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(ObsidianDark),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                androidx.compose.foundation.Image(
                    painter = painterResource(id = com.example.R.drawable.moviehouse_launcher_mark),
                    contentDescription = "MovieHouse",
                    modifier = Modifier.size(38.dp)
                )
                Spacer(Modifier.width(11.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "MOVIEHOUSE",
                        color = TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.2.sp
                    )
                    Text("Movies and series, in one place", color = TextSecondary, fontSize = 11.sp)
                }
                Surface(color = CinematicRed.copy(alpha = 0.14f), shape = RoundedCornerShape(50)) {
                    Text(
                        "MOVIEBOX",
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                        color = CinematicRed,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                }
            }
        }

        if (hero != null) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .height(360.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(ObsidianCard)
                        .clickable { viewModel.selectSubject(hero) }
                ) {
                    AsyncImage(
                        model = hero.backdrop?.takeIf { it.isNotBlank() } ?: hero.poster,
                        contentDescription = hero.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier.fillMaxSize().background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.92f))
                            )
                        )
                    )
                    Column(
                        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "FEATURED",
                            color = Color.White.copy(alpha = 0.78f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.5.sp
                        )
                        Text(
                            hero.name,
                            color = Color.White,
                            fontSize = 25.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            hero.year?.takeIf { it.isNotBlank() }?.let {
                                Text(it, color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
                            }
                            hero.rating?.takeIf { it.isNotBlank() && it != "0" && it != "0.0" }?.let {
                                Text("★ $it", color = Color(0xFFFFD166), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text(
                                if (hero.isTvShow) "Series" else "Movie",
                                color = Color.White.copy(alpha = 0.8f),
                                fontSize = 12.sp
                            )
                        }
                        Button(
                            onClick = { viewModel.selectSubject(hero) },
                            colors = ButtonDefaults.buttonColors(containerColor = CinematicRed),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            Text("View title", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        if (loading && catalogue.isEmpty()) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 56.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = CinematicRed)
                }
            }
        } else if (catalogue.isEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("MovieBox catalogue unavailable", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(
                        "Check your connection and try loading the catalogue again.",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                    OutlinedButton(onClick = { viewModel.loadDashboardContent(forceNetwork = true) }) {
                        Icon(Icons.Filled.Refresh, contentDescription = null)
                        Spacer(Modifier.width(7.dp))
                        Text("Try again")
                    }
                }
            }
        }

        if (catalogue.isNotEmpty()) {
            item {
                SectionHeading("Trending now", catalogue.size.toString() + " titles")
                MoviePosterRow(catalogue.take(18), viewModel)
            }
        }

        items(rows, key = { "moviebox-" + it.type + "-" + it.title }) { section ->
            SectionHeading(section.title, "MovieBox")
            MoviePosterRow(section.items.distinctBy { it.id }.take(18), viewModel)
        }

        item {
            Spacer(Modifier.height(18.dp))
            Text(
                "MovieHouse • Powered by MovieBox",
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                color = TextSecondary.copy(alpha = 0.65f),
                fontSize = 10.sp
            )
        }
    }
}

@Composable
private fun SectionHeading(title: String, subtitle: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 24.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, color = TextSecondary, fontSize = 10.sp)
    }
}

@Composable
private fun MoviePosterRow(items: List<MovieSubject>, viewModel: MovieViewModel) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(items, key = { it.id }) { movie ->
            Column(
                modifier = Modifier.width(116.dp).clickable { viewModel.selectSubject(movie) }
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(166.dp)
                        .clip(RoundedCornerShape(13.dp)).background(ObsidianCard)
                ) {
                    AsyncImage(
                        model = movie.poster,
                        contentDescription = movie.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    movie.rating?.takeIf { it.isNotBlank() && it != "0" && it != "0.0" }?.let { rating ->
                        Surface(
                            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                            color = Color.Black.copy(alpha = 0.72f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                "★ $rating",
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                color = Color(0xFFFFD166),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Spacer(Modifier.height(7.dp))
                Text(
                    movie.name,
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    lineHeight = 15.sp,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    movie.year.orEmpty().ifBlank { if (movie.isTvShow) "Series" else "Movie" },
                    color = TextSecondary,
                    fontSize = 10.sp
                )
            }
        }
    }
}
