package com.example.download

import com.example.data.model.MovieSubject
import com.example.data.model.ResourceDetector
import com.example.data.model.StreamItem
import java.io.File
import java.util.Locale

/** One selectable episode in the universal download sheet. */
data class DownloadEpisode(
    val season: Int,
    val number: Int,
    val title: String = ""
) {
    val id: String get() = "$season:$number"
    val label: String
        get() = "S${season.toString().padStart(2, '0')}E${number.toString().padStart(2, '0')}" +
            if (title.isNotBlank()) " · $title" else ""
}

/** Everything the download sheet may offer, resolved directly from the provider. */
data class DownloadOptions(
    val subjectTitle: String,
    val poster: String,
    val isSeries: Boolean,
    val seasons: List<Int> = emptyList(),
    val episodes: List<DownloadEpisode> = emptyList(),
    val qualities: List<String> = emptyList(),
    val qualitySizes: Map<String, String> = emptyMap(),
    val audios: List<ResourceDetector> = emptyList(),
    val subject: MovieSubject,
    val sourceId: String,
    val isAniFam: Boolean,
    val selectedResourceId: String?,
    val durationMinutes: Int? = null,
    val subtitleLanguages: List<String> = emptyList(),
    val defaultQuality: String = "Highest",
    val preselectedSeason: Int = 1,
    val preselectedEpisode: Int? = null
)

/** The user's confirmed download selection. */
data class DownloadChoice(
    val episodes: List<DownloadEpisode>,
    val quality: String,
    val resourceId: String?,
    val sourceId: String,
    val isAniFam: Boolean,
    val fallback: QualityFallback,
    val subtitleLanguages: Set<String>
)

enum class QualityFallback(val label: String) {
    EXACT("Exact only"),
    LOWER("Nearest lower"),
    HIGHEST("Highest available")
}

object DownloadOptionsHelper {
    fun qualityRank(quality: String): Int {
        val q = quality.lowercase(Locale.ROOT)
        return when {
            q.contains("4k") || q.contains("2160") -> 2160
            q.contains("2k") || q.contains("1440") -> 1440
            q.contains("1080") -> 1080
            q.contains("720") -> 720
            q.contains("480") -> 480
            q.contains("360") -> 360
            q.contains("highest") || q.contains("auto") -> 1
            else -> q.filter(Char::isDigit).toIntOrNull() ?: 0
        }
    }

    fun selectStream(
        streams: List<StreamItem>,
        quality: String,
        fallback: QualityFallback = QualityFallback.EXACT
    ): StreamItem? {
        val available = streams.filter { it.url.isNotBlank() }
        available.firstOrNull { it.quality.equals(quality, ignoreCase = true) }?.let { return it }
        val ranked = available.mapNotNull { stream ->
            val rank = qualityRank(stream.quality)
            if (rank > 1) rank to stream else null
        }
        return when (fallback) {
            QualityFallback.EXACT -> available.firstOrNull()
            QualityFallback.HIGHEST -> ranked.maxByOrNull { it.first }?.second ?: available.firstOrNull()
            QualityFallback.LOWER -> {
                val wanted = qualityRank(quality).takeIf { it > 1 }
                if (wanted != null) {
                    ranked.filter { it.first <= wanted }.maxByOrNull { it.first }?.second
                        ?: ranked.minByOrNull { it.first }?.second
                        ?: available.firstOrNull()
                } else {
                    available.firstOrNull()
                }
            }
        }
    }

    fun parseDurationMinutes(raw: String?): Int? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val match = Regex("""(\d+)\s*(?:min|m\b)""", RegexOption.IGNORE_CASE).find(text)
            ?: Regex("""^(\d+)$""").find(text)
        return match?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    }

    /** Rough MB/min bitrate estimate used only for the dialog summary. */
    fun estimateBytes(quality: String, durationMinutes: Int): Long {
        if (durationMinutes <= 0) return 0L
        val mbPerMinute = when (qualityRank(quality)) {
            in 2160..Int.MAX_VALUE -> 45.0
            in 1440..2159 -> 28.0
            in 1080..1439 -> 16.0
            in 720..1079 -> 9.0
            in 480..719 -> 5.0
            in 360..479 -> 3.0
            else -> 10.0
        }
        return (durationMinutes * mbPerMinute * 1024.0 * 1024.0).toLong()
    }

    fun availableBytes(dir: File): Long = try {
        if (!dir.exists()) dir.mkdirs()
        dir.usableSpace.coerceAtLeast(0L)
    } catch (_: Throwable) {
        0L
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "Unknown"
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) String.format(Locale.US, "%.2f GB", gb)
        else String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
    }

    fun matchesSubtitleLanguage(candidate: String, selected: Set<String>): Boolean {
        if (selected.isEmpty()) return false
        val norm = candidate.trim().lowercase(Locale.ROOT)
        return selected.any { it.trim().lowercase(Locale.ROOT) == norm }
    }
}
