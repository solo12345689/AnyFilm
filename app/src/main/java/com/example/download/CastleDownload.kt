package com.example.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.example.data.castle.CastleAudio
import java.io.File
import java.net.URI
import java.nio.ByteBuffer

/** Keep the checkpoint file intact until the language-specific output is complete. */
internal fun finishCastleDownload(
    audio: CastleAudio, part: File, target: File, headers: Map<String, String>, cancelled: () -> Boolean
) {
    val output = File(part.path + ".filtered")
    val sidecar = File(part.path + ".audio")
    try {
        val external = audio.audioUrl
        if (external == null && part.inputStream().use { it.read() } == 0x47) {
            CastleTransportStream(audio).filter(part, output, cancelled)
        } else {
            if (external != null) {
                val fetcher = OkHttpFetcher(connectTimeoutMs = 15000, readTimeoutMs = 30000)
                if (URI(external).path.endsWith(".m3u8", true)) {
                    val playlist = requireNotNull(fetcher.get(external, headers).body).toString(Charsets.UTF_8)
                    val segments = HlsPlaylistParser.parseSegments(playlist).map { URI(external).resolve(it).toString() }
                    val result = HlsDownloadEngine(fetcher).download(external, segments, headers, sidecar,
                        false, cancelled, { false }, {})
                    check(result is HlsDownloadEngine.Result.Completed) { "Castle audio transfer failed" }
                } else {
                    fetcher.stream(external, headers) { response ->
                        check(response.code in 200..299)
                        sidecar.outputStream().use { requireNotNull(response.body).copyTo(it) }
                    }
                }
            }
            muxCastleAudio(part, sidecar.takeIf { external != null }, output, audio, cancelled)
        }
        check(!cancelled() && output.renameTo(target)) { "Could not save selected audio" }
        part.delete()
    } finally {
        output.delete()
        sidecar.delete()
        HlsCheckpointStore.delete(sidecar)
    }
}

private fun muxCastleAudio(video: File, sidecar: File?, output: File, audio: CastleAudio, cancelled: () -> Boolean) {
    val picture = MediaExtractor()
    val sound = if (sidecar == null) picture else MediaExtractor()
    try {
        picture.setDataSource(video.path)
        if (sidecar != null) sound.setDataSource(sidecar.path)
        fun MediaExtractor.tracks(prefix: String) = (0 until trackCount).filter {
            getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
        }
        val tracks = sound.tracks("audio/")
        val index = requireNotNull(audio.choose(tracks.map {
            sound.getTrackFormat(it).getString(MediaFormat.KEY_LANGUAGE)
        })) { "Selected Castle audio unavailable" }
        val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val sources = listOf(picture to picture.tracks("video/").first(), sound to tracks[index])
            val outputs = sources.associate { (source, track) ->
                source.selectTrack(track)
                (source to track) to muxer.addTrack(source.getTrackFormat(track))
            }
            muxer.start()
            val buffer = ByteBuffer.allocateDirect(8 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            val inputs = sources.map { it.first }.distinct()
            val starts = inputs.associateWith { it.sampleTime }
            val written = mutableSetOf<Int>()
            while (true) {
                check(!cancelled()) { "Cancelled" }
                val source = inputs.filter { it.sampleTrackIndex >= 0 }
                    .minByOrNull { it.sampleTime - starts.getValue(it) } ?: break
                val dest = outputs.getValue(source to source.sampleTrackIndex)
                buffer.clear()
                val size = source.readSampleData(buffer, 0)
                require(size in 1..buffer.capacity())
                val sync = source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                info.set(0, size, source.sampleTime - starts.getValue(source), if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(dest, buffer, info)
                written.add(dest)
                source.advance()
            }
            check(written.size == 2) { "Incomplete Castle media" }
            muxer.stop()
        } finally {
            muxer.release()
        }
    } finally {
        picture.release()
        if (sound !== picture) sound.release()
    }
}
