package com.example.data.network

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * MovieBox public web playback contract, ported from the working AnyFilm_Fix implementation
 * (`core/src/moviebox.rs`).
 *
 * The Android mobile API (`/wefeed-mobile-bff/subject-api/play-info/v2`) now returns only a
 * 23-second anti-piracy placeholder (`macdn.aoneroom.com/.../b164fbfb4347792950bdfbfb563d39d9.mp4`)
 * for normal requests. The public web API returns the real full-length MP4 streams and per-stream
 * captions. Media bytes from that CDN require `Referer: https://movieboxhd.net/`, otherwise the
 * CDN answers HTTP 429.
 */
object MovieBoxWebContract {
    const val WEB_API = "https://h5-api.aoneroom.com"
    const val ORIGIN = "https://movieboxhd.net"
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val MEDIA_UA = "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)"
    const val UPSTREAM_HOST = "moviebox.ph"
    const val MEDIA_COOKIE = "Referer=https://movieboxhd.net/;Origin=https://movieboxhd.net"

    // Reject the known short-preview signature, not the entire CDN host:
    // full-length provider files may legitimately be served from macdn.aoneroom.com.
    // Exact known placeholder signatures only. Do not reject a whole CDN host:
    // full-length provider media may be served from the same macdn.aoneroom.com domain.
    private val DUMMY_MARKERS = listOf(
        "notice.mp4",
        "b164fbfb4347792950bdfbfb563d39d9",
        "1c7de0bd3393702d9191801f15f88f8d",
        "9a0461bc39da389663bf3dbb17091d3f",
        "80da52722ee7de7a4303290af6783424",
        "please_update",
        "update_app",
    )

    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { String.format("%02x", it) }
    }

    /** `X-Client-Token` for the web guest session: `<seconds>,<md5(reversed seconds)>`. */
    fun webClientToken(nowMs: Long = System.currentTimeMillis()): String {
        val seconds = (nowMs / 1000L).toString()
        return "$seconds,${md5Hex(seconds.reversed())}"
    }

    /** The known placeholder/preview trap URLs that must never be reported as a full source. */
    fun isPlaceholderUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        if (lower.isEmpty()) return true
        return DUMMY_MARKERS.any { lower.contains(it) }
    }

    fun isHttpsUrl(raw: String?): Boolean {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.length > 4096) return false
        return try {
            val uri = URI(text)
            uri.scheme.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo.isNullOrEmpty()
        } catch (_: Exception) {
            false
        }
    }

    /** Accepts only the provider's own detail path segment, e.g. `call-me-bae-hindi-Ig3hyhM07l4`. */
    fun detailPathFromDetailUrl(detailUrl: String?): String? {
        val raw = detailUrl?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val after = when {
            raw.contains("/detail/") -> raw.substringAfter("/detail/")
            !raw.contains("://") && !raw.contains('/') -> raw
            else -> raw.substringAfterLast('/')
        }
        val path = after.substringBefore('?').substringBefore('#').trim('/')
        if (path.isEmpty() || path.length > 240) return null
        val allowed = path.all { ch ->
            ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_'
        }
        return path.takeIf { allowed }
    }

    fun buildPlayPath(subjectId: String, season: Int, episode: Int, detailPath: String): String {
        val se = season.coerceAtLeast(0)
        val ep = episode.coerceAtLeast(0)
        return "/wefeed-h5api-bff/subject/play?subjectId=${encode(subjectId)}&se=$se&ep=$ep" +
            "&detailPath=${encode(detailPath)}&host=${encode(UPSTREAM_HOST)}"
    }

    fun buildPlayerReferer(subjectId: String, season: Int, episode: Int, detailPath: String): String =
        "${ORIGIN}/spa/videoPlayPage/movies/${detailPath}" +
            "?id=${encode(subjectId)}&type=%2Fmovie%2Fdetail&detailSe=${season.coerceAtLeast(0)}" +
            "&detailEp=${episode.coerceAtLeast(0)}&lang=en"

    fun buildCaptionPath(subjectId: String, streamId: String): String =
        "/wefeed-h5api-bff/subject/caption?subjectId=${encode(subjectId)}&id=${encode(streamId)}"

    fun buildSearchPath(): String = "/wefeed-h5api-bff/subject/search"

    fun buildSearchBody(keyword: String): String = JSONObject()
        .put("keyword", keyword)
        .put("page", 1)
        .put("perPage", 24)
        .put("subjectType", 0)
        .toString()

    /** Search terms to try when a title's mobile detail has no `detailUrl`. */
    fun searchKeywords(title: String): List<String> {
        val clean = title.trim()
        if (clean.isEmpty()) return emptyList()
        val withoutTags = clean
            .replace(Regex("\\s*[\\[\\(][^\\]\\)]*[\\]\\)]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return listOf(clean, withoutTags).filter { it.isNotEmpty() }.distinct().take(3)
    }

    /** Finds the web detail path whose `subjectId` matches exactly. */
    fun detailPathForSubject(searchResponse: JSONObject, subjectId: String): String? {
        val target = subjectId.trim()
        if (target.isEmpty()) return null
        val data = searchResponse.optJSONObject("data")
        val items = data?.optJSONArray("items") ?: data?.optJSONArray("list") ?: return null
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            val id = textId(item.opt("subjectId")).ifEmpty { textId(item.opt("id")) }
            if (id != target) continue
            val detail = item.str("detailPath") ?: item.str("detailUrl")
            val path = detailPathFromDetailUrl(detail)
            if (path != null) return path
        }
        return null
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun parsePlay(root: JSONObject, season: Int = 0, episode: Int = 0): MovieBoxWebPlay {
        if (root.has("code")) {
            val code = root.opt("code")?.toString()?.toIntOrNull()
            if (code != null && code != 0 && code != 200) {
                return MovieBoxWebPlay(emptyList(), emptyList())
            }
        }
        val data = root.optJSONObject("data") ?: root
        if (data.has("hasResource") && !data.optBoolean("hasResource", true)) {
            return MovieBoxWebPlay(emptyList(), emptyList())
        }
        if (flagTrue(data, "limited") || flagTrue(data, "vipLocked")) {
            return MovieBoxWebPlay(emptyList(), emptyList(), restricted = true)
        }
        val array = data.optJSONArray("streams") ?: return MovieBoxWebPlay(emptyList(), emptyList())
        val streams = mutableListOf<MovieBoxWebStream>()
        for (index in 0 until array.length()) {
            val stream = array.optJSONObject(index) ?: continue
            if (flagTrue(stream, "vipLocked") || hasDrm(stream.opt("drm"))) continue
            val codec = stream.str("codecName")?.trim()?.lowercase().orEmpty()
            if (codec.isNotEmpty() && codec !in setOf("h264", "avc", "h265", "hevc")) continue
            if (episodeMismatch(stream, season, episode)) continue
            val rawUrl = stream.str("url")
                ?: stream.str("playUrl")
                ?: stream.str("src")
                ?: continue
            val url = rawUrl.trim()
            if (!isHttpsUrl(url) || isPlaceholderUrl(url)) continue
            if (streams.any { it.url == url }) continue
            val resolution = resolutionOf(stream)
            val label = resolution?.let { "${it}p" }
                ?: stream.str("quality")?.trim()?.takeIf { it.isNotEmpty() }
                ?: stream.str("label")?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Source"
            val id = textId(stream.opt("id"))
            val size = stream.str("size") ?: resolution?.let { "${it}p" } ?: ""
            streams.add(
                MovieBoxWebStream(
                    id = id,
                    url = url,
                    quality = label,
                    resolution = resolution ?: 0,
                    size = size,
                )
            )
        }
        val ordered = streams
            .sortedWith(
                compareByDescending<MovieBoxWebStream> { it.resolution }
                    .thenByDescending { it.size.toLongOrNull() ?: 0L }
            )
            .take(8)
        return MovieBoxWebPlay(ordered, emptyList())
    }

    fun parseCaptions(root: JSONObject): List<MovieBoxWebCaption> {
        val data = root.optJSONObject("data") ?: root
        val array = data.optJSONArray("captions") ?: return emptyList()
        val captions = mutableListOf<MovieBoxWebCaption>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val url = (item.str("url") ?: item.str("src"))?.trim().orEmpty()
            if (!isHttpsUrl(url)) continue
            if (captions.any { it.url == url }) continue
            val lan = item.str("lan") ?: item.str("lang") ?: item.str("language") ?: "und"
            val lanName = item.str("lanName")?.trim()?.takeIf { it.isNotEmpty() }
                ?: item.str("label")?.trim()?.takeIf { it.isNotEmpty() }
                ?: item.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: lan
            captions.add(MovieBoxWebCaption(lan = lan, lanName = lanName, url = url))
        }
        return captions
    }

    private fun JSONObject.str(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = opt(key)
        if (value == null || value == JSONObject.NULL) return null
        return value.toString()
    }

    private fun textId(value: Any?): String {
        if (value == null || value == JSONObject.NULL) return ""
        val text = if (value is Number) {
            val longValue = value.toLong()
            if (longValue != 0L || value.toDouble() == 0.0) longValue.toString() else value.toString()
        } else {
            value.toString().trim()
        }
        return text.takeIf { it.isNotEmpty() && it.length <= 64 && it.all { ch -> ch in '0'..'9' } } ?: ""
    }

    private fun flagTrue(obj: JSONObject, key: String): Boolean {
        if (!obj.has(key) || obj.isNull(key)) return false
        val value = obj.opt(key) ?: return false
        return when (value) {
            is Boolean -> value
            is Number -> value.toInt() == 1
            else -> value.toString().trim().equals("true", ignoreCase = true)
        }
    }

    private fun hasDrm(value: Any?): Boolean {
        if (value == null || value == JSONObject.NULL) return false
        return when (value) {
            is Boolean -> value
            is String -> value.isNotEmpty()
            else -> true
        }
    }

    private fun episodeMismatch(stream: JSONObject, season: Int, episode: Int): Boolean {
        if (episode > 0) {
            val ep = number(stream, "episode", "episodeNumber", "ep")
            if (ep != null && ep != episode) return true
        }
        if (season > 0) {
            val se = number(stream, "season", "seasonNumber", "se")
            if (se != null && se != season) return true
        }
        return false
    }

    private fun number(stream: JSONObject, vararg keys: String): Int? {
        for (key in keys) {
            if (!stream.has(key) || stream.isNull(key)) continue
            val value = stream.opt(key) ?: continue
            when (value) {
                is Number -> return value.toInt()
                is String -> value.trim().toDoubleOrNull()?.let { return it.toInt() }
            }
        }
        return null
    }

    private fun resolutionOf(stream: JSONObject): Int? {
        number(stream, "resolution")?.takeIf { it in 1..4320 }?.let { return it }
        stream.str("resolutions")?.let { raw ->
            val best = raw.split(',')
                .mapNotNull { part -> part.trim().trimEnd('p', 'P').toIntOrNull() }
                .filter { it in 1..4320 }
                .maxOrNull()
            if (best != null) return best
        }
        (stream.opt("resolutions") as? JSONArray)?.let { array ->
            val best = (0 until array.length())
                .mapNotNull { i -> array.optInt(i, 0).takeIf { it in 1..4320 } }
                .maxOrNull()
            if (best != null) return best
        }
        stream.str("quality")?.trim()?.trimEnd('p', 'P')?.toIntOrNull()
            ?.takeIf { it in 1..4320 }?.let { return it }
        number(stream, "height")?.takeIf { it in 1..4320 }?.let { return it }
        return null
    }
}

data class MovieBoxWebStream(
    val id: String,
    val url: String,
    val quality: String,
    val resolution: Int,
    val size: String,
)

data class MovieBoxWebCaption(val lan: String, val lanName: String, val url: String)

data class MovieBoxWebPlay(
    val streams: List<MovieBoxWebStream>,
    val captions: List<MovieBoxWebCaption>,
    val restricted: Boolean = false,
)
