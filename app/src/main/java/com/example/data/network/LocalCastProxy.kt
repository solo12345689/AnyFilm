package com.example.data.network

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.OutputStream
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * Handles `/cast-proxy` HTTP requests for Google Cast / DLNA playback,
 * including CORS preflight, Range forwarding, and M3U8 playlist rewriting.
 */
class LocalCastProxy(private val castOkHttpClient: OkHttpClient) {

    fun handleCastProxy(
        socket: Socket,
        method: String,
        query: String,
        clientHeaders: Map<String, String>
    ) {
        val output: OutputStream = socket.getOutputStream()

        if (method.equals("OPTIONS", ignoreCase = true)) {
            val corsResponse = "HTTP/1.1 200 OK\r\n" +
                    "Access-Control-Allow-Origin: *\r\n" +
                    "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
                    "Access-Control-Allow-Headers: Range, Origin, Accept, Content-Type, Authorization\r\n" +
                    "Access-Control-Max-Age: 86400\r\n" +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n"
            output.write(corsResponse.toByteArray(StandardCharsets.UTF_8))
            output.flush()
            return
        }

        val qParams = LocalServerJsonUtils.parseQueryParams(query)
        var targetUrl = qParams["url"] ?: ""
        var cookie = qParams["cookie"] ?: ""

        // Robust boundary parsing if query.split("&") truncated url with internal &query parameters
        if (targetUrl.isEmpty() || !targetUrl.startsWith("http")) {
            val urlIdx = query.indexOf("url=")
            if (urlIdx != -1) {
                val afterUrl = query.substring(urlIdx + 4)
                val endIdx = listOf(afterUrl.indexOf("&cookie="), afterUrl.indexOf("&isAniFam=")).filter { it != -1 }.minOrNull() ?: -1
                val rawUrl = if (endIdx != -1) afterUrl.substring(0, endIdx) else afterUrl
                targetUrl = try { java.net.URLDecoder.decode(rawUrl, "UTF-8") } catch (_: Exception) { rawUrl }
            }
        }
        if (cookie.isEmpty()) {
            val cookieIdx = query.indexOf("cookie=")
            if (cookieIdx != -1) {
                val afterCookie = query.substring(cookieIdx + 7)
                val endIdx = afterCookie.indexOf("&isAniFam=")
                val rawCookie = if (endIdx != -1) afterCookie.substring(0, endIdx) else afterCookie
                cookie = try { java.net.URLDecoder.decode(rawCookie, "UTF-8") } catch (_: Exception) { rawCookie }
            }
        }

        if (targetUrl.isEmpty()) {
            sendResponse(socket, 400, "{\"error\": \"Missing url parameter\"}")
            return
        }

        val isAniFam = query.contains("isAniFam=true", ignoreCase = true) ||
                qParams["isAniFam"]?.toBoolean() == true ||
                targetUrl.contains("zokoanime", ignoreCase = true) ||
                targetUrl.contains("dramahot", ignoreCase = true) ||
                targetUrl.contains("anifam", ignoreCase = true) ||
                targetUrl.contains("shiora", ignoreCase = true) ||
                targetUrl.contains("embermeadow", ignoreCase = true) ||
                targetUrl.contains("megaplay", ignoreCase = true) ||
                targetUrl.contains("laggedduringcutscene", ignoreCase = true) ||
                targetUrl.contains("anipixcdn", ignoreCase = true)

        val isCastle = query.contains("isCastle=true", ignoreCase = true) ||
                qParams["isCastle"]?.toBoolean() == true ||
                targetUrl.contains("fcxmb.com", ignoreCase = true) ||
                targetUrl.contains("hwnou.com", ignoreCase = true)

        val clientHost = clientHeaders["host"]?.ifBlank { null }
            ?: run {
                val localIp = socket.localAddress?.hostAddress
                if (!localIp.isNullOrBlank() && localIp != "0.0.0.0" && localIp != "::") {
                    "$localIp:${socket.localPort}"
                } else {
                    "${com.example.cast.CastForegroundService.getWifiIpAddress()}:${socket.localPort}"
                }
            }

        val requestBuilder = Request.Builder().url(targetUrl)

        // Domain defaults for MovieBox / AniFam servers
        var defaultUserAgent = if (isAniFam) "okhttp/4.12.0" else "MovieBox/4.0.02 (Android 14; Pixel 6)"
        var defaultReferer: String? = null
        var defaultOrigin: String? = null

        if (isAniFam) {
            when {
                targetUrl.contains("shiora", ignoreCase = true) ||
                targetUrl.contains("embermeadow", ignoreCase = true) ||
                targetUrl.contains("megaplay", ignoreCase = true) ||
                targetUrl.contains("laggedduringcutscene", ignoreCase = true) -> {
                    defaultReferer = "https://megaplay.buzz/"
                    defaultOrigin = "https://megaplay.buzz"
                    defaultUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
                }
                targetUrl.contains("anipixcdn", ignoreCase = true) -> {
                    defaultUserAgent = "okhttp/4.12.0"
                }
                else -> {
                    defaultReferer = "https://zokoanime.video/"
                    defaultOrigin = "https://zokoanime.video"
                    defaultUserAgent = "okhttp/4.12.0"
                }
            }
        }

        // Parse custom headers passed from media_headers/cookie
        val actualCookies = mutableListOf<String>()
        var customUserAgent: String? = null
        var customReferer: String? = null
        var customOrigin: String? = null
        var customMbToken: String? = null

        if (cookie.isNotBlank()) {
            com.example.download.DownloadHeaders.splitCookieDirectives(cookie).forEach { pair ->
                if (pair.contains("=")) {
                    val parts = pair.split("=", limit = 2)
                    val k = parts[0].trim()
                    val v = parts[1].trim()
                    when {
                        k.equals("User-Agent", ignoreCase = true) -> customUserAgent = v
                        k.equals("Referer", ignoreCase = true) -> customReferer = v
                        k.equals("Origin", ignoreCase = true) -> customOrigin = v
                        k.equals("X-MB-Token", ignoreCase = true) -> customMbToken = v
                        else -> actualCookies.add("$k=$v")
                    }
                } else if (pair.isNotEmpty()) {
                    actualCookies.add(pair)
                }
            }
        }

        val finalUserAgent = customUserAgent ?: defaultUserAgent
        val finalReferer = customReferer ?: defaultReferer
        val finalOrigin = customOrigin ?: defaultOrigin

        requestBuilder.header("User-Agent", finalUserAgent)
        if (!finalReferer.isNullOrBlank()) {
            requestBuilder.header("Referer", finalReferer)
        }
        if (!finalOrigin.isNullOrBlank()) {
            requestBuilder.header("Origin", finalOrigin)
        }
        if (!customMbToken.isNullOrBlank()) {
            requestBuilder.header("X-MB-Token", customMbToken!!)
        }
        if (actualCookies.isNotEmpty()) {
            requestBuilder.header("Cookie", actualCookies.joinToString("; "))
        }

        val rangeHeader = clientHeaders["range"]
        if (!rangeHeader.isNullOrBlank()) {
            requestBuilder.header("Range", rangeHeader)
        }

        if (method.equals("HEAD", ignoreCase = true)) {
            requestBuilder.head()
        }

        try {
            val response = castOkHttpClient.newCall(requestBuilder.build()).execute()
            response.use { resp ->
                val code = resp.code
                val rawContentType = resp.header("Content-Type")
                val effectiveUrl = resp.request.url.toString()
                val isM3u8 = targetUrl.contains(".m3u8", ignoreCase = true) ||
                        effectiveUrl.contains(".m3u8", ignoreCase = true) ||
                        rawContentType?.contains("mpegurl", ignoreCase = true) == true ||
                        rawContentType?.contains("m3u8", ignoreCase = true) == true

                val contentType = when {
                    isM3u8 -> "application/x-mpegURL"
                    rawContentType?.startsWith("image/", ignoreCase = true) == true ||
                    rawContentType?.startsWith("text/", ignoreCase = true) == true -> "video/MP2T"
                    rawContentType.isNullOrBlank() -> if (targetUrl.contains(".m3u8", ignoreCase = true)) "application/x-mpegURL" else "video/mp4"
                    else -> rawContentType
                }

                val body = resp.body
                if (isM3u8 && resp.isSuccessful && !method.equals("HEAD", ignoreCase = true) && body != null) {
                    val rawContent = body.string()
                    val rewritten = rewriteM3u8Playlist(rawContent, effectiveUrl, clientHost, isAniFam, cookie, isCastle)
                    val rewrittenBytes = rewritten.toByteArray(StandardCharsets.UTF_8)

                    val sb = StringBuilder()
                    sb.append("HTTP/1.1 ").append(code).append(" ").append(resp.message.ifBlank { "OK" }).append("\r\n")
                    sb.append("Content-Type: application/x-mpegURL\r\n")
                    sb.append("Content-Length: ").append(rewrittenBytes.size).append("\r\n")
                    sb.append("Access-Control-Allow-Origin: *\r\n")
                    sb.append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n")
                    sb.append("Access-Control-Allow-Headers: Range, Origin, Accept, Content-Type, Authorization\r\n")
                    sb.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n")
                    sb.append("Connection: close\r\n\r\n")

                    output.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
                    output.write(rewrittenBytes)
                    output.flush()
                    return
                }

                val contentLength = body?.contentLength() ?: -1L
                val sb = StringBuilder()
                sb.append("HTTP/1.1 ").append(code).append(" ").append(resp.message.ifBlank { "OK" }).append("\r\n")
                sb.append("Content-Type: ").append(contentType).append("\r\n")
                if (contentLength >= 0) {
                    sb.append("Content-Length: ").append(contentLength).append("\r\n")
                }
                sb.append("Accept-Ranges: bytes\r\n")
                resp.header("Content-Range")?.let {
                    sb.append("Content-Range: ").append(it).append("\r\n")
                }
                sb.append("Access-Control-Allow-Origin: *\r\n")
                sb.append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n")
                sb.append("Access-Control-Allow-Headers: Range, Origin, Accept, Content-Type, Authorization\r\n")
                sb.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n")
                sb.append("Connection: close\r\n\r\n")

                output.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
                output.flush()

                if (!method.equals("HEAD", ignoreCase = true) && body != null) {
                    val inputStream = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    var bytesRead: Int
                    try {
                        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                        }
                        output.flush()
                    } catch (_: Exception) {
                        // Client TV closed or paused socket (e.g. seek, cancel) - clean exit
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("LocalCastProxy", "Cast proxy stream error: ${e.message}")
        }
    }

    private fun resolveUrl(base: String, relativeOrAbsolute: String): String {
        val trimmed = relativeOrAbsolute.trim()
        val resolved = try {
            val baseUri = java.net.URI(base)
            baseUri.resolve(trimmed).toString()
        } catch (_: Exception) {
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                val baseNoQuery = base.substringBefore("?")
                val lastSlash = baseNoQuery.lastIndexOf('/')
                if (lastSlash != -1) {
                    baseNoQuery.substring(0, lastSlash + 1) + trimmed
                } else {
                    trimmed
                }
            }
        }
        val baseQuery = base.substringAfter('?', "")
        return if (baseQuery.isNotEmpty() && !trimmed.startsWith("http://") && !trimmed.startsWith("https://") && !resolved.contains("?")) {
            "$resolved?$baseQuery"
        } else {
            resolved
        }
    }

    private fun rewriteM3u8Playlist(
        playlistContent: String,
        targetUrl: String,
        clientHost: String,
        isAniFam: Boolean,
        cookie: String,
        isCastle: Boolean = false
    ): String {
        val proxyBase = "http://$clientHost/cast-proxy"
        val encodedCookie = if (cookie.isNotBlank()) java.net.URLEncoder.encode(cookie, "UTF-8") else ""
        val cookieParam = if (encodedCookie.isNotEmpty()) "&cookie=$encodedCookie" else ""
        val aniFamParam = if (isAniFam) "&isAniFam=true" else ""

        val sb = StringBuilder()
        playlistContent.lines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                sb.append("\n")
            } else if (trimmed.startsWith("#")) {
                if (trimmed.contains("URI=", ignoreCase = true)) {
                    val replacedLine = Regex("""URI=["']?([^"',\s>]+)["']?""", RegexOption.IGNORE_CASE).replace(trimmed) { matchResult ->
                        val originalUri = matchResult.groupValues[1]
                        val resolved = resolveUrl(targetUrl, originalUri)
                        val proxied = if (isCastle) resolved else "$proxyBase?url=${java.net.URLEncoder.encode(resolved, "UTF-8")}$aniFamParam$cookieParam"
                        """URI="$proxied""""
                    }
                    sb.append(replacedLine).append("\n")
                } else {
                    sb.append(line).append("\n")
                }
            } else {
                val resolved = resolveUrl(targetUrl, trimmed)
                val segmentUrl = if (isCastle) resolved else "$proxyBase?url=${java.net.URLEncoder.encode(resolved, "UTF-8")}$aniFamParam$cookieParam"
                sb.append(segmentUrl).append("\n")
            }
        }
        return sb.toString()
    }

    fun sendResponse(socket: Socket, statusCode: Int, body: String, contentType: String = "application/json; charset=utf-8") {
        val output: OutputStream = socket.getOutputStream()
        val bodyBytes = if (contentType.startsWith("image/")) {
            body.toByteArray(Charsets.ISO_8859_1)
        } else {
            body.toByteArray(StandardCharsets.UTF_8)
        }
        val responseHeaders = "HTTP/1.1 $statusCode OK\r\n" +
                "Content-Type: $contentType\r\n" +
                "Content-Length: ${bodyBytes.size}\r\n" +
                "Connection: close\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "\r\n"
        output.write(responseHeaders.toByteArray(StandardCharsets.UTF_8))
        output.write(bodyBytes)
        output.flush()
    }
}
