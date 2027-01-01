package com.example.data.castle

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.exoplayer.hls.BundledHlsMediaChunkExtractor
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader
import java.io.EOFException

/**
 * Media3's HLS TS mode groups PIDs by codec and the HLS wrapper accepts one audio
 * output per rendition. Read the program map by PID, like a downloaded .ts file,
 * and route the requested audio before the HLS wrapper drops the other outputs.
 */
internal fun castleHlsExtractor(audio: CastleAudio): HlsExtractorFactory {
    val fallback = DefaultHlsExtractorFactory()
    return HlsExtractorFactory { uri, format, captions, clock, headers, input, playerId ->
        val flags = DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM
        val readers = if (captions == null) DefaultTsPayloadReaderFactory(flags)
            else DefaultTsPayloadReaderFactory(flags or DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS, captions)
        val ts = TsExtractor(TsExtractor.MODE_SINGLE_PMT, clock, CastleReaders(audio, readers))
        input.resetPeekPosition()
        val transportStream = try { ts.sniff(input) } catch (_: EOFException) { false }
            finally { input.resetPeekPosition() }
        if (!transportStream) {
            fallback.createExtractor(uri, format, captions, clock, headers, input, playerId)
        } else {
            val chunk = BundledHlsMediaChunkExtractor(ts, format, clock)
            object : HlsMediaChunkExtractor by chunk {
                private var source: ExtractorInput? = null
                private lateinit var streaming: ExtractorInput

                override fun read(input: ExtractorInput): Boolean {
                    // HLS owns duration and seeking. Never let the progressive TS reader
                    // probe the end of a segment or rewind it to calculate duration.
                    if (source !== input) {
                        source = input
                        streaming = object : ForwardingExtractorInput(input) {
                            override fun getLength() = C.LENGTH_UNSET.toLong()
                        }
                    }
                    return chunk.read(streaming)
                }
            }
        }
    }
}

private class CastleReaders(
    private val audio: CastleAudio,
    private val delegate: TsPayloadReader.Factory
) : TsPayloadReader.Factory by delegate {
    private val languages = mutableListOf<String?>()

    override fun createPayloadReader(type: Int, info: TsPayloadReader.EsInfo): TsPayloadReader? {
        val reader = delegate.createPayloadReader(type, info) ?: return null
        when (type) {
            TsExtractor.TS_STREAM_TYPE_MPA, TsExtractor.TS_STREAM_TYPE_MPA_LSF,
            TsExtractor.TS_STREAM_TYPE_AAC_ADTS, TsExtractor.TS_STREAM_TYPE_AAC_LATM,
            TsExtractor.TS_STREAM_TYPE_AC3, TsExtractor.TS_STREAM_TYPE_E_AC3,
            TsExtractor.TS_STREAM_TYPE_AC4, TsExtractor.TS_STREAM_TYPE_DTS,
            TsExtractor.TS_STREAM_TYPE_HDMV_DTS, TsExtractor.TS_STREAM_TYPE_DTS_HD,
            TsExtractor.TS_STREAM_TYPE_DTS_UHD, TsExtractor.TS_STREAM_TYPE_MHAS -> Unit
            else -> return reader
        }
        val index = languages.size
        languages.add(info.language)
        return object : TsPayloadReader by reader {
            override fun init(clock: TimestampAdjuster, output: ExtractorOutput, ids: TsPayloadReader.TrackIdGenerator) {
                // All readers have been created in PMT order by the time init is called.
                if (languages.size == 1) return reader.init(clock, output, ids)
                val selected = audio.choose(languages)
                reader.init(clock, object : ExtractorOutput by output {
                    override fun track(id: Int, type: Int): TrackOutput {
                        if (type != C.TRACK_TYPE_AUDIO) return output.track(id, type)
                        if (index != selected) return DiscardingTrackOutput()
                        val target = output.track(id, type)
                        return object : TrackOutput by target {
                            override fun format(format: Format) {
                                // Preserve codec/channel data. An untagged PID was identified
                                // by its exact position in this episode's complete audio map.
                                target.format(if (audioTag(format.language) == null)
                                    format.buildUpon().setLanguage(audio.language).build() else format)
                            }
                        }
                    }
                }, ids)
            }
        }
    }
}
