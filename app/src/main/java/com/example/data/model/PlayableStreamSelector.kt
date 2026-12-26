package com.example.data.model

import java.util.Locale

/**
 * Selects only real, playable stream URLs. Some provider responses include a
 * placeholder/update URL alongside genuine quality variants; choosing that URL
 * leaves Media3 with nothing to load.
 */
object PlayableStreamSelector {
    private val rejectedUrlMarkers = listOf(
        "b164fbfb4347792950bdfbfb563d39d9",
        "macdn.aoneroom.com",
        "please_update",
        "update_app"
    )

    fun isPlayableUrl(url: String?): Boolean {
        val normalized = url?.trim()?.lowercase(Locale.ROOT) ?: return false
        if (!normalized.startsWith("https://") && !normalized.startsWith("http://")) {
            return false
        }
        return rejectedUrlMarkers.none { marker -> normalized.contains(marker) }
    }

    fun filter(streams: List<StreamItem>): List<StreamItem> =
        streams.filter { isPlayableUrl(it.url) }

    fun select(streams: List<StreamItem>, preference: String): StreamItem? {
        val playable = filter(streams)
        if (playable.isEmpty()) return null

        if (preference.equals("Auto", ignoreCase = true)) {
            return playable.firstOrNull { it.quality.equals("Auto", ignoreCase = true) }
                ?: highestQuality(playable)
        }
        if (preference.equals("Highest", ignoreCase = true)) {
            return highestQuality(playable)
        }

        val preferredHeight = preference.filter(Char::isDigit).toIntOrNull()
        val exact = playable.firstOrNull { stream ->
            stream.quality.filter(Char::isDigit).toIntOrNull() == preferredHeight
        }
        if (exact != null) return exact

        if (preferredHeight != null) {
            val numericStreams = playable.filter {
                it.quality.filter(Char::isDigit).isNotEmpty()
            }
            if (numericStreams.isNotEmpty()) {
                return numericStreams.minByOrNull { stream ->
                    val height = stream.quality.filter(Char::isDigit).toIntOrNull() ?: 1080
                    kotlin.math.abs(height - preferredHeight)
                }
            }
        }
        return playable.firstOrNull()
    }

    fun highestQuality(streams: List<StreamItem>): StreamItem? =
        filter(streams).maxByOrNull { qualityRank(it.quality) }

    private fun qualityRank(label: String): Int {
        val quality = label.lowercase(Locale.ROOT)
        return when {
            quality.contains("4k") || quality.contains("2160") -> 2160
            quality.contains("1440") || quality.contains("2k") -> 1440
            quality.contains("1080") -> 1080
            quality.contains("720") -> 720
            quality.contains("480") -> 480
            quality.contains("360") -> 360
            quality.contains("240") -> 240
            else -> quality.filter(Char::isDigit).toIntOrNull() ?: 0
        }
    }
}
