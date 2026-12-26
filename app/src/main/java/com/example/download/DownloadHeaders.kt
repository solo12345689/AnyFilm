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
        if (cookies.isNotBlank()) {
            val extraCookies = mutableListOf<String>()
            cookies.split(";").forEach { rawPair ->
                val pair = rawPair.trim()
                if (pair.isNotEmpty()) {
                    val lower = pair.lowercase()
                    when {
                        lower.startsWith("user-agent=") -> headers["User-Agent"] = pair.substringAfter("=").trim()
                        lower.startsWith("referer=") -> headers["Referer"] = pair.substringAfter("=").trim()
                        lower.startsWith("origin=") -> headers["Origin"] = pair.substringAfter("=").trim()
                        else -> extraCookies.add(pair)
                    }
                }
            }
            if (extraCookies.isNotEmpty()) headers["Cookie"] = extraCookies.joinToString("; ")
        }
        return headers
    }
}
