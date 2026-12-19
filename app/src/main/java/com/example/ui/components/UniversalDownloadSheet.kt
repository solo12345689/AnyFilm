package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.model.PlayInfo
import com.example.data.model.ResourceDetector
import com.example.data.preferences.PreferencesManager
import com.example.download.DownloadChoice
import com.example.download.DownloadEpisode
import com.example.download.DownloadOptions
import com.example.download.DownloadOptionsHelper
import com.example.download.DownloadStorageAccess
import com.example.download.QualityFallback
import com.example.ui.theme.CinematicRed
import com.example.ui.theme.ObsidianCard
import com.example.ui.theme.ObsidianDark
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.util.Locale

/**
 * Download configuration sheet adapted from AnyFilm_Fix's UniversalDownloadDialog.
 * Offers Video Quality, Audio/Language source, Subtitle languages, and (for series)
 * episode selection, using the exact values reported by the active provider.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UniversalDownloadSheet(
    options: DownloadOptions,
    resolveVariant: suspend (DownloadOptions, String?, DownloadEpisode?) -> PlayInfo,
    onDismiss: () -> Unit,
    onConfirm: (DownloadChoice) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val initialQuality = remember(options) {
        options.qualities.firstOrNull { it.equals(options.defaultQuality, ignoreCase = true) }
            ?: options.qualities.firstOrNull { it.equals("1080p", ignoreCase = true) }
            ?: options.qualities.firstOrNull().orEmpty()
    }
    var quality by remember(options) { mutableStateOf(initialQuality) }
    var audio by remember(options) {
        mutableStateOf<ResourceDetector?>(
            options.audios.firstOrNull { it.resourceId == options.selectedResourceId }
                ?: options.audios.firstOrNull()
        )
    }
    var fallback by remember(options) { mutableStateOf(QualityFallback.LOWER) }
    var selectedSubtitles by remember(options) {
        val defaultEnglish = options.subtitleLanguages.filter {
            it.contains("english", ignoreCase = true) || it.equals("en", ignoreCase = true)
        }.take(1).toSet()
        mutableStateOf(defaultEnglish)
    }
    var season by remember(options) { mutableStateOf(options.preselectedSeason) }
    val selectedEpisodes = remember(options) {
        mutableStateListOf<DownloadEpisode>().apply {
            options.episodes.firstOrNull {
                it.season == options.preselectedSeason && it.number == options.preselectedEpisode
            }?.let { add(it) }
        }
    }

    val seasonEpisodes = remember(options, season) {
        options.episodes.filter { it.season == season }.sortedBy { it.number }
    }
    val probe = selectedEpisodes.lastOrNull() ?: seasonEpisodes.firstOrNull()
    val initialProbe = remember(options) {
        options.episodes.firstOrNull {
            it.season == options.preselectedSeason &&
                (options.preselectedEpisode == null || it.number == options.preselectedEpisode)
        }
    }
    val resourceId = audio?.resourceId ?: options.selectedResourceId
    val isInitialSelection = resourceId == options.selectedResourceId && probe?.id == initialProbe?.id

    var qualities by remember(options, resourceId, probe) {
        mutableStateOf(if (isInitialSelection) options.qualities else emptyList())
    }
    var subtitleLanguages by remember(options, resourceId, probe) {
        mutableStateOf(if (isInitialSelection) options.subtitleLanguages else emptyList())
    }
    var loadingVariant by remember(options, resourceId, probe) {
        mutableStateOf(!isInitialSelection)
    }
    var streamSizes by remember(options, resourceId, probe) {
        mutableStateOf(if (isInitialSelection) options.qualitySizes else emptyMap())
    }

    LaunchedEffect(options, resourceId, probe) {
        if (!isInitialSelection) {
            loadingVariant = true
            val info = runCatching { resolveVariant(options, resourceId, probe) }.getOrNull()
            if (info != null) {
                val usable = info.streamList.filter { it.url.isNotBlank() }
                qualities = usable.map { it.quality }
                    .filter(String::isNotBlank)
                    .distinctBy { it.lowercase(Locale.ROOT) }
                    .sortedByDescending { DownloadOptionsHelper.qualityRank(it) }
                streamSizes = usable.associate { it.quality.lowercase(Locale.ROOT) to it.size }
                subtitleLanguages = info.subTitleList
                    .map { it.language.trim() }
                    .filter(String::isNotBlank)
                    .distinctBy { it.lowercase(Locale.ROOT) }
            } else {
                qualities = emptyList()
                streamSizes = emptyMap()
                subtitleLanguages = emptyList()
            }
        }
        if (qualities.none { it.equals(quality, ignoreCase = true) }) {
            quality = qualities.firstOrNull { it.equals(options.defaultQuality, ignoreCase = true) }
                ?: qualities.firstOrNull { it.equals("1080p", ignoreCase = true) }
                ?: qualities.firstOrNull().orEmpty()
        }
        selectedSubtitles = subtitleLanguages.filter { lang ->
            selectedSubtitles.any { it.equals(lang, ignoreCase = true) }
        }.toSet()
        loadingVariant = false
    }

    val storageMode = remember { PreferencesManager(context).downloadStorageMode }
    val directory = remember(storageMode) { DownloadStorageAccess.directory(context, storageMode) }
    val availableSpace = remember(directory) { DownloadOptionsHelper.availableBytes(directory) }
    val reportedSizeBytes = streamSizes[quality.lowercase(Locale.ROOT)]?.toLongOrNull()?.takeIf { it > 0L }
    val estimatedBytes = reportedSizeBytes ?: options.durationMinutes
        ?.takeIf { !options.isSeries && quality.isNotBlank() }
        ?.let { DownloadOptionsHelper.estimateBytes(quality, it) }
        ?: 0L

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianDark,
        contentColor = TextPrimary,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AsyncImage(
                    model = options.poster,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 46.dp, height = 64.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(ObsidianCard)
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = options.subjectTitle,
                        color = TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (options.isSeries) "Download episodes" else "Download movie",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = TextSecondary)
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = Color.White.copy(alpha = 0.08f)
            )

            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Series season & episode selector
                if (options.isSeries && options.episodes.isNotEmpty()) {
                    item {
                        SheetSectionTitle("Season")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            options.seasons.sorted().forEach { s ->
                                FilterChip(
                                    selected = season == s,
                                    onClick = { season = s },
                                    label = { Text("S${s.toString().padStart(2, '0')}", fontSize = 12.sp) },
                                    colors = sheetChipColors()
                                )
                            }
                        }
                    }
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = {
                                    val allSelected = seasonEpisodes.isNotEmpty() &&
                                        seasonEpisodes.all { ep -> selectedEpisodes.any { it.id == ep.id } }
                                    selectedEpisodes.removeAll { it.season == season }
                                    if (!allSelected) selectedEpisodes.addAll(seasonEpisodes)
                                },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                            ) {
                                Text("Select / deselect season", color = TextSecondary, fontSize = 12.sp)
                            }
                            Text(
                                text = "${selectedEpisodes.size} selected",
                                color = CinematicRed,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    items(seasonEpisodes, key = { it.id }) { ep ->
                        val isSelected = selectedEpisodes.any { it.id == ep.id }
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (isSelected) selectedEpisodes.removeAll { it.id == ep.id }
                                    else selectedEpisodes.add(ep)
                                },
                            shape = RoundedCornerShape(10.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) Color(0xFF2B1818) else ObsidianCard
                            ),
                            border = if (isSelected) BorderStroke(1.dp, CinematicRed) else null
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "Episode ${ep.number.toString().padStart(2, '0')}",
                                        color = TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (ep.title.isNotBlank()) {
                                        Text(
                                            text = ep.title,
                                            color = TextSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(if (isSelected) CinematicRed else Color.Transparent),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = "Selected",
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    } else {
                                        androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
                                            drawCircle(
                                                color = Color(0xFF6B7280),
                                                style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx())
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Video quality selector
                item {
                    SheetSectionTitle("Video quality")
                    when {
                        loadingVariant -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(vertical = 8.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = CinematicRed,
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(10.dp))
                                Text("Checking this source…", color = TextSecondary, fontSize = 12.sp)
                            }
                        }
                        qualities.isEmpty() -> {
                            Text(
                                text = "The provider did not report downloadable qualities.",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                        else -> {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                qualities.forEach { value ->
                                    FilterChip(
                                        selected = quality.equals(value, ignoreCase = true),
                                        onClick = { quality = value },
                                        label = { Text(value, fontSize = 12.sp) },
                                        colors = sheetChipColors()
                                    )
                                }
                            }
                        }
                    }
                }

                // Audio / Language selector
                if (options.audios.isNotEmpty()) {
                    item {
                        SheetSectionTitle("Audio / language")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            options.audios.forEach { value ->
                                FilterChip(
                                    selected = audio?.resourceId == value.resourceId,
                                    onClick = { audio = value },
                                    label = { Text(value.name.ifBlank { "Source" }, fontSize = 12.sp) },
                                    colors = sheetChipColors()
                                )
                            }
                        }
                    }
                }

                // Quality fallback (series only)
                if (options.isSeries && qualities.isNotEmpty()) {
                    item {
                        SheetSectionTitle("When a quality is unavailable")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            QualityFallback.entries.forEach { policy ->
                                FilterChip(
                                    selected = fallback == policy,
                                    onClick = { fallback = policy },
                                    label = { Text(policy.label, fontSize = 12.sp) },
                                    colors = sheetChipColors()
                                )
                            }
                        }
                    }
                }

                // Subtitle selector
                item {
                    SheetSectionTitle("Subtitles")
                    if (subtitleLanguages.isEmpty()) {
                        Text(
                            text = if (loadingVariant) "Loading subtitles…" else "No external subtitles reported for this source.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            FilterChip(
                                selected = selectedSubtitles.isEmpty(),
                                onClick = { selectedSubtitles = emptySet() },
                                label = { Text("None", fontSize = 12.sp) },
                                colors = sheetChipColors()
                            )
                            subtitleLanguages.forEach { lang ->
                                val isChecked = selectedSubtitles.any { it.equals(lang, ignoreCase = true) }
                                FilterChip(
                                    selected = isChecked,
                                    onClick = {
                                        selectedSubtitles = if (isChecked) {
                                            selectedSubtitles.filterNot { it.equals(lang, ignoreCase = true) }.toSet()
                                        } else {
                                            selectedSubtitles + lang
                                        }
                                    },
                                    label = { Text(lang, fontSize = 12.sp) },
                                    colors = sheetChipColors()
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Selected subtitle files are saved next to the video.",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }

                // Summary
                item {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = Color.White.copy(alpha = 0.06f)
                    )
                    SheetSummaryRow(
                        "Items",
                        if (options.isSeries) "${selectedEpisodes.size} episode${if (selectedEpisodes.size == 1) "" else "s"}" else "1 movie"
                    )
                    SheetSummaryRow(
                        "Estimated size",
                        if (estimatedBytes > 0L) (if (reportedSizeBytes != null) DownloadOptionsHelper.formatBytes(estimatedBytes) else "≈ ${DownloadOptionsHelper.formatBytes(estimatedBytes)}") else "Unknown"
                    )
                    SheetSummaryRow("Storage free", DownloadOptionsHelper.formatBytes(availableSpace))
                    SheetSummaryRow("Destination", directory.absolutePath, small = true)
                }
            }

            // Confirm button
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp)
            ) {
                val canConfirm = !loadingVariant &&
                    quality.isNotBlank() &&
                    qualities.any { it.equals(quality, ignoreCase = true) } &&
                    (!options.isSeries || selectedEpisodes.isNotEmpty())
                Button(
                    onClick = {
                        if (!canConfirm) return@Button
                        onConfirm(
                            DownloadChoice(
                                episodes = selectedEpisodes.toList(),
                                quality = quality,
                                resourceId = audio?.resourceId ?: options.selectedResourceId,
                                sourceId = options.sourceId,
                                isAniFam = options.isAniFam,
                                fallback = fallback,
                                subtitleLanguages = selectedSubtitles
                            )
                        )
                    },
                    enabled = canConfirm,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CinematicRed,
                        disabledContainerColor = Color(0xFF3F3F46)
                    )
                ) {
                    Icon(
                        Icons.Filled.Download,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (options.isSeries) {
                            "Download ${selectedEpisodes.size} episode${if (selectedEpisodes.size == 1) "" else "s"}"
                        } else {
                            "Download"
                        },
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetSectionTitle(text: String) {
    Text(
        text = text,
        color = TextPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 6.dp)
    )
}

@Composable
private fun SheetSummaryRow(label: String, value: String, small: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = TextSecondary, fontSize = 11.sp)
        Text(
            text = value,
            color = if (small) TextSecondary else TextPrimary,
            fontSize = if (small) 10.sp else 12.sp,
            fontWeight = if (small) FontWeight.Normal else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}

@Composable
private fun sheetChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = CinematicRed,
    selectedLabelColor = Color.White,
    containerColor = ObsidianCard,
    labelColor = TextSecondary
)
