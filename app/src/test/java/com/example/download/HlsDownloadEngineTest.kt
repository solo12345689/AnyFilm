package com.example.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Pure JVM tests for [HlsDownloadEngine] using the shared [FakeFetcher]/[FakeRoute]
 * doubles from FakeHttp.kt (no MockWebServer). Exercises fresh download, retry/failure,
 * checkpoint resume, checkpoint validation, body validation, pause parking, and
 * cancellation. The engine's download() is blocking, so tests call it directly.
 */
class HlsDownloadEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val playlistUrl = "https://cdn.example.com/vod/media.m3u8"
    private val seg0 = "https://cdn.example.com/vod/seg0.ts"
    private val seg1 = "https://cdn.example.com/vod/seg1.ts"
    private val seg2 = "https://cdn.example.com/vod/seg2.ts"

    private fun partFile(): File = File(tmp.root, "movie.mp4.part")

    private fun assertCompleted(result: HlsDownloadEngine.Result): HlsDownloadEngine.Result.Completed {
        assertTrue("expected Completed, got $result", result is HlsDownloadEngine.Result.Completed)
        return result as HlsDownloadEngine.Result.Completed
    }

    private fun assertFailed(result: HlsDownloadEngine.Result): HlsDownloadEngine.Result.Failed {
        assertTrue("expected Failed, got $result", result is HlsDownloadEngine.Result.Failed)
        return result as HlsDownloadEngine.Result.Failed
    }

    private fun body(size: Int, seed: Int): ByteArray {
        val bytes = ByteArray(size)
        for (i in bytes.indices) bytes[i] = ((seed + i) % 256).toByte()
        return bytes
    }

    // -------------------------------------------------------------------- tests

    @Test
    fun `fresh download writes all segments in order and deletes checkpoint`() {
        val fetcher = FakeFetcher(
            seg0 to FakeRoute.once(200, body(10, 0x01)),
            seg1 to FakeRoute.once(200, body(20, 0x02)),
            seg2 to FakeRoute.once(200, body(5, 0x03))
        )
        val part = partFile()
        val engine = HlsDownloadEngine(fetcher, sleeper = { })
        val progressCalls = mutableListOf<HlsDownloadEngine.Progress>()

        val result = engine.download(
            mediaPlaylistUrl = playlistUrl,
            segmentUrls = listOf(seg0, seg1, seg2),
            headers = emptyMap(),
            partFile = part,
            startFromCheckpoint = false,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { progressCalls.add(it) }
        )

        val completed = assertCompleted(result)
        assertEquals(35L, completed.downloadedBytes)
        // Bytes written strictly in segment order.
        val bytes = part.readBytes()
        assertEquals(35, bytes.size)
        assertEquals(0x01.toByte(), bytes[0])
        assertEquals(0x02.toByte(), bytes[10])
        assertEquals(0x03.toByte(), bytes[30])
        assertNull("checkpoint must be deleted on completion", HlsCheckpointStore.read(part))
        // One progress event per segment, percent advances, total stays unknown (-1).
        assertEquals(3, progressCalls.size)
        assertEquals(30L, progressCalls[1].downloadedBytes)
        assertEquals(-1L, progressCalls[1].totalBytes)
        assertEquals(100, progressCalls.last().progressPercent)
    }

    @Test
    fun `segment failure after retries fails with checkpoint kept at failing index`() {
        val fetcher = FakeFetcher(
            seg0 to FakeRoute.once(200, body(10, 0x0A)),
            seg1 to FakeRoute.alwaysThrow(HttpNetworkException("connection reset"))
        )
        val part = partFile()
        val sleeper = RecordingSleeper()
        val engine = HlsDownloadEngine(fetcher, sleeper = sleeper)

        val result = engine.download(
            mediaPlaylistUrl = playlistUrl,
            segmentUrls = listOf(seg0, seg1, seg2),
            headers = emptyMap(),
            partFile = part,
            startFromCheckpoint = false,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        val failed = assertFailed(result)
        assertTrue("reason should mention Segment: ${failed.reason}", failed.reason.contains("Segment"))
        assertTrue("reason should mention attempts: ${failed.reason}", failed.reason.contains("3 attempts"))
        assertTrue("reason should carry last error: ${failed.reason}", failed.reason.contains("connection reset"))
        assertEquals(10L, failed.downloadedBytes)
        assertEquals(1, failed.nextSegment)

        // Part file keeps the first segment's bytes; checkpoint points at the failing segment.
        assertEquals(10, part.readBytes().size)
        val checkpoint = HlsCheckpointStore.read(part)
        assertNotNull("checkpoint must be kept for resume", checkpoint)
        assertEquals(1, checkpoint!!.nextSegment)
        assertEquals(3, checkpoint.totalSegments)
        assertEquals(10L, checkpoint.completedBytes)
        assertEquals(playlistUrl, checkpoint.mediaUrl)

        // Backoff: 500ms after attempt 1, 1000ms after attempt 2 -> exactly two sleeps.
        assertEquals(listOf(500L, 1000L), sleeper.sleeps)
    }

    @Test
    fun `resume from checkpoint continues at failing segment without duplicate appends`() {
        val fetcher = FakeFetcher(
            seg0 to FakeRoute.once(200, body(10, 0x0A)),
            seg1 to FakeRoute.once(200, body(20, 0x1B)),
            seg2 to FakeRoute.once(200, body(5, 0x2C))
        )
        val part = partFile()
        // Simulate the crashed first run: seg0 written, checkpoint at seg1.
        part.writeBytes(body(10, 0x0A))
        HlsCheckpointStore.write(part, nextSegment = 1, totalSegments = 3, completedBytes = 10L, mediaUrl = playlistUrl)

        val engine = HlsDownloadEngine(fetcher, sleeper = { })
        val progressCalls = mutableListOf<HlsDownloadEngine.Progress>()
        val result = engine.download(
            mediaPlaylistUrl = playlistUrl,
            segmentUrls = listOf(seg0, seg1, seg2),
            headers = emptyMap(),
            partFile = part,
            startFromCheckpoint = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { progressCalls.add(it) }
        )

        val completed = assertCompleted(result)
        assertEquals(35L, completed.downloadedBytes)
        // seg0 must NOT be re-fetched after resume.
        assertEquals(listOf(seg1, seg2), fetcher.requests)
        // Appended bytes continue at offset 10 — no duplicate seg0 bytes.
        val bytes = part.readBytes()
        assertEquals(35, bytes.size)
        assertEquals(0x0A.toByte(), bytes[0])
        assertEquals(0x1B.toByte(), bytes[10])
        assertEquals(0x2C.toByte(), bytes[30])
        assertNull(HlsCheckpointStore.read(part))
        // Progress only for the two segments actually downloaded this run.
        assertEquals(2, progressCalls.size)
    }

    @Test
    fun `checkpoint mediaUrl mismatch forces fresh restart`() {
        val fetcher = FakeFetcher(seg0 to FakeRoute.once(200, body(8, 0x11)))
        val part = partFile()
        // Stale checkpoint from an older, different media playlist.
        part.writeBytes(body(12, 0x77))
        HlsCheckpointStore.write(part, nextSegment = 1, totalSegments = 1, completedBytes = 12L, mediaUrl = "https://old.example.com/other.m3u8")

        val engine = HlsDownloadEngine(fetcher, sleeper = { })
        val result = engine.download(
            mediaPlaylistUrl = playlistUrl,
            segmentUrls = listOf(seg0),
            headers = emptyMap(),
            partFile = part,
            startFromCheckpoint = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        assertCompleted(result)
        // Fresh start overwrites the stale 12 bytes: part must contain only seg0's 8 bytes.
        val bytes = part.readBytes()
        assertEquals(8, bytes.size)
        assertEquals(0x11.toByte(), bytes[0])
    }

    @Test
    fun `checkpoint totalSegments mismatch forces fresh restart`() {
        val fetcher = FakeFetcher(
            seg0 to FakeRoute.once(200, body(10, 0x01)),
            seg1 to FakeRoute.once(200, body(10, 0x02))
        )
        val part = partFile()
        part.writeBytes(body(10, 0x0F))
        // Checkpoint claims a different segment count than the playlist we now resolve.
        HlsCheckpointStore.write(part, nextSegment = 1, totalSegments = 7, completedBytes = 10L, mediaUrl = playlistUrl)

        val engine = HlsDownloadEngine(fetcher, sleeper = { })
        val result = engine.download(
            mediaPlaylistUrl = playlistUrl,
            segmentUrls = listOf(seg0, seg1),
            headers = emptyMap(),
            partFile = part,
            startFromCheckpoint = true,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        assertCompleted(result)
        val bytes = part.readBytes()
        assertEquals(20, bytes.size)
        assertEquals(0x01.toByte(), bytes[0])
        assertEquals(0x02.toByte(), bytes[10])
    }

    @Test
    fun `empty body and content-length mismatch are retried then fail`() {
        val fetcher = FakeFetcher(
            seg0 to FakeRoute.script(
                HttpResponse(200, emptyMap(), ByteArray(0)),                        // attempt 1: empty body
                HttpResponse(200, mapOf("Content-Length" to "100"), body(4, 0x01)), // attempt 2: length mismatch
                HttpNetworkException("timeout")                                     // attempt 3: network error
            )
        )
        val part = partFile()
        val sleeper = RecordingSleeper()
        val engine = HlsDownloadEngine(fetcher, sleeper = sleeper)

        val result = engine.download(
            mediaPlaylistUrl = playlistUrl,
            segmentUrls = listOf(seg0),
            headers = emptyMap(),
            partFile = part,
            startFromCheckpoint = false,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )

        val failed = assertFailed(result)
        assertTrue("reason should carry last error: ${failed.reason}", failed.reason.contains("timeout"))
        assertEquals(0L, failed.downloadedBytes)
        assertEquals(0, failed.nextSegment)
        // Exactly three attempts for the single segment.
        assertEquals(3, fetcher.requestCount(seg0))
        // Two backoff sleeps between the three attempts.
        assertEquals(2, sleeper.sleeps.size)
        // Nothing was committed: the part file stays empty.
        assertEquals(0, part.length())
    }

    @Test
    fun `pause parks between segments and completes once unpaused`() {
        val fetcher = FakeFetcher(
            seg0 to FakeRoute.once(200, body(10, 0x01)),
            seg1 to FakeRoute.once(200, body(10, 0x02))
        )
        val part = partFile()
        val sleeper = RecordingSleeper()

        // Park on the first two pause polls (before seg0), release afterwards.
        var pausePolls = 0
        val engine = HlsDownloadEngine(fetcher, sleeper = sleeper)
        val result = engine.download(
            mediaPlaylistUrl = playlistUrl,
            segmentUrls = listOf(seg0, seg1),
            headers = emptyMap(),
            partFile = part,
            startFromCheckpoint = false,
            isCancelled = { false },
            isPaused = {
                pausePolls++
                pausePolls <= 2
            },
            onProgress = { }
        )

        val completed = assertCompleted(result)
        assertEquals(20L, completed.downloadedBytes)
        // The engine must have slept (250ms park ticks) while paused.
        assertTrue("engine must sleep while parked", sleeper.sleeps.contains(250L))
        assertTrue(sleeper.sleeps.isNotEmpty())
    }

    @Test
    fun `cancel during pause park stops the download`() {
        val fetcher = FakeFetcher(seg0 to FakeRoute.once(200, body(10, 0x01)))
        val part = partFile()
        val engine = HlsDownloadEngine(fetcher, sleeper = { })

        var pausePolls = 0
        val result = engine.download(
            mediaPlaylistUrl = playlistUrl,
            segmentUrls = listOf(seg0),
            headers = emptyMap(),
            partFile = part,
            startFromCheckpoint = false,
            isCancelled = { pausePolls > 3 },
            isPaused = {
                pausePolls++
                true // park until the cancel flag trips
            },
            onProgress = { }
        )

        assertTrue("expected Cancelled, got $result", result is HlsDownloadEngine.Result.Cancelled)
        // The engine never fetches, never writes, and never deletes the part file itself;
        // artifact cleanup is the caller's job on cancel.
        assertEquals(0, fetcher.totalRequests)
        assertEquals(0, part.length())
        assertTrue(part.exists())
    }

    @Test
    fun `empty segment list fails immediately`() {
        val fetcher = FakeFetcher()
        val engine = HlsDownloadEngine(fetcher, sleeper = { })
        val result = engine.download(
            mediaPlaylistUrl = playlistUrl,
            segmentUrls = emptyList(),
            headers = emptyMap(),
            partFile = partFile(),
            startFromCheckpoint = false,
            isCancelled = { false },
            isPaused = { false },
            onProgress = { }
        )
        val failed = assertFailed(result)
        assertTrue(failed.reason.contains("no downloadable segments"))
        assertEquals(0, fetcher.totalRequests)
        assertEquals(0L, failed.downloadedBytes)
        assertEquals(0, failed.nextSegment)
    }
}
