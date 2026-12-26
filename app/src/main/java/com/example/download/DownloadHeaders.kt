package com.example.download

/**
 * Request headers for stream downloads (shared by the in-app engines and legacy
 * DownloadManager retries). MovieBox CDN streams answer HTTP 429 unless the
 * Referer/Origin carried in the stream `cookie` are forwarded to the media request.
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

    fun isAniFamUrl(url: String): Boolean =
        ANIFAM_HOSTS.any { url.contains(it, ignoreCase = true) }

    fun isCastleUrl(url: String): Boolean =
        CASTLE_HOSTS.any { url.contains(it, ignoreCase = true) }

    fun defaultUserAgent(url: String): String = when {
        isCastleUrl(url) -> CASTLE_UA
        isAniFamUrl(url) -> ANIFAM_UA
        else -> MOVIEBOX_UA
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
                        lower.startsWith("x-mb-token=") -> headers["X-MB-Token"] = pair.substringAfter("=").trim()
                        else -> extraCookies.add(pair)
                    }
                }
            }
            if (extraCookies.isNotEmpty()) headers["Cookie"] = extraCookies.joinToString("; ")
        }
        return headers
    }
}
