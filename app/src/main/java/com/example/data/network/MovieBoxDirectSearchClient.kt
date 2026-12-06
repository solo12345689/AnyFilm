package com.example.data.network

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.data.model.MovieSubject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Lightweight direct MovieBox search client that communicates straight with upstream
 * without requiring LocalMovieBoxServer (port 3000) to be running.
 */
object MovieBoxDirectSearchClient {

    private const val TAG = "MovieBoxDirectSearch"
    private const val BASE_URL = "https://api.inmoviebox.com"
    private const val SIGN_KEY = "76iRl07s0xSN9jqmEWAt79EBJZulIQIsV64FZr2O"

    private val client = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun searchFirstMatch(context: Context, query: String, isTvShow: Boolean? = null): MovieSubject? {
        if (query.isBlank()) return null
        return try {
            val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)
            val region = prefs.getString("custom_local_iso", "")?.takeIf { it.isNotEmpty() }?.uppercase() ?: "IN"
            val payload = JSONObject().apply {
                put("keyword", query)
                put("page", 1)
                put("pageSize", 10)
            }.toString()

            val raw = executeSignedRequest(
                context = context,
                method = "POST",
                endpoint = "/wefeed-mobile-bff/subject-api/search",
                bodyString = payload,
                region = region
            ) ?: return null

            val root = JSONObject(raw)
            val data = root.optJSONObject("data") ?: return null
            val arr: JSONArray = data.optJSONArray("items")
                ?: data.optJSONArray("list")
                ?: data.optJSONArray("subjects")
                ?: return null

            val normalizedQuery = normalizeTitle(query)
            var bestPartial: MovieSubject? = null

            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val title = item.optString("title").ifBlank { item.optString("name") }
                if (title.isBlank()) continue

                val subjectType = item.optInt("subjectType", 1)
                val itemIsTv = subjectType == 2
                if (isTvShow != null && itemIsTv != isTvShow) continue

                val subjectId = item.optString("subjectId").ifBlank { item.optString("id") }
                if (subjectId.isBlank()) continue

                val coverObj = item.optJSONObject("cover")
                val poster = coverObj?.optString("url")
                    ?.ifBlank { item.optString("poster") }
                    ?: item.optString("poster")

                val subject = MovieSubject(
                    id = subjectId,
                    name = title,
                    poster = poster,
                    isTvShow = itemIsTv,
                    rating = item.optString("imdbRatingValue").takeIf { it.isNotBlank() },
                    year = item.optString("releaseDate").take(4).takeIf { it.isNotBlank() }
                )

                val normalizedTitle = normalizeTitle(title)
                if (normalizedTitle == normalizedQuery) {
                    return subject
                }
                if (bestPartial == null &&
                    (normalizedTitle.contains(normalizedQuery) || normalizedQuery.contains(normalizedTitle))
                ) {
                    bestPartial = subject
                }
            }
            bestPartial
        } catch (e: Exception) {
            Log.w(TAG, "Direct MovieBox search failed: ${e.message}")
            null
        }
    }

    private fun executeSignedRequest(
        context: Context,
        method: String,
        endpoint: String,
        bodyString: String,
        region: String
    ): String? {
        val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)
        var token = prefs.getString("user_auth_token", null)
            ?: prefs.getString("visitor_token_$region", null)
            ?: prefs.getString("visitor_token", null)

        if (token.isNullOrBlank() && endpoint != "/wefeed-mobile-bff/user-api/visitor-login") {
            token = bootstrapGuestToken(context, region)
        }

        val timestamp = System.currentTimeMillis().toString()
        val clientToken = "$timestamp,${md5(timestamp.reversed())}"
        val httpUrl = "$BASE_URL$endpoint".toHttpUrl().newBuilder()
            .addQueryParameter("host", "api.inmoviebox.com")
            .build()

        val sortedQuery = httpUrl.queryParameterNames.sorted().joinToString("&") { name ->
            "$name=${httpUrl.queryParameter(name) ?: ""}"
        }
        val bodyBytes = bodyString.toByteArray(Charsets.UTF_8)
        val bodyLength = if (bodyString.isNotEmpty()) bodyBytes.size.toString() else ""
        val bodyHash = if (bodyString.isNotEmpty()) {
            md5Bytes(bodyBytes.copyOfRange(0, minOf(bodyBytes.size, 102400)))
        } else ""

        val canonicalPath = httpUrl.encodedPath + if (sortedQuery.isNotEmpty()) "?$sortedQuery" else ""
        val accept = "application/json"
        val contentType = "application/json;charset=UTF-8"
        val canonicalString = "$method\n$accept\n$contentType\n$bodyLength\n$timestamp\n$bodyHash\n$canonicalPath"

        val keyBytes = try {
            Base64.decode(SIGN_KEY, Base64.DEFAULT)
        } catch (_: Exception) {
            SIGN_KEY.toByteArray()
        }
        val signatureHeader = "$timestamp|2|${Base64.encodeToString(hmacMd5(keyBytes, canonicalString.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)}"

        val deviceId = getOrCreateDeviceId(context, region)
        val clientInfoJson = JSONObject().apply {
            put("package_name", "com.community.oneroom")
            put("version_name", "4.0.02")
            put("version_code", 50020126)
            put("os", "android")
            put("os_version", "14")
            put("install_ch", "ps")
            put("device_id", deviceId)
            put("install_store", "ps")
            put("gaid", "")
            put("brand", "Google")
            put("model", "Pixel 6")
            put("system_language", "en")
            put("net", "wifi")
            put("region", region)
            put("timezone", "Asia/Kolkata")
            put("sp_code", prefs.getString("sp_code", "40401") ?: "40401")
        }.toString()

        val requestBody = if (method == "POST" || method == "PUT") {
            bodyString.toRequestBody(contentType.toMediaTypeOrNull())
        } else null

        val reqBuilder = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", "MovieBox/4.0.02 (Android 14; Pixel 6)")
            .header("Accept", accept)
            .header("Content-Type", contentType)
            .header("X-Sign-Version", "2.0")
            .header("appid", "4U01pxRu278GqCZKY9")
            .header("region", region)
            .header("lang", "en")
            .header("os", "android")
            .header("X-Timestamp", timestamp)
            .header("Referer", "https://api.inmoviebox.com/")
            .header("X-Client-Token", clientToken)
            .header("x-tr-signature", signatureHeader)
            .header("X-Play-Mode", "2")
            .header("X-Client-Info", clientInfoJson)
            .method(method, requestBody)

        if (!token.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $token")
                .header("X-Client-Status", "0")
        } else {
            reqBuilder.header("X-Client-Status", "1")
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val resBody = resp.body?.string() ?: ""
            if (resp.code == 401 && endpoint != "/wefeed-mobile-bff/user-api/visitor-login") {
                val refreshed = bootstrapGuestToken(context, region)
                if (!refreshed.isNullOrBlank()) {
                    return executeSignedRequest(context, method, endpoint, bodyString, region)
                }
            }
            return if (resp.isSuccessful) resBody else null
        }
    }

    private fun bootstrapGuestToken(context: Context, region: String): String? {
        return try {
            val deviceId = getOrCreateDeviceId(context, region)
            val payload = JSONObject().apply {
                put("device_id", deviceId)
                put("deviceId", deviceId)
            }.toString()
            val raw = executeSignedRequest(
                context = context,
                method = "POST",
                endpoint = "/wefeed-mobile-bff/user-api/visitor-login",
                bodyString = payload,
                region = region
            ) ?: return null
            val token = JSONObject(raw).optJSONObject("data")?.optString("token")
            if (!token.isNullOrBlank()) {
                context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("visitor_token_$region", token)
                    .putString("visitor_token", token)
                    .apply()
            }
            token
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrCreateDeviceId(context: Context, region: String): String {
        val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)
        val key = if (region == "IN") "device_id" else "device_id_$region"
        var id = prefs.getString(key, null)
        if (id.isNullOrBlank()) {
            id = UUID.randomUUID().toString().replace("-", "")
            prefs.edit().putString(key, id).apply()
        }
        return id
    }

    private fun normalizeTitle(title: String): String {
        return title.lowercase().replace(Regex("[^a-z0-9]"), "")
    }

    private fun md5(input: String): String = md5Bytes(input.toByteArray(Charsets.UTF_8))

    private fun md5Bytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun hmacMd5(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(key, "HmacMD5"))
        return mac.doFinal(data)
    }
}
