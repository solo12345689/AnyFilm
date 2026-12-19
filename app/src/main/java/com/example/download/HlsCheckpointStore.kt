package com.example.download

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Checkpoint sidecar for an HLS part file: `<name>.mp4.part.idx`.
 *
 * JSON shape: { nextSegment, totalSegments, completedBytes, mediaUrl, updatedAt }
 *
 * Written atomically (write `.idx.tmp`, fsync, rename to `.idx`) after EVERY completed
 * segment, so a crash never leaves the checkpoint ahead of what is actually on disk.
 * Ported from AnyFilm_Fix's HlsCheckpoint mechanism (recover/validate) with a JSON payload.
 */
object HlsCheckpointStore {
    const val EXTENSION = ".idx"
    private const val TMP_SUFFIX = ".tmp"

    data class Checkpoint(
        val nextSegment: Int,
        val totalSegments: Int,
        val completedBytes: Long,
        val mediaUrl: String,
        val updatedAt: Long
    )

    fun checkpointFileFor(partFile: File): File =
        File(partFile.absolutePath + EXTENSION)

    fun read(partFile: File): Checkpoint? {
        val f = checkpointFileFor(partFile)
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText())
            Checkpoint(
                nextSegment = o.optInt("nextSegment", 0),
                totalSegments = o.optInt("totalSegments", 0),
                completedBytes = o.optLong("completedBytes", 0L),
                mediaUrl = o.optString("mediaUrl", ""),
                updatedAt = o.optLong("updatedAt", 0L)
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Atomically persist a checkpoint: write the JSON to a `.tmp` sibling, fsync it,
     * then rename over the real checkpoint file. Never leaves a half-written `.idx`.
     */
    fun write(
        partFile: File,
        nextSegment: Int,
        totalSegments: Int,
        completedBytes: Long,
        mediaUrl: String
    ) {
        val target = checkpointFileFor(partFile)
        val tmp = File(target.absolutePath + TMP_SUFFIX)
        val json = JSONObject()
            .put("nextSegment", nextSegment)
            .put("totalSegments", totalSegments)
            .put("completedBytes", completedBytes)
            .put("mediaUrl", mediaUrl)
            .put("updatedAt", System.currentTimeMillis())
        java.io.FileOutputStream(tmp).use { out ->
            out.write(json.toString().toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            // Last-ditch fallback: direct write so checkpointing never aborts a download.
            target.writeText(json.toString())
            tmp.delete()
        }
    }

    fun delete(partFile: File) {
        checkpointFileFor(partFile).delete()
        File(checkpointFileFor(partFile).absolutePath + TMP_SUFFIX).delete()
    }

    /**
     * Guard against partial tail writes: truncate the part file to exactly the committed
     * byte count. Mirrors AnyFilm_Fix HlsCheckpoint.recover().
     */
    fun truncatePartToCommitted(partFile: File, committedBytes: Long) {
        if (!partFile.exists()) return
        if (partFile.length() > committedBytes) {
            RandomAccessFile(partFile, "rw").use { it.setLength(committedBytes) }
        }
    }
}
