package com.example.download

import com.example.data.castle.CastleAudio
import java.io.File

/**
 * AnyFilm stores concatenated TS segments. Remove other audio PIDs from both the program
 * map and the packet stream so even players which always open the first track get this dub.
 * Reject ambiguous or fragmented maps rather than publishing a default-language file.
 */
internal class CastleTransportStream(private val audio: CastleAudio) {
    private val packet = ByteArray(188)
    private fun byte(i: Int) = packet[i].toInt() and 255
    private fun word(i: Int) = (byte(i) shl 8) or byte(i + 1)
    private fun pid(i: Int) = word(i) and 0x1fff
    private fun length(i: Int) = word(i) and 0xfff
    private var mapPid = -1
    private var selected = -1
    private var discarded = emptySet<Int>()

    fun filter(input: File, output: File, cancelled: () -> Boolean) {
        var found = false
        input.inputStream().buffered(65536).use { source ->
            output.outputStream().buffered(65536).use { sink ->
                var count = 0
                while (true) {
                    var n = source.read(packet)
                    if (n < 0) break
                    while (n < packet.size) {
                        val more = source.read(packet, n, packet.size - n)
                        require(more > 0) { "Truncated Castle segment" }
                        n += more
                    }
                    if (count++ % 4096 == 0) check(!cancelled()) { "Cancelled" }
                    require(byte(0) == 0x47) { "Invalid Castle transport stream" }
                    val id = pid(1)
                    if ((id == 0 || id == mapPid) && byte(1) and 64 != 0) {
                        val payload = if (byte(3) and 32 == 0) 4 else 5 + byte(4)
                        val section = payload + 1 + byte(payload)
                        val end = section + 3 + length(section + 1) - 4
                        require(end + 4 <= packet.size) { "Unsupported split program map" }
                        if (id == 0) {
                            val programs = (section + 8 until end step 4).filter { word(it) != 0 }
                            mapPid = pid(programs.single() + 2)
                        } else {
                            rewriteMap(section, end)
                        }
                    }
                    if (id == selected && byte(3) and 16 != 0) found = true
                    if (id !in discarded) sink.write(packet)
                }
            }
        }
        check(found) { "Selected Castle audio missing" }
    }

    private fun rewriteMap(start: Int, end: Int) {
        require(byte(start) == 2)
        val first = start + 12 + length(start + 10)
        val entries = mutableListOf<IntRange>()
        val languages = linkedMapOf<Int, String?>()
        var pos = first
        while (pos < end) {
            val next = pos + 5 + length(pos + 3)
            require(next <= end)
            entries.add(pos until next)
            var descriptor = pos + 5
            var language: String? = null
            var sound = byte(pos) in AUDIO_TYPES
            while (descriptor < next) {
                val size = byte(descriptor + 1)
                require(descriptor + size + 2 <= next)
                when (byte(descriptor)) {
                    10 -> if (size >= 3) language = String(packet, descriptor + 2, 3, Charsets.US_ASCII)
                    0x6a, 0x7a, 0x7b, 0x7c -> sound = true
                }
                descriptor += size + 2
            }
            if (sound) languages[pid(pos + 1)] = language
            pos = next
        }
        val index = requireNotNull(audio.choose(languages.values.toList())) { "Selected Castle audio unavailable" }
        selected = languages.keys.elementAt(index)
        discarded = languages.keys - selected
        if (discarded.isEmpty()) return
        require(pid(start + 8) !in discarded) { "Audio carries program clock" }
        var dest = first
        for (entry in entries) {
            if (pid(entry.first + 1) in discarded) continue
            packet.copyInto(packet, dest, entry.first, entry.last + 1)
            dest += entry.last + 1 - entry.first
        }
        val size = dest + 4 - start - 3
        packet[start + 1] = ((byte(start + 1) and 0xf0) or (size shr 8)).toByte()
        packet[start + 2] = size.toByte()
        // MPEG-2 PSI CRC, MSB first with no final inversion.
        var crc = -1
        for (i in start until dest) {
            crc = crc xor (byte(i) shl 24)
            repeat(8) { crc = (crc shl 1) xor (if (crc < 0) 0x04c11db7 else 0) }
        }
        repeat(4) { packet[dest++] = (crc ushr (24 - 8 * it)).toByte() }
        packet.fill(0xff.toByte(), dest, end + 4)
    }

    private companion object {
        val AUDIO_TYPES = setOf(3, 4, 15, 17, 0x81, 0x87, 0x8a, 0xac)
    }
}
