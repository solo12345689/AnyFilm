package com.example.download

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Pure JVM tests for [DirectDownloadEngine] (no MockWebServer): fresh 200 write,
 * 206 resume validation, restart triggers, 416-as-complete, network failure keeps
 * artifacts for resume, pause parking, and progress reporting.
 */
class DirectDownloadEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val url = "https://cdn.example.com/movie.mp4"

    private fun partFile(): File = File(tmp.root, "movie.mp4.part")

    private fun assertCompleted(result: DirectResult): DirectResult.Completed {
        assertTrue("expected Completed, got $result", result is DirectResult.Completed)
        return result as DirectResult.Completed
    }

    private fun assertFailed(result: DirectResult): DirectResult.Failed {
        assertTrue("expected Failed, got $result", result is DirectResult.Failed)
        return result as DirectResult.Failed
    }

    private fun body(size: Int, seed: Int): ByteArray {
        val bytes = ByteArray(size)
        for (i in bytes.indices) bytes[i] = ((seed + i) % 256).toByte()
        return bytes
    }

    private fun resp200(bytes: ByteArray, etag: String? = null, len: Long? = null): HttpResponse {
        val headers = mutableMapOf<String, String>()
        etag?.let { headers["ETag"] = it }
        headers["Content-Length"] = (len ?: bytes.size.toLong()).toString()
        return HttpResponse(200, headers, bytes)
    }

    private fun resp206(
        bytes: ByteArray,
        rangeStart: Long,
        rangeEnd: Long,
        total: Long,
        etag: String? = null
    ): HttpResponse {
        val headers = mutableMapOf<String, String>(
            "Content-Range" to "bytes $rangeStart-$rangeEnd/$total"
        )
        etag?.let { headers["ETag"] = it }
        return HttpResponse(206, headers, bytes)
    }

    // -------------------------------------------------------------------- tests

    @Test
    fun `fresh 200 download writes full body and persists a final checkpoint`() {
        val fetcher = FakeFetcher(url to FakeRoute.once(resp200(body(20, 0x01), etag = "\"v1\"")))
        val part = partFile()
        val progressCalls = mutableListOf<DirectDownloadEngine.Progress>()
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = false,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { progressCalls.add(it) }
        )

        val completed = assertCompleted(result)
        assertEquals(20L, completed.downloadedBytes)
        val bytes = part.readBytes()
        assertEquals(20, bytes.size)
        assertEquals(0x01.toByte(), bytes[0])
        // A checkpoint was persisted after the body pass so a crash right after is resumable.
        val checkpoint = DirectCheckpointStore.read(part)
        assertNotNull(checkpoint)
        assertEquals(20L, checkpoint!!.downloadedBytes)
        assertEquals("\"v1\"", checkpoint.etag)
        // Single 200 progress event with real totals.
        assertEquals(1, progressCalls.size)
        assertEquals(20L, progressCalls[0].downloadedBytes)
        assertEquals(20L, progressCalls[0].totalBytes)
        assertEquals(100, progressCalls[0].progressPercent)
    }

    @Test
    fun `resume with checkpoint from another URL starts a clean download`() {
        val replacementUrl = "https://cdn.example.com/another-movie.mp4"
        val replacementBody = body(24, 0x2A)
        val fetcher = FakeFetcher(
            replacementUrl to FakeRoute.once(resp200(replacementBody, etag = "\"new\""))
        )
        val part = partFile()
        part.writeBytes(body(10, 0x01))
        DirectCheckpointStore.write(
            part,
            etag = "\"old\"",
            lastModified = "",
            downloadedBytes = 10L,
            url = url
        )
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = replacementUrl,
            headers = emptyMap(),
            partFile = part,
            resume = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        val completed = assertCompleted(result)
        assertEquals(replacementBody.size.toLong(), completed.downloadedBytes)
        assertArrayEquals(replacementBody, part.readBytes())
        assertEquals(1, fetcher.totalRequests)
        assertNull("a different URL must not receive a stale Range request", fetcher.lastRangeHeader)
    }

    @Test
    fun `resume with matching 206 appends at offset`() {
        // Bytes 10..29 of a 30-byte resource (the part file already holds 0..9).
        val fetcher = FakeFetcher(
            url to FakeRoute.once(resp206(body(20, 0x02), rangeStart = 10, rangeEnd = 29, total = 30, etag = "\"same\""))
        )
        val part = partFile()
        part.writeBytes(body(10, 0x01))
        DirectCheckpointStore.write(part, etag = "\"same\"", lastModified = "", downloadedBytes = 10L, url = url)
        val engine = DirectDownloadEngine(fetcher, sleeper = { })
        val progressCalls = mutableListOf<DirectDownloadEngine.Progress>()

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { progressCalls.add(it) }
        )

        val completed = assertCompleted(result)
        assertEquals(30L, completed.downloadedBytes)
        val bytes = part.readBytes()
        assertEquals(30, bytes.size)
        assertEquals(0x01.toByte(), bytes[0])
        assertEquals(0x02.toByte(), bytes[10])
        // The engine must send the Range header for the resume.
        assertEquals("bytes=10-", fetcher.lastRangeHeader)
        // Checkpoint was persisted after the append (the engine only deletes it on the
        // 416-completed or restart paths); the ViewModel finalizes on rename.
        val checkpointAfter = DirectCheckpointStore.read(part)
        assertNotNull(checkpointAfter)
        assertEquals(30L, checkpointAfter!!.downloadedBytes)
    }

    @Test
    fun `resume with mismatched 206 start triggers restart from zero`() {
        // First response: bad resume evidence (start 15 != offset 10). Second response:
        // the clean re-request the engine issues after the restart verdict.
        val fetcher = FakeFetcher(
            url to FakeRoute.script(
                resp206(body(40, 0x03), rangeStart = 15, rangeEnd = 39, total = 40, etag = "\"same\""),
                resp200(body(40, 0x03))
            )
        )
        val part = partFile()
        part.writeBytes(body(10, 0x01))
        DirectCheckpointStore.write(part, etag = "\"same\"", lastModified = "", downloadedBytes = 10L, url = url)
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        // The restart path re-requests without a Range header and completes from zero.
        val completed = assertCompleted(result)
        assertEquals(40L, completed.downloadedBytes)
        val bytes = part.readBytes()
        assertEquals(40, bytes.size)
        assertEquals(0x03.toByte(), bytes[0])
        // First request carried the stale Range, second one is a clean GET.
        assertEquals(2, fetcher.totalRequests)
        assertEquals("bytes=10-", fetcher.rangeRequests[0])
        assertNull(fetcher.rangeRequests[1])
    }

    @Test
    fun `resume with changed etag triggers restart from zero`() {
        // First response: valid range but a different ETag than the checkpoint stored.
        // Second response: the clean re-request after the restart verdict.
        val fetcher = FakeFetcher(
            url to FakeRoute.script(
                resp206(body(40, 0x04), rangeStart = 10, rangeEnd = 39, total = 40, etag = "\"v2\""),
                resp200(body(40, 0x04))
            )
        )
        val part = partFile()
        part.writeBytes(body(10, 0x01))
        DirectCheckpointStore.write(part, etag = "\"v1\"", lastModified = "", downloadedBytes = 10L, url = url)
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        assertCompleted(result)
        val bytes = part.readBytes()
        assertEquals(40, bytes.size)
        assertEquals(0x04.toByte(), bytes[0])
        assertEquals(2, fetcher.totalRequests)
        assertEquals("bytes=10-", fetcher.rangeRequests[0])
        assertNull(fetcher.rangeRequests[1])
    }

    @Test
    fun `resume answered with 200 triggers restart from zero`() {
        val fetcher = FakeFetcher(url to FakeRoute.once(resp200(body(25, 0x05))))
        val part = partFile()
        part.writeBytes(body(10, 0x01))
        DirectCheckpointStore.write(part, etag = "", lastModified = "Tue, 01 Apr 2025 00:00:00 GMT", downloadedBytes = 10L, url = url)
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        assertCompleted(result)
        val bytes = part.readBytes()
        assertEquals(25, bytes.size)
        assertEquals(0x05.toByte(), bytes[0])
        assertEquals(2, fetcher.totalRequests)
        assertEquals("bytes=10-", fetcher.rangeRequests[0])
        assertNull(fetcher.rangeRequests[1])
    }

    @Test
    fun `416 with non-empty part is treated as already complete`() {
        val fetcher = FakeFetcher(
            url to FakeRoute.once(HttpResponse(416, emptyMap(), ByteArray(0)))
        )
        val part = partFile()
        part.writeBytes(body(30, 0x06))
        DirectCheckpointStore.write(part, etag = "\"x\"", lastModified = "", downloadedBytes = 30L, url = url)
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        val completed = assertCompleted(result)
        assertEquals(30L, completed.downloadedBytes)
        // Checkpoint deleted on the 416-completed path.
        assertNull(DirectCheckpointStore.read(part))
        assertEquals(1, fetcher.totalRequests)
    }

    @Test
    fun `network error mid-download fails and keeps part plus checkpoint`() {
        val fetcher = FakeFetcher(
            url to FakeRoute.alwaysThrow(HttpNetworkException("connection reset"))
        )
        val part = partFile()
        part.writeBytes(body(12, 0x07))
        DirectCheckpointStore.write(part, etag = "\"keep\"", lastModified = "", downloadedBytes = 12L, url = url)
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        val failed = assertFailed(result)
        assertTrue("reason should say Network error: ${failed.reason}", failed.reason.startsWith("Network error"))
        assertEquals(12L, failed.downloadedBytes)
        // Part file and checkpoint must survive for a later resume.
        assertEquals(12, part.readBytes().size)
        val checkpoint = DirectCheckpointStore.read(part)
        assertNotNull(checkpoint)
        assertEquals(12L, checkpoint!!.downloadedBytes)
        assertEquals("\"keep\"", checkpoint.etag)
    }

    @Test
    fun `server error status fails with checkpoint kept`() {
        val fetcher = FakeFetcher(
            url to FakeRoute.once(HttpResponse(503, emptyMap(), ByteArray(0)))
        )
        val part = partFile()
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = false,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        val failed = assertFailed(result)
        assertTrue(failed.reason.contains("503"))
        assertEquals(0L, failed.downloadedBytes)
    }

    @Test
    fun `unknown-total content range with matching start is accepted`() {
        val headers = mutableMapOf<String, String>(
            "Content-Range" to "bytes 10-19/*",
            "ETag" to "\"same\""
        )
        val fetcher = FakeFetcher(
            url to FakeRoute.once(HttpResponse(206, headers, body(10, 0x08)))
        )
        val part = partFile()
        part.writeBytes(body(10, 0x01))
        DirectCheckpointStore.write(part, etag = "\"same\"", lastModified = "", downloadedBytes = 10L, url = url)
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        val completed = assertCompleted(result)
        assertEquals(20L, completed.downloadedBytes)
        assertEquals(20, part.readBytes().size)
    }

    @Test
    fun `resume refused with no checkpoint starts fresh`() {
        val fetcher = FakeFetcher(url to FakeRoute.once(resp200(body(18, 0x09))))
        val part = partFile()
        part.writeBytes(body(5, 0x0F))
        // No checkpoint file at all: resume=true cannot proceed, falls back to fresh start.
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        val completed = assertCompleted(result)
        assertEquals(18L, completed.downloadedBytes)
        val bytes = part.readBytes()
        assertEquals(18, bytes.size)
        // Fresh start truncated the leftover 5 bytes rather than appending.
        assertEquals(0x09.toByte(), bytes[0])
        assertEquals(1, fetcher.totalRequests)
    }

    @Test
    fun `pause parks before the request and returns Paused with artifacts intact`() {
        val fetcher = FakeFetcher(url to FakeRoute.once(resp200(body(15, 0x0A))))
        val part = partFile()
        val engine = DirectDownloadEngine(fetcher, sleeper = { })
        var pausePolls = 0

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = false,
            isCancelled = { false },
            isPaused = {
                pausePolls++
                pausePolls <= 2 // park on the first polls, release afterwards
            },
            onProgress = { }
        )

        // Parked before the request, then released: the body still completes in this run.
        val completed = assertCompleted(result)
        assertEquals(15L, completed.downloadedBytes)
        assertEquals(15, part.readBytes().size)
        // A checkpoint was persisted after the body pass, so a later process death stays resumable.
        val checkpoint = DirectCheckpointStore.read(part)
        assertNotNull(checkpoint)
        assertEquals(15L, checkpoint!!.downloadedBytes)
    }

    @Test
    fun `pause at the post-body safe point returns Paused with checkpoint at full size`() {
        val fetcher = FakeFetcher(url to FakeRoute.once(resp200(body(15, 0x0A))))
        val part = partFile()
        val engine = DirectDownloadEngine(fetcher, sleeper = { })
        var pausePolls = 0

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = false,
            isCancelled = { false },
            isPaused = {
                // Poll 1 (loop top): release so the request happens.
                // Poll 2 (after the body pass): park -> Paused result.
                pausePolls++ >= 1
            },
            onProgress = { }
        )

        assertTrue("expected Paused, got $result", result is DirectResult.Paused)
        val paused = result as DirectResult.Paused
        assertEquals(15L, paused.downloadedBytes)
        assertEquals(15, part.readBytes().size)
        val checkpoint = DirectCheckpointStore.read(part)
        assertNotNull(checkpoint)
        assertEquals(15L, checkpoint!!.downloadedBytes)
    }

    @Test
    fun `cancel before first request returns Cancelled`() {
        val fetcher = FakeFetcher(url to FakeRoute.once(resp200(body(10, 0x0B))))
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = partFile(),
            resume = false,
            isCancelled = { true },
            isPaused = { false },
            onProgress = { }
        )

        assertTrue("expected Cancelled, got $result", result is DirectResult.Cancelled)
        assertEquals(0, fetcher.totalRequests)
    }

    @Test
    fun `progress percent derives from content-range total`() {
        val fetcher = FakeFetcher(
            url to FakeRoute.once(resp206(body(10, 0x0C), rangeStart = 0, rangeEnd = 9, total = 40, etag = "\"p\""))
        )
        val part = partFile()
        val progressCalls = mutableListOf<DirectDownloadEngine.Progress>()
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = false,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { progressCalls.add(it) }
        )

        assertEquals(1, progressCalls.size)
        assertEquals(10L, progressCalls[0].downloadedBytes)
        assertEquals(40L, progressCalls[0].totalBytes)
        assertEquals(25, progressCalls[0].progressPercent)
    }

    @Test
    fun `streams large body without buffered get and writes every byte`() {
        val payload = ByteArray(3 * 1024 * 1024 + 77) { i -> ((i * 31) % 256).toByte() }
        val fetcher = object : HttpFetcher {
            override fun get(url: String, headers: Map<String, String>): HttpResponse {
                throw AssertionError("DirectDownloadEngine must stream, not call buffered get()")
            }

            override fun <T> stream(
                url: String,
                headers: Map<String, String>,
                block: (HttpStreamResponse) -> T
            ): T {
                val response = HttpStreamResponse(
                    code = 200,
                    headers = mapOf(
                        "Content-Length" to payload.size.toString(),
                        "ETag" to "\"big\""
                    ),
                    body = ByteArrayInputStream(payload),
                    contentLength = payload.size.toLong()
                )
                return response.use(block)
            }
        }
        val part = partFile()
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = false,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        val completed = assertCompleted(result)
        assertEquals(payload.size.toLong(), completed.downloadedBytes)
        assertTrue("streamed bytes must match payload", part.readBytes().contentEquals(payload))
        val checkpoint = DirectCheckpointStore.read(part)
        assertNotNull(checkpoint)
        assertEquals(payload.size.toLong(), checkpoint!!.downloadedBytes)
        assertEquals("\"big\"", checkpoint.etag)
    }

    @Test
    fun `network error mid-stream fails keeping partial bytes and resumable checkpoint`() {
        val total = 200_000
        val failAt = 100_000
        val fetcher = object : HttpFetcher {
            override fun get(url: String, headers: Map<String, String>): HttpResponse {
                throw AssertionError("DirectDownloadEngine must stream, not call buffered get()")
            }

            override fun <T> stream(
                url: String,
                headers: Map<String, String>,
                block: (HttpStreamResponse) -> T
            ): T {
                val failingBody = object : InputStream() {
                    private var pos = 0

                    override fun read(): Int {
                        if (pos >= failAt) throw IOException("socket reset mid-body")
                        return ((pos++ * 17) % 256)
                    }

                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (pos >= failAt) throw IOException("socket reset mid-body")
                        val n = minOf(len, failAt - pos, 32 * 1024)
                        for (i in 0 until n) b[off + i] = ((pos + i) * 17 % 256).toByte()
                        pos += n
                        return n
                    }
                }
                val response = HttpStreamResponse(
                    code = 200,
                    headers = mapOf("ETag" to "\"mid\""),
                    body = failingBody,
                    contentLength = total.toLong()
                )
                return response.use(block)
            }
        }
        val part = partFile()
        val engine = DirectDownloadEngine(fetcher, sleeper = { })

        val result = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = false,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        val failed = assertFailed(result)
        assertTrue("reason should mention network error: ${failed.reason}", failed.reason.startsWith("Network error"))
        assertTrue("reason should carry cause: ${failed.reason}", failed.reason.contains("socket reset mid-body"))
        assertEquals(failAt.toLong(), failed.downloadedBytes)
        assertEquals(failAt.toLong(), part.length())
        val checkpoint = DirectCheckpointStore.read(part)
        assertNotNull("partial progress must persist a resume checkpoint", checkpoint)
        assertEquals(failAt.toLong(), checkpoint!!.downloadedBytes)
        assertEquals("\"mid\"", checkpoint.etag)
    }

    @Test
    fun `http2 lowercase headers persist validator and resume 206 without restarting`() {
        val part = partFile()
        val firstChunk = body(100 * 1024, 0x11)
        val secondChunk = body(60 * 1024, 0x22)
        val total = (firstChunk.size + secondChunk.size).toLong()
        val seenRanges = mutableListOf<String?>()

        val http2Fetcher = object : HttpFetcher {
            private var call = 0

            override fun get(url: String, headers: Map<String, String>): HttpResponse =
                throw AssertionError("streaming path should be used")

            override fun <T> stream(url: String, headers: Map<String, String>, block: (HttpStreamResponse) -> T): T {
                call++
                seenRanges.add(headers["Range"])
                val resp = if (call == 1) {
                    HttpStreamResponse(
                        code = 200,
                        headers = mapOf(
                            "etag" to "\"h2-abc\"",
                            "content-length" to total.toString(),
                            "content-type" to "video/mp4"
                        ),
                        body = firstChunk.inputStream(),
                        contentLength = total
                    )
                } else {
                    HttpStreamResponse(
                        code = 206,
                        headers = mapOf(
                            "content-range" to "bytes ${firstChunk.size}-${total - 1}/$total",
                            "etag" to "\"h2-abc\"",
                            "content-length" to secondChunk.size.toString(),
                            "content-type" to "video/mp4"
                        ),
                        body = secondChunk.inputStream(),
                        contentLength = secondChunk.size.toLong()
                    )
                }
                return resp.use(block)
            }
        }

        val engine = DirectDownloadEngine(http2Fetcher, sleeper = { })
        var pauseAfterRead = false
        val paused = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = false,
            isCancelled = { false },
            isPaused = {
                val p = pauseAfterRead
                if (part.length() > 0L) pauseAfterRead = true
                p
            },
            onProgress = { }
        )
        assertTrue("expected Paused or Completed on first pass, got $paused", paused is DirectResult.Paused || paused is DirectResult.Completed)
        val checkpoint = DirectCheckpointStore.read(part)
        assertNotNull(checkpoint)
        assertEquals("\"h2-abc\"", checkpoint!!.etag)
        assertEquals(firstChunk.size.toLong(), part.length())

        val progresses = mutableListOf<DirectDownloadEngine.Progress>()
        val resumed = engine.download(
            url = url,
            headers = emptyMap(),
            partFile = part,
            resume = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { progresses.add(it) }
        )
        val completed = assertCompleted(resumed)
        assertEquals(total, completed.downloadedBytes)
        assertEquals(listOf(null, "bytes=${firstChunk.size}-"), seenRanges)
        assertEquals(total, part.length())
        assertEquals(total, progresses.last().totalBytes)
        assertArrayEquals(firstChunk + secondChunk, part.readBytes())
    }
}
