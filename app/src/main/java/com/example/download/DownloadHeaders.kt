package com.example.download

/**
 * Shared HTTP request headers for AnyFilm's existing MovieBox, AniFam and Castle
 * media sources. Playback and download paths must use the same host-specific
 * defaults so a URL is not playable in one path and rejected in the other.
 */
object DownloadHeaders {
    const val MOVIEBOX_UA = "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)"
    const val ANIFAM_UA = "okhttp/4.12.0"
    const val CASTLE_UA = "okhttp/4.9.0"

    private val ANIFAM_HOSTS = listOf(
        "anifam", "zokoanime", "dramahot", "shiora", "embermeadow", "megaplay",
        "laggedduringcutscene", "anipixcdn"
    )

    private val CASTLE_HOSTS = listOf(
        "fcxmb.com", "hls_mps", "hwnou.com"
    )

    private val MEGAPLAY_REFERER_HOSTS = listOf(
        "shiora", "embermeadow", "megaplay", "laggedduringcutscene"
    )

    fun isAniFamUrl(url: String): Boolean =
        ANIFAM_HOSTS.any { url.contains(it, ignoreCase = true) }

    fun isCastleUrl(url: String): Boolean =
        CASTLE_HOSTS.any { url.contains(it, ignoreCase = true) }

    fun defaultUserAgent(url: String): String = when {
        isCastleUrl(url) -> CASTLE_UA
        isAniFamUrl(url) -> ANIFAM_UA
        else -> MOVIEBOX_UA
    }

    /**
     * Classify only the current AnyFilm provider URL. Explicit file extensions take
     * precedence so an AniFam/Castle MP4 is not mistakenly sent to the HLS parser.
     */
    fun isHlsStream(
        url: String,
        isAniFam: Boolean = false,
        isCastle: Boolean = false
    ): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase(java.util.Locale.ROOT)
        val directFileExtensions = listOf(".mp4", ".m4v", ".mkv", ".mov", ".avi", ".webm")
        if (directFileExtensions.any(path::endsWith)) return false
        return path.endsWith(".m3u8") ||
            path.contains("index_preview") ||
            isAniFam ||
            isCastle ||
            isAniFamUrl(url) ||
            isCastleUrl(url)
    }

    /**
     * Produces the same header map for Media3 playback, direct MP4 downloads and HLS
     * playlist/segment requests. Explicit media_headers returned by the provider take
     * precedence over defaults.
     */
    fun buildForStream(
        url: String,
        cookies: String,
        isAniFam: Boolean = false,
        isCastle: Boolean = false
    ): MutableMap<String, String> {
        val aniFamSource = isAniFam || isAniFamUrl(url)
        val castleSource = isCastle || isCastleUrl(url)
        val userAgent = when {
            aniFamSource -> ANIFAM_UA
            castleSource -> CASTLE_UA
            else -> MOVIEBOX_UA
        }
        val headers = build(cookies, userAgent)

        if (aniFamSource) {
            when {
                url.contains("anipixcdn", ignoreCase = true) -> Unit
                MEGAPLAY_REFERER_HOSTS.any { url.contains(it, ignoreCase = true) } -> {
                    if (!headers.containsKey("Referer")) headers["Referer"] = "https://megaplay.buzz/"
                    if (!headers.containsKey("Origin")) headers["Origin"] = "https://megaplay.buzz"
                }
                else -> {
                    if (!headers.containsKey("Referer")) headers["Referer"] = "https://zokoanime.video/"
                    if (!headers.containsKey("Origin")) headers["Origin"] = "https://zokoanime.video"
                }
            }
        }
        return headers
    }

    fun build(cookies: String, defaultUserAgent: String): MutableMap<String, String> {
        val headers = linkedMapOf("User-Agent" to defaultUserAgent)
        if (cookies.isBlank()) return headers

        // Only split on the next recognised header name. Splitting on every semicolon
        // corrupts browser User-Agent values such as "Windows NT 10.0; Win64; x64".
        val headerPattern = Regex(
            """(?:^|;\s*)(User-Agent|Referer|Origin|Cookie)\s*=""",
            RegexOption.IGNORE_CASE
        )
        val matches = headerPattern.findAll(cookies).toList()
        if (matches.isEmpty()) {
            headers["Cookie"] = cookies.trim()
            return headers
        }

        val cookieParts = mutableListOf<String>()
        val prefix = cookies.substring(0, matches.first().range.first).trim().trim(';').trim()
        if (prefix.isNotEmpty()) cookieParts.addAll(prefix.split(";").map { it.trim() }.filter { it.isNotEmpty() })

        matches.forEachIndexed { index, match ->
            val valueStart = match.range.last + 1
            val valueEnd = matches.getOrNull(index + 1)?.range?.first ?: cookies.length
            val rawValue = cookies.substring(valueStart, valueEnd).trim().trimEnd(';').trim()
            when (match.groupValues[1].lowercase(java.util.Locale.ROOT)) {
                "user-agent" -> if (rawValue.isNotEmpty()) headers["User-Agent"] = rawValue
                "referer" -> {
                    val parts = rawValue.split(";")
                    if (parts.firstOrNull().orEmpty().isNotBlank()) headers["Referer"] = parts.first().trim()
                    cookieParts.addAll(parts.drop(1).map { it.trim() }.filter { it.contains("=") })
                }
                "origin" -> {
                    val parts = rawValue.split(";")
                    if (parts.firstOrNull().orEmpty().isNotBlank()) headers["Origin"] = parts.first().trim()
                    cookieParts.addAll(parts.drop(1).map { it.trim() }.filter { it.contains("=") })
                }
                "cookie" -> cookieParts.addAll(rawValue.split(";").map { it.trim() }.filter { it.isNotEmpty() })
            }
        }
        if (cookieParts.isNotEmpty()) headers["Cookie"] = cookieParts.joinToString("; ")
        return headers
    }
}
