package com.example.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Round-trip tests for [DownloadJobStore] backed by [InMemoryKeyValueStore] (pure JVM). */
class DownloadJobStoreTest {

    @Test
    fun castleAudioSurvivesRestartAndQualityChange() {
        val storage = InMemoryKeyValueStore()
        val audio = com.example.data.castle.CastleAudio("1003", "en", 1, 3, false)
        val job = newRow().copy(castleAudio = audio)
        DownloadJobStore(storage).upsert(job)
        val restored = requireNotNull(DownloadJobStore(storage).find(job.id))
        assertEquals(audio, restored.castleAudio)
        DownloadJobStore(storage).upsert(restored.copy(quality = "720p", state = "PAUSED"))
        assertEquals(audio, DownloadJobStore(storage).find(job.id)?.castleAudio)
    }

    private fun newRow(
        id: Long = 1L,
        url: String = "https://cdn.example.com/movie.m3u8",
        target: String = "/data/movie.mp4",
        part: String = "/data/movie.mp4.part",
        kind: String = "hls",
        state: String = "RUNNING",
        downloadedBytes: Long = 0L
    ): DownloadJobStore.JobRow = DownloadJobStore.JobRow(
        id = id,
        title = "Test Movie",
        url = url,
        headersJson = "{\"User-Agent\":\"AnyFilm/1.0\"}",
        targetFile = target,
        partFile = File(part).absolutePath,
        kind = kind,
        state = state,
        downloadedBytes = downloadedBytes,
        quality = "1080p",
        posterUrl = "https://cdn.example.com/poster.jpg",
        createdAt = 1_000L,
        updatedAt = 1_000L
    )

    @Test
    fun `upsert find and remove round-trip a row`() {
        val store = DownloadJobStore(InMemoryKeyValueStore())
        val row = newRow()

        store.upsert(row)
        val loaded = store.find(1L)
        assertNotNull(loaded)
        assertEquals(row, loaded)

        store.remove(1L)
        assertNull(store.find(1L))
    }

    @Test
    fun `upsert with same id replaces the row`() {
        val store = DownloadJobStore(InMemoryKeyValueStore())
        store.upsert(newRow(state = "RUNNING", downloadedBytes = 0L))
        store.upsert(newRow(state = "PAUSED", downloadedBytes = 4_096L))

        assertEquals(1, store.all().size)
        val row = store.find(1L)!!
        assertEquals("PAUSED", row.state)
        assertEquals(4_096L, row.downloadedBytes)
    }

    @Test
    fun `all returns every stored row`() {
        val store = DownloadJobStore(InMemoryKeyValueStore())
        store.upsert(newRow(id = 1L))
        store.upsert(newRow(id = 2L, kind = "direct"))
        store.upsert(newRow(id = 3L, kind = "direct"))

        assertEquals(3, store.all().size)
        assertEquals(setOf(1L, 2L, 3L), store.all().map { it.id }.toSet())
    }

    @Test
    fun `hasRowForPart matches by part file path`() {
        val store = DownloadJobStore(InMemoryKeyValueStore())
        store.upsert(newRow(part = "/data/movie.mp4.part"))

        assertTrue(store.hasRowForPart(File("/data/movie.mp4.part")))
        assertFalse(store.hasRowForPart(File("/data/other.mp4.part")))
    }

    @Test
    fun `find returns null for unknown id`() {
        val store = DownloadJobStore(InMemoryKeyValueStore())
        assertNull(store.find(42L))
    }

    @Test
    fun `state survives store re-creation from the same key-value storage`() {
        val storage = InMemoryKeyValueStore()
        val storeA = DownloadJobStore(storage)
        storeA.upsert(newRow(state = "PAUSED", downloadedBytes = 123L))

        // A fresh ViewModel process re-creates the store over the same storage.
        val storeB = DownloadJobStore(storage)
        val row = storeB.find(1L)
        assertNotNull(row)
        assertEquals("PAUSED", row!!.state)
        assertEquals(123L, row.downloadedBytes)
    }
}
