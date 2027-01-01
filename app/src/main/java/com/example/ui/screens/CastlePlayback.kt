package com.example.ui.screens

import androidx.compose.runtime.*
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import com.example.data.castle.CastleAudio
import com.example.data.castle.audioTag
import com.example.data.castle.castleHlsExtractor
import com.example.ui.viewmodel.MovieViewModel

internal fun castleMediaSource(
    item: MediaItem,
    audio: CastleAudio,
    data: DataSource.Factory,
    factory: MediaSource.Factory
): MediaSource {
    val url = requireNotNull(item.localConfiguration).uri
    val sidecar = audio.audioUrl
    if (sidecar != null) {
        val video = FilteringMediaSource(factory.createMediaSource(item),
            setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_TEXT, C.TRACK_TYPE_METADATA))
        val sound = FilteringMediaSource(factory.createMediaSource(MediaItem.fromUri(sidecar)), C.TRACK_TYPE_AUDIO)
        return MergingMediaSource(true, video, sound)
    }
    if (url.lastPathSegment?.endsWith(".m3u8", true) == true && !audio.individual) {
        return HlsMediaSource.Factory(data)
            .setAllowChunklessPreparation(false)
            .setExtractorFactory(castleHlsExtractor(audio))
            .createMediaSource(item)
    }
    return factory.createMediaSource(item)
}

/** Wait for Media3's selected group, including after applying an override, before unmuting. */
@Composable
internal fun bindCastleAudio(
    player: ExoPlayer, vm: MovieViewModel, audio: CastleAudio?, sourceTag: Any
) {
    if (audio == null) return
    DisposableEffect(player, sourceTag) {
        var reported = false
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (!events.containsAny(Player.EVENT_TRACKS_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                    player.currentMediaItem?.localConfiguration?.tag !== sourceTag) return
                val tracks = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                    .flatMap { group -> (0 until group.length).map { group to it } }
                val tags = tracks.map { (group, i) ->
                    val format = group.getTrackFormat(i)
                    audioTag(format.language) ?: audioTag(format.label)
                }
                val active = tracks.indexOfFirst { (group, i) -> group.isTrackSelected(i) }
                val wanted = if (active >= 0 && audio.language != null && tags[active] == audio.language) active
                    else audio.choose(tags) { i -> tracks[i].let { (group, index) -> group.isTrackSupported(index) } }
                val ready = wanted == active
                player.volume = if (ready) 1f else 0f
                if (wanted != null && !ready) {
                    val (group, index) = tracks[wanted]
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index)).build()
                    return
                }
                if (!reported && player.playbackState == Player.STATE_READY) {
                    reported = true
                    if (!ready) {
                        player.pause()
                        vm.isPlaying = false
                        vm.streamRefreshError = "Selected audio unavailable. Choose another language or quality."
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
}
