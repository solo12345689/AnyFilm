package com.example.download

/**
 * Pure-JVM M3U8 helpers extracted from DownloadsViewModel.startHlsDownload so the
 * playlist/variant-selection logic is testable without Android.
 */
object HlsPlaylistParser {

    /** True when the playlist text is a master playlist declaring variant streams. */
    fun isMasterPlaylist(content: String): Boolean =
        content.lines().any { it.trimStart().startsWith("#EXT-X-STREAM-INF") }

    data class Variant(val bandwidth: Long, val url: String)

    /**
     * Parse a master playlist's variant entries. Preserves the original ViewModel behavior of
     * preferring the highest BANDWIDTH variant.
     */
    fun parseVariants(content: String): List<Variant> {
        val variants = mutableListOf<Variant>()
        val lines = content.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val bandwidth = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                var j = i + 1
                while (j < lines.size && lines[j].trim().isEmpty()) j++
                if (j < lines.size) {
                    val url = lines[j].trim()
                    if (url.isNotEmpty() && !url.startsWith("#")) {
                        variants.add(Variant(bandwidth, url))
                    }
                    i = j
                }
            }
            i++
        }
        return variants
    }

    /** Pick the highest-bandwidth variant (falls back to first when BANDWIDTH missing). */
    fun selectHighestVariant(variants: List<Variant>): Variant? =
        variants.maxByOrNull { it.bandwidth } ?: variants.firstOrNull()

    /** Extract media segment URLs from a media playlist, in order. */
    fun parseSegments(content: String): List<String> =
        content.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }

    /** Total declared duration (seconds) — useful for logging/UI hints; not required. */
    fun totalDurationSeconds(content: String): Double =
        content.lines()
            .filter { it.trimStart().startsWith("#EXTINF:") }
            .sumOf { it.trimStart().removePrefix("#EXTINF:").substringBefore(',').toDoubleOrNull() ?: 0.0 }
}
