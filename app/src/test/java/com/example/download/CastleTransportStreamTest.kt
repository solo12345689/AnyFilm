package com.example.download

import com.example.data.castle.CastleAudio
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CastleTransportStreamTest {
    private fun packet(pid: Int, vararg payload: Int) = ByteArray(188) { 0xff.toByte() }.apply {
        this[0] = 0x47
        this[1] = (0x40 or (pid shr 8)).toByte()
        this[2] = pid.toByte()
        this[3] = 0x10
        payload.forEachIndexed { i, value -> this[i + 4] = value.toByte() }
    }

    @Test fun repeatedSwitchesKeepOnlyRequestedPayloadAndVideo() {
        // One program, one video PID and two untagged AAC PIDs in the same PMT.
        val pat = packet(0, 0, 0, 0xb0, 13, 0, 1, 0xc1, 0, 0, 0, 1, 0xe0, 32)
        val pmt = packet(32, 0, 2, 0xb0, 28, 0, 1, 0xc1, 0, 0, 0xe0, 33, 0xf0, 0,
            27, 0xe0, 33, 0xf0, 0, 15, 0xe0, 34, 0xf0, 0, 15, 0xe0, 35, 0xf0, 0)
        val video = packet(33, 1)
        val hindi = packet(34, 2)
        val english = packet(35, 3)
        val source = File.createTempFile("castle", ".ts")
        val result = File.createTempFile("filtered", ".ts")
        try {
            source.writeBytes(pat + pmt + video + hindi + english)
            for (index in listOf(0, 1, 0, 1)) {
                val audio = if (index == 0) CastleAudio("1018", "hi", 0, 2, false)
                    else CastleAudio("1003", "en", 1, 2, false)
                CastleTransportStream(audio).filter(source, result) { false }
                val bytes = result.readBytes()
                assertEquals(4 * 188, bytes.size)
                assertEquals(23, bytes[188 + 7].toInt())
                assertArrayEquals(video, bytes.copyOfRange(376, 564))
                assertArrayEquals(if (index == 0) hindi else english, bytes.copyOfRange(564, 752))
            }
        } finally {
            source.delete()
            result.delete()
        }
    }
}
