package com.example.download

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Durable rows for in-app downloads, mirrored from AnyFilm_Fix's DownloadQueue but backed by a
 * single SharedPreferences string ("anyfilm_download_jobs") holding a JSON array. Survives
 * process death so the UI can re-list RUNNING/PAUSED/FAILED jobs as resumable entries.
 *
 * Kept free of android.* imports so it compiles and tests on the pure JVM: persistence is
 * delegated to a tiny [KeyValueStore] abstraction (SharedPreferences-backed on device).
 */
class DownloadJobStore(private val storage: KeyValueStore) {

    companion object {
        const val PREFS_NAME = "anyfilm_download_jobs"
        const val PREFS_KEY = "jobs"

        fun fromSharedPreferences(prefs: android.content.SharedPreferences): DownloadJobStore {
            return DownloadJobStore(SharedPreferencesStore(prefs))
        }
    }

    data class JobRow(
        val id: Long,
        val title: String,
        val url: String,
        val headersJson: String,
        val targetFile: String,
        val partFile: String,
        val kind: String, // "hls" | "direct"
        val state: String, // RUNNING | PAUSED | FAILED | DONE
        val downloadedBytes: Long,
        val quality: String,
        val posterUrl: String,
        val createdAt: Long,
        val updatedAt: Long
    )

    fun all(): List<JobRow> {
        val raw = storage.getString(PREFS_KEY, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                JobRow(
                    id = o.optLong("id", 0L),
                    title = o.optString("title", ""),
                    url = o.optString("url", ""),
                    headersJson = o.optString("headers", "{}"),
                    targetFile = o.optString("targetFile", ""),
                    partFile = o.optString("partFile", ""),
                    kind = o.optString("kind", "direct"),
                    state = o.optString("state", "RUNNING"),
                    downloadedBytes = o.optLong("downloadedBytes", 0L),
                    quality = o.optString("quality", ""),
                    posterUrl = o.optString("posterUrl", ""),
                    createdAt = o.optLong("createdAt", 0L),
                    updatedAt = o.optLong("updatedAt", 0L)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun upsert(row: JobRow) {
        val others = all().filter { it.id != row.id }
        val arr = JSONArray()
        others.forEach { arr.put(toJson(it)) }
        arr.put(toJson(row))
        storage.putString(PREFS_KEY, arr.toString())
    }

    @Synchronized
    fun remove(id: Long) {
        val others = all().filter { it.id != id }
        val arr = JSONArray()
        others.forEach { arr.put(toJson(it)) }
        storage.putString(PREFS_KEY, arr.toString())
    }

    @Synchronized
    fun find(id: Long): JobRow? = all().firstOrNull { it.id == id }

    @Synchronized
    fun hasRowForPart(partFile: File): Boolean =
        all().any { it.partFile == partFile.absolutePath }

    private fun toJson(r: JobRow): JSONObject = JSONObject()
        .put("id", r.id)
        .put("title", r.title)
        .put("url", r.url)
        .put("headers", r.headersJson)
        .put("targetFile", r.targetFile)
        .put("partFile", r.partFile)
        .put("kind", r.kind)
        .put("state", r.state)
        .put("downloadedBytes", r.downloadedBytes)
        .put("quality", r.quality)
        .put("posterUrl", r.posterUrl)
        .put("createdAt", r.createdAt)
        .put("updatedAt", r.updatedAt)
}

/** Minimal key-value abstraction so DownloadJobStore stays JVM-testable. */
interface KeyValueStore {
    fun getString(key: String, def: String?): String?
    fun putString(key: String, value: String)
}

/** On-device implementation backed by SharedPreferences. */
class SharedPreferencesStore(private val prefs: android.content.SharedPreferences) : KeyValueStore {
    override fun getString(key: String, def: String?): String? = prefs.getString(key, def)
    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }
}

/** In-memory implementation used by pure JVM tests. */
class InMemoryKeyValueStore : KeyValueStore {
    private val map = HashMap<String, String>()
    override fun getString(key: String, def: String?): String? = map[key] ?: def
    override fun putString(key: String, value: String) {
        map[key] = value
    }
}
