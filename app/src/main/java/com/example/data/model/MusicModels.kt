package com.example.data.model

enum class MusicSource(val id: String, val displayName: String) {
    YTMUSIC("ytmusic", "Music"),
    JIOSAAVN("jiosaavn", "JioSaavn"),
    GAANA("gaana", "Gaana"),
    KARAMOE("karamoe", "Karaoke Mugen");

    companion object {
        fun fromId(id: String): MusicSource = entries.firstOrNull { it.id == id } ?: YTMUSIC
    }
}

data class MusicTrack(
    val id: String,
    val source: MusicSource,
    val title: String,
    val artist: String,
    val album: String = "",
    val artworkUrl: String = "",
    val durationSec: Long = 0L,
    val streamUrl: String? = null,
    val lyricsId: String? = null,
    val subtitleText: String? = null
)

data class MusicPlaylist(
    val id: String,
    val source: MusicSource,
    val title: String,
    val subtitle: String = "",
    val artworkUrl: String = "",
    val isAlbum: Boolean = false,
    val trackCount: Int = 0,
    val tracks: List<MusicTrack> = emptyList()
)

data class MusicHomeSection(
    val title: String,
    val items: List<MusicBrowseItem>
)

sealed class MusicBrowseItem {
    data class TrackItem(val track: MusicTrack) : MusicBrowseItem()
    data class PlaylistItem(val playlist: MusicPlaylist) : MusicBrowseItem()
}

data class LrcLine(
    val timeMs: Long,
    val text: String
)

data class MusicLyrics(
    val plainText: String = "",
    val syncedLines: List<LrcLine> = emptyList(),
    val sourceLabel: String = ""
)

data class MusicMoodCategory(
    val title: String,
    val colorArgb: Long,
    val browseId: String,
    val params: String
)
