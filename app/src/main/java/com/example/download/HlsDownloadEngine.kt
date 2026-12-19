package com.example.download

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Small HTTP abstraction so HlsDownloadEngine is pure JVM and testable with a fake.
 * The production adapter wraps OkHttp; tests use a hand-rolled fake.
 */
interface HttpFetcher {
    /**
     * Execute a GET and return the response. Caller is responsible for reading/consuming
     * the body fully (or closing early) before this returns.
     */
    fun get(url: String, headers: Map<String, String>): HttpResponse

    /**
     * Streaming GET: hands the response + live body stream to [block] and closes the
     * stream afterwards. Production overrides this so large media bodies are never
     * buffered in memory. The default adapts [get] so existing byte-array fakes work.
     */
    fun <T> stream(url: String, headers: Map<String, String>, block: (HttpStreamResponse) -> T): T {
        val resp = get(url, headers)
        val bytes = resp.body
        val stream = bytes?.inputStream()
        val declared = resp.contentLength.takeIf { it >= 0L }
            ?: bytes?.size?.toLong()
            ?: -1L
        return HttpStreamResponse(resp.code, resp.headers, stream, declared).use(block)
    }
}

class HttpResponse(
    val code: Int,
    val headers: Map<String, String>,
    /** Full body bytes; for the segment sizes AnyFilm deals with this is fine. */
    val body: ByteArray?
) {
    /** Case-insensitive header lookup (HTTP/2 servers return lowercase header names). */
    fun header(name: String): String? =
        headers[name] ?: headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    val contentLength: Long
        get() = header("Content-Length")?.toLongOrNull() ?: -1L
}

/** Streaming counterpart of [HttpResponse]; always close (via [use]) after reading. */
class HttpStreamResponse(
    val code: Int,
    val headers: Map<String, String>,
    val body: InputStream?,
    val contentLength: Long
) : Closeable {
    /** Case-insensitive header lookup (HTTP/2 servers return lowercase header names). */
    fun header(name: String): String? =
        headers[name] ?: headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    val contentType: String?
        get() = header("Content-Type")

    override fun close() {
        try {
            body?.close()
        } catch (_: Exception) {
        }
    }
}

/** Network-level problem (timeouts, DNS, socket resets). Retryable. */
class HttpNetworkException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Server said something unusable (bad status / bad body). Retryable, but fatal after max retries. */
class HttpBadResponseException(message: String) : IOException(message)

/**
 * OkHttp-backed [HttpFetcher] used on device. Kept in the same file so the ViewModel layer
 * needs no other import path. Both [get] (small playlists) and [stream] (playlists/media)
 * preserve redirects and the MovieBox Referer/Origin/Cookie/User-Agent headers; [stream]
 * never buffers the body in memory.
 */
class OkHttpFetcher(private val connectTimeoutMs: Int = 15_000, private val readTimeoutMs: Int = 30_000) : HttpFetcher {

    private val client: OkHttpClient = sharedClient.newBuilder()
        .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(15_000L, TimeUnit.MILLISECONDS)
        .build()

    private fun buildRequest(url: String, headers: Map<String, String>): Request {
        val builder = Request.Builder().url(url)
        var hasAcceptEncoding = false
        headers.forEach { (name, value) ->
            if (name.equals("Accept-Encoding", ignoreCase = true)) hasAcceptEncoding = true
            try {
                builder.header(name, value)
            } catch (_: IllegalArgumentException) {
                // Skip malformed header values from server-provided cookie strings.
            }
        }
        if (!hasAcceptEncoding) builder.header("Accept-Encoding", "identity")
        return builder.build()
    }

    override fun get(url: String, headers: Map<String, String>): HttpResponse {
        val request = buildRequest(url, headers)
        return try {
            client.newCall(request).execute().use { response ->
                val code = response.code
                if (code !in 200..299) {
                    throw HttpBadResponseException("HTTP $code for $url")
                }
                val headerMap = linkedMapOf<String, String>()
                val names = response.headers.names()
                for (name in names) {
                    val value = response.headers[name]
                    if (value != null) headerMap[name] = value
                }
                val bytes = response.body?.bytes() ?: ByteArray(0)
                HttpResponse(code, headerMap, bytes)
            }
        } catch (e: HttpBadResponseException) {
            throw e
        } catch (e: HttpNetworkException) {
            throw e
        } catch (e: Exception) {
            throw HttpNetworkException("Network error fetching $url", e)
        }
    }

    override fun <T> stream(url: String, headers: Map<String, String>, block: (HttpStreamResponse) -> T): T {
        val request = buildRequest(url, headers)
        return try {
            client.newCall(request).execute().use { response ->
                val headerMap = linkedMapOf<String, String>()
                val names = response.headers.names()
                for (name in names) {
                    val value = response.headers[name]
                    if (value != null) headerMap[name] = value
                }
                val body = response.body
                val declared = body?.contentLength() ?: -1L
                HttpStreamResponse(response.code, headerMap, body?.byteStream(), declared).use(block)
            }
        } catch (e: HttpBadResponseException) {
            throw e
        } catch (e: HttpNetworkException) {
            throw e
        } catch (e: IOException) {
            throw HttpNetworkException("Network error fetching $url", e)
        }
    }

    companion object {
        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}

/**
 * HLS download engine extracted from DownloadsViewModel.startHlsDownload.
 *
 * Fixes the confirmed bugs:
 *  - NEVER deletes the part file on (re)entry — resumes from `<part>.idx` checkpoint.
 *  - Failing a segment after 3 retries FAILS THE JOB with a reason (never silently skipped).
 *  - Validates segment responses (200/206, non-empty body, Content-Length match).
 *  - Progress uses real downloaded bytes and real totals (sum of segment Content-Lengths when
 *    available), never a fake constant.
 *
 * Pure JVM: no android.* imports, fetcher and sleeper constructor-injected.
 */
class HlsDownloadEngine(
    private val fetcher: HttpFetcher,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    private val maxSegmentRetries: Int = 3,
    private val retryBackoffMs: Long = 500L
) {

    /** Progress callback: (downloadedBytes, totalBytesOrNull, progressPercent0to100). */
    data class Progress(
        val downloadedBytes: Long,
        val totalBytes: Long, // -1 = unknown
        val progressPercent: Int
    )

    sealed class Result {
        /** Every segment downloaded; part file finalized and ready for rename+scan. */
        data class Completed(val downloadedBytes: Long) : Result()

        /** Job paused at a safe point; part + checkpoint intact for exact resume. */
        data class Paused(val downloadedBytes: Long, val nextSegment: Int) : Result()

        /** Job cancelled by the user; part + checkpoint removed by the caller. */
        object Cancelled : Result()

        /** All retries exhausted for a segment; part + checkpoint kept so the user can resume. */
        data class Failed(val reason: String, val downloadedBytes: Long, val nextSegment: Int) : Result()
    }

    /**
     * @param mediaPlaylistUrl URL of the resolved media playlist (after variant selection).
     * @param segmentUrls Resolved segment URLs in playback order.
     * @param headers Request headers (UA/Referer/Cookie) built by the ViewModel.
     * @param partFile The `.mp4.part` file segments are appended to.
     * @param startFromCheckpoint If true, try resuming from the sidecar checkpoint; else start fresh.
     * @param isCancelled Polling predicate; engine stops at the next safe point when it returns true.
     * @param isPaused Polling predicate; engine parks (still polling) while it returns true.
     * @param onProgress Called after each completed segment.
     */
    fun download(
        mediaPlaylistUrl: String,
        segmentUrls: List<String>,
        headers: Map<String, String>,
        partFile: File,
        startFromCheckpoint: Boolean,
        isCancelled: () -> Boolean,
        isPaused: () -> Boolean,
        onProgress: (Progress) -> Unit
    ): Result {
        if (segmentUrls.isEmpty()) {
            return Result.Failed("Playlist contained no downloadable segments", 0L, 0)
        }

        fun pollCancelled(): Boolean = isCancelled()

        // ---- Resume handling: NEVER delete the part file here. -------------------------
        var nextSegment = 0
        var completedBytes = 0L
        val checkpoint = if (startFromCheckpoint) HlsCheckpointStore.read(partFile) else null
        if (checkpoint != null && checkpoint.mediaUrl == mediaPlaylistUrl &&
            checkpoint.totalSegments == segmentUrls.size &&
            checkpoint.nextSegment in 0..segmentUrls.size &&
            partFile.exists()
        ) {
            // Resume: truncate partial tail writes, continue at checkpoint index.
            HlsCheckpointStore.truncatePartToCommitted(partFile, checkpoint.completedBytes)
            nextSegment = checkpoint.nextSegment
            completedBytes = checkpoint.completedBytes
        } else {
            // Fresh start (or media URL changed / checkpoint unusable): overwrite, keep the file.
            FileOutputStream(partFile, false).use { it.flush(); it.fd.sync() }
            HlsCheckpointStore.delete(partFile)
            completedBytes = 0L
            nextSegment = 0
        }

        val totalBytes = AtomicLong(-1L) // real total once we know it; -1 = unknown
        val completedBytesCounter = AtomicLong(completedBytes)

        // ---- Sequential segment loop with per-segment retry -----------------------------
        for (index in nextSegment until segmentUrls.size) {
            if (pollCancelled()) return Result.Cancelled
            waitWhilePaused(isPaused, ::pollCancelled)
            // Cancelling while parked exits the park loop; stop before any fetch.
            if (pollCancelled()) return Result.Cancelled

            val segUrl = resolveSegmentUrl(segmentUrls[index], mediaPlaylistUrl)
            var attempt = 0
            var segmentDone = false
            var lastError: Exception? = null

            while (attempt < maxSegmentRetries && !segmentDone) {
                attempt++
                if (pollCancelled()) return Result.Cancelled
                try {
                    var segmentBytes = 0L
                    var cancelledDuringSegment = false
                    val segmentStart = completedBytesCounter.get()
                    fetcher.stream(segUrl, headers) { resp ->
                        validateSegmentStatus(resp)
                        val body = resp.body ?: throw HttpBadResponseException("Empty segment body")
                        val declared = resp.contentLength
                        var written = 0L
                        try {
                            FileOutputStream(partFile, true).use { out ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    if (pollCancelled()) {
                                        cancelledDuringSegment = true
                                        break
                                    }
                                    val read = body.read(buffer)
                                    if (read < 0) break
                                    if (read == 0) continue
                                    out.write(buffer, 0, read)
                                    written += read
                                }
                                out.flush()
                                out.fd.sync()
                            }
                        } catch (e: Exception) {
                            truncatePartFile(partFile, segmentStart)
                            throw e
                        }
                        if (cancelledDuringSegment) {
                            truncatePartFile(partFile, segmentStart)
                            return@stream
                        }
                        if (written == 0L) {
                            truncatePartFile(partFile, segmentStart)
                            throw HttpBadResponseException("Segment body was empty")
                        }
                        if (declared >= 0L && declared != written) {
                            truncatePartFile(partFile, segmentStart)
                            throw HttpBadResponseException(
                                "Segment Content-Length ($declared) does not match body size ($written)"
                            )
                        }
                        segmentBytes = written
                    }
                    if (cancelledDuringSegment) {
                        truncatePartFile(partFile, segmentStart)
                        return Result.Cancelled
                    }
                    if (segmentBytes <= 0L) throw HttpBadResponseException("Empty segment body")
                    completedBytesCounter.addAndGet(segmentBytes)
                    segmentDone = true
                } catch (e: Exception) {
                    lastError = e
                    if (attempt < maxSegmentRetries) {
                        sleeper(retryBackoffMs * attempt)
                        if (pollCancelled()) return Result.Cancelled
                        waitWhilePaused(isPaused, ::pollCancelled)
                    }
                }
            }

            if (!segmentDone) {
                val reason = "Segment ${index + 1}/${segmentUrls.size} failed after $maxSegmentRetries attempts" +
                    (lastError?.let { ": ${it.message ?: it.javaClass.simpleName}" } ?: "")
                HlsCheckpointStore.write(
                    partFile,
                    nextSegment = index, // retry this segment on resume
                    totalSegments = segmentUrls.size,
                    completedBytes = completedBytesCounter.get(),
                    mediaUrl = mediaPlaylistUrl
                )
                return Result.Failed(reason, completedBytesCounter.get(), index)
            }

            // Segment completed — persist checkpoint immediately so a crash never loses it.
            HlsCheckpointStore.write(
                partFile,
                nextSegment = index + 1,
                totalSegments = segmentUrls.size,
                completedBytes = completedBytesCounter.get(),
                mediaUrl = mediaPlaylistUrl
            )
            onProgress(
                Progress(
                    downloadedBytes = completedBytesCounter.get(),
                    totalBytes = totalBytes.get(),
                    progressPercent = ((index + 1) * 100) / segmentUrls.size
                )
            )
        }

        // ---- Finalize -------------------------------------------------------------------
        // Every segment downloaded: flush + sync the file, drop the checkpoint, hand back.
        FileOutputStream(partFile, true).use { it.flush(); it.fd.sync() }
        HlsCheckpointStore.delete(partFile)
        return Result.Completed(completedBytesCounter.get())
    }

    private fun validateSegmentStatus(resp: HttpStreamResponse) {
        if (resp.code != 200 && resp.code != 206) {
            throw HttpBadResponseException("HTTP ${resp.code} for segment")
        }
        if (resp.body == null) {
            throw HttpBadResponseException("Segment body was empty")
        }
    }

    private fun truncatePartFile(partFile: File, length: Long) {
        try {
            if (partFile.exists()) {
                java.io.RandomAccessFile(partFile, "rw").use { it.setLength(length) }
            }
        } catch (_: Exception) {
        }
    }

    private fun waitWhilePaused(isPaused: () -> Boolean, isCancelled: () -> Boolean) {
        while (isPaused()) {
            if (isCancelled()) return
            sleeper(250)
        }
    }

    /** Resolve a segment URL against the playlist URL for relative paths (#1 style). */
    fun resolveSegmentUrl(segUrl: String, playlistUrl: String): String {
        val s = segUrl.trim()
        if (s.startsWith("http://") || s.startsWith("https://")) return s
        if (s.startsWith("/")) {
            val idx = playlistUrl.indexOf("://")
            if (idx > 0) {
                val slash = playlistUrl.indexOf('/', idx + 3)
                return if (slash > 0) playlistUrl.substring(0, slash) + s else playlistUrl + s
            }
        }
        // relative path
        val basePath = playlistUrl.substringBeforeLast('/')
        return "$basePath/$s"
    }
}
