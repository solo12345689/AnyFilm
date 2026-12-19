package com.example.data.network

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Handles MovieBox API request signing (HMAC-MD5 / X-Client-Token),
 * regional guest token bootstrapping, JWT expiration checks, and response caching.
 */
class MovieBoxTokenSigner(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val responseCache: ConcurrentHashMap<String, Pair<Long, String>>,
    private val diskCachePrefs: SharedPreferences,
    private val regionalGuestTokens: ConcurrentHashMap<String, String>,
    private val tokenLocks: ConcurrentHashMap<String, Any>
) {

    companion object {
        private const val STOCK_CERT_SHA256 = "03d4b741632d136bc23e2de4c6adcdb7712f1980b619c183221801730bbd0410"
        private const val BUILD_TAG_SALT = "oneroom"
        private const val CLIENT_VERSION_NAME = "4.0.03.0930.03"
        private const val CLIENT_VERSION_CODE = 50020132

        private data class DeviceProfile(
            val brand: String,
            val model: String,
            val osVersion: String,
            val buildId: String,
            val gaid: String
        )

        private val DEVICE_MODELS = listOf(
            "Samsung" to "SM-S918B",
            "Samsung" to "SM-A546E",
            "Samsung" to "SM-M346B",
            "Google" to "Pixel 7",
            "Google" to "Pixel 8",
            "OnePlus" to "CPH2449",
            "OnePlus" to "NE2215",
            "Xiaomi" to "23049PCD8G",
            "Redmi" to "23078RKD5C",
            "Redmi" to "22101316G",
            "POCO" to "2311DRK48G",
            "Nothing" to "A065",
            "realme" to "RMX3741",
            "motorola" to "XT2343-2"
        )

        private val ANDROID_BUILDS = listOf(
            "11" to "RP1A.200720.011",
            "12" to "SP1A.210812.016",
            "13" to "TQ2A.230405.003",
            "13" to "TQ3A.230805.001",
            "14" to "UP1A.231005.007",
            "14" to "AP2A.240805.005",
            "15" to "AP3A.241005.015"
        )

        private val HOST_POOL = listOf(
            "https://apig.inmoviebox.com",
            "https://api6.aoneroom.com",
            "https://api5.aoneroom.com",
            "https://api4.aoneroom.com",
            "https://api4sg.aoneroom.com",
            "https://api3.aoneroom.com",
            "https://api6sg.aoneroom.com",
            "https://api.inmoviebox.com"
        )
        private val TV_HOST_POOL = listOf(
            "https://tv.aoneroom.com",
            "https://api6.aoneroom.com",
            "https://api4sg.aoneroom.com",
            "https://api.inmoviebox.com"
        )
        private val RETRY_STATUS_CODES = setOf(403, 406, 407, 429, 500, 502, 503, 504)
        private val TV_RETRY_STATUS_CODES = RETRY_STATUS_CODES + 404

        @Volatile
        private var activeHostIdx = 0

        @Volatile
        private var activeTvHostIdx = 0
    }

    private fun getOrCreateDeviceProfile(prefs: SharedPreferences): DeviceProfile {
        val savedBrand = prefs.getString("mb_profile_brand", null)
        val savedModel = prefs.getString("mb_profile_model", null)
        val savedOs = prefs.getString("mb_profile_os", null)
        val savedBuild = prefs.getString("mb_profile_build", null)
        var savedGaid = prefs.getString("mb_profile_gaid", null)
        if (savedGaid.isNullOrBlank()) {
            savedGaid = java.util.UUID.randomUUID().toString()
            prefs.edit().putString("mb_profile_gaid", savedGaid).apply()
        }
        if (!savedBrand.isNullOrBlank() && !savedModel.isNullOrBlank() &&
            !savedOs.isNullOrBlank() && !savedBuild.isNullOrBlank()
        ) {
            return DeviceProfile(savedBrand, savedModel, savedOs, savedBuild, savedGaid)
        }
        val (brand, model) = DEVICE_MODELS.random()
        val (osVer, buildId) = ANDROID_BUILDS.random()
        prefs.edit()
            .putString("mb_profile_brand", brand)
            .putString("mb_profile_model", model)
            .putString("mb_profile_os", osVer)
            .putString("mb_profile_build", buildId)
            .apply()
        return DeviceProfile(brand, model, osVer, buildId, savedGaid)
    }

    private fun generateXClientBuild(timestampMs: Long): String {
        val randPart = (0..999).random()
        val sec = timestampMs / 1000L
        val ms = (timestampMs % 1000L).toString().padStart(3, '0')
        val stamp = "${sec}${ms}000$randPart"
        val tagHash = md5("$STOCK_CERT_SHA256$BUILD_TAG_SALT$stamp")
        return "$stamp.$tagHash"
    }

    fun makeOfficialRequest(
        method: String,
        endpoint: String,
        queryParams: Map<String, String> = emptyMap(),
        bodyString: String = "",
        targetRegion: String = ""
    ): String {
        val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)
        val spCode = prefs.getString("sp_code", "")?.takeIf { it.isNotEmpty() } ?: "404"
        val region = if (targetRegion.isNotEmpty()) targetRegion.uppercase() else (prefs.getString("custom_local_iso", "")?.takeIf { it.isNotEmpty() }?.uppercase() ?: "IN")

        val timezone = when (region) {
            "AU" -> "Australia/Sydney"
            "DE" -> "Europe/Berlin"
            "NL" -> "Europe/Amsterdam"
            "FR" -> "Europe/Paris"
            "IT" -> "Europe/Rome"
            "MX" -> "America/Mexico_City"
            "ID" -> "Asia/Jakarta"
            "PH" -> "Asia/Manila"
            "MY" -> "Asia/Kuala_Lumpur"
            "BR" -> "America/Sao_Paulo"
            "RU" -> "Europe/Moscow"
            "KE" -> "Africa/Nairobi"
            "NG" -> "Africa/Lagos"
            "CI" -> "Africa/Abidjan"
            "DZ" -> "Africa/Algiers"
            "PK" -> "Asia/Karachi"
            "BD" -> "Asia/Dhaka"
            "US" -> "Australia/Sydney"
            else -> "Asia/Kolkata"
        }

        val isCacheable = (method == "GET" && !endpoint.contains("profile") && !endpoint.contains("see-list-v2")) ||
                endpoint.contains("/subject-api/get") ||
                endpoint.contains("/subject-api/trending") ||
                endpoint.contains("/subject-api/top-rec") ||
                endpoint.contains("/subject-api/search") ||
                endpoint.contains("/subject-api/search-rank") ||
                endpoint.contains("/subject-api/season-info") ||
                endpoint.contains("/subject-api/play-info") ||
                endpoint.contains("/subject-api/get-ext-captions")

        val cacheKey = "$method|$endpoint|${queryParams.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }}|$bodyString|$region|$spCode"

        if (isCacheable) {
            val now = System.currentTimeMillis()
            val cached = responseCache[cacheKey]
            if (cached != null && (now - cached.first) < 300000) {
                return cached.second
            }

            val cachedDiskStr = diskCachePrefs.getString(cacheKey, null)
            if (cachedDiskStr != null) {
                val pipeIndex = cachedDiskStr.indexOf('|')
                if (pipeIndex != -1) {
                    val timeStr = cachedDiskStr.substring(0, pipeIndex)
                    val body = cachedDiskStr.substring(pipeIndex + 1)
                    val timeVal = timeStr.toLongOrNull() ?: 0L
                    if ((now - timeVal) < 300000) {
                        responseCache[cacheKey] = Pair(timeVal, body)
                        return body
                    }
                }
            }
        }

        val nowMs = System.currentTimeMillis()
        val timestamp = nowMs.toString()
        val reversed = timestamp.reversed()
        val clientToken = "$timestamp,${md5(reversed)}"
        val clientBuild = generateXClientBuild(nowMs)

        var actualBodyLength = ""
        var bodyHash = ""
        if (bodyString.isNotEmpty()) {
            val bytes = bodyString.toByteArray(Charsets.UTF_8)
            actualBodyLength = bytes.size.toString()
            val limit = minOf(bytes.size, 102400)
            val subBytes = bytes.copyOfRange(0, limit)
            bodyHash = md5Bytes(subBytes)
        }

        val accept = "application/json"
        val contentType = "application/json;charset=UTF-8"
        val mediaType = contentType.toMediaTypeOrNull()
        val requestBody = if (method == "POST" || method == "PUT") {
            RequestBody.create(mediaType, bodyString)
        } else null

        val lang = when (region) {
            "BR" -> "pt"
            "RU" -> "ru"
            "FR", "CI" -> "fr"
            "IT" -> "it"
            "MX" -> "es"
            "ID" -> "id"
            "DE" -> "de"
            "NL" -> "nl"
            "MY" -> "ms"
            "DZ" -> "ar"
            "PK" -> "ur"
            "BD" -> "bn"
            else -> "en"
        }

        val deviceProfile = getOrCreateDeviceProfile(prefs)
        val userAgent = "com.community.oneroom/$CLIENT_VERSION_CODE " +
            "(Linux; U; Android ${deviceProfile.osVersion}; en_US; ${deviceProfile.model}; " +
            "Build/${deviceProfile.buildId}; Cronet/135.0.7012.3)"

        val clientInfoMap = mapOf(
            "package_name" to "com.community.oneroom",
            "version_name" to CLIENT_VERSION_NAME,
            "version_code" to CLIENT_VERSION_CODE,
            "os" to "android",
            "os_version" to deviceProfile.osVersion,
            "install_ch" to "ps",
            "device_id" to getDeviceId(region),
            "install_store" to "ps",
            "gaid" to deviceProfile.gaid,
            "brand" to deviceProfile.brand,
            "model" to deviceProfile.model,
            "system_language" to lang,
            "net" to "NETWORK_WIFI",
            "region" to region,
            "timezone" to timezone,
            "sp_code" to if (endpoint.contains("/subject-api/resource-position")) "21403" else spCode,
            "X-Play-Mode" to "2",
            "X-Client-Build" to clientBuild
        )

        val clientInfoJson = LocalServerJsonUtils.toJsonString(clientInfoMap)

        val acceptLanguage = when (region) {
            "IN" -> "en-IN,hi-IN;q=0.9,en;q=0.8"
            "AU" -> "en-AU,en;q=0.9"
            "DE" -> "de-DE,de;q=0.9,en;q=0.8"
            "NL" -> "nl-NL,nl;q=0.9,en;q=0.8"
            "FR" -> "fr-FR,fr;q=0.9,en;q=0.8"
            "IT" -> "it-IT,it;q=0.9,en;q=0.8"
            "MX" -> "es-MX,es;q=0.9,en;q=0.8"
            "ID" -> "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7"
            "PH" -> "en-PH,fil-PH;q=0.9,en;q=0.8"
            "MY" -> "ms-MY,ms;q=0.9,en;q=0.8"
            "BR" -> "pt-BR,pt;q=0.9,en;q=0.8"
            "RU" -> "ru-RU,ru;q=0.9,en;q=0.8"
            "KE" -> "en-KE,sw-KE;q=0.9,en;q=0.8"
            "NG" -> "en-NG,en;q=0.9"
            "CI" -> "fr-CI,fr;q=0.9,en;q=0.8"
            "DZ" -> "ar-DZ,fr-DZ;q=0.9,en;q=0.8"
            "PK" -> "ur-PK,en-PK;q=0.9,en;q=0.8"
            "BD" -> "bn-BD,en-BD;q=0.9,en;q=0.8"
            else -> "en-US,en;q=0.9"
        }

        val isTvBff = endpoint.startsWith("/wefeed-tv-bff/")
        val tokenCacheKey = if (isTvBff) "tv_$region" else region
        val tokenPrefKey = if (isTvBff) "tv_visitor_token_$region" else "visitor_token_$region"
        val loginEndpoint = if (isTvBff) "/wefeed-tv-bff/user/visitor-login" else "/wefeed-mobile-bff/user-api/visitor-login"

        val userToken = prefs.getString("user_auth_token", null)
        val isUserLoggedIn = !isTvBff && !userToken.isNullOrEmpty() && !isTokenExpired(userToken)
        var activeToken = if (isUserLoggedIn) userToken else (regionalGuestTokens[tokenCacheKey] ?: prefs.getString(tokenPrefKey, null))

        if (activeToken.isNullOrEmpty() || isTokenExpired(activeToken)) {
            if (endpoint != loginEndpoint) {
                regionalGuestTokens.remove(tokenCacheKey)
                prefs.edit().remove(tokenPrefKey).apply()
                bootstrapGuestToken(region, isTv = isTvBff)
                activeToken = regionalGuestTokens[tokenCacheKey] ?: prefs.getString(tokenPrefKey, null)
            } else {
                activeToken = null
            }
        }

        val regionalIp = getRegionalIp(region)
        val pool = if (isTvBff) TV_HOST_POOL else HOST_POOL
        val startIdx = if (isTvBff) activeTvHostIdx else activeHostIdx
        val retryCodes = if (isTvBff) TV_RETRY_STATUS_CODES else RETRY_STATUS_CODES
        var finalResBody = ""
        var lastBuiltRequest: Request? = null
        var lastResponseCode = 0

        for (offset in pool.indices) {
            val hostIdx = (startIdx + offset) % pool.size
            val baseUrl = pool[hostIdx]
            val fullUrlWithoutQuery = "$baseUrl$endpoint"
            val urlBuilder = fullUrlWithoutQuery.toHttpUrl().newBuilder()
            val hostNetloc = baseUrl.removePrefix("https://").removePrefix("http://")

            if (!queryParams.containsKey("host")) {
                urlBuilder.addQueryParameter("host", hostNetloc)
            }
            queryParams.forEach { (k, v) ->
                urlBuilder.addQueryParameter(k, v)
            }

            val httpUrl = urlBuilder.build()
            val sortedQueryString = httpUrl.queryParameterNames.sorted().joinToString("&") { name ->
                val value = httpUrl.queryParameter(name) ?: ""
                "$name=$value"
            }
            val canonicalPathAndQuery = httpUrl.encodedPath + if (sortedQueryString.isNotEmpty()) "?$sortedQueryString" else ""
            val canonicalString = "$method\n$accept\n$contentType\n$actualBodyLength\n$timestamp\n$bodyHash\n$canonicalPathAndQuery"

            var signatureHeader = ""
            try {
                val keyStr = "76iRl07s0xSN9jqmEWAt79EBJZulIQIsV64FZr2O"
                val keyBytes = try {
                    Base64.decode(keyStr, Base64.DEFAULT)
                } catch (_: Exception) {
                    keyStr.toByteArray()
                }
                val signatureDigest = hmacMd5(keyBytes, canonicalString.toByteArray(Charsets.UTF_8))
                val base64Sig = Base64.encodeToString(signatureDigest, Base64.NO_WRAP)
                signatureHeader = "$timestamp|2|$base64Sig"
            } catch (e: Exception) {
                Log.e("MovieBoxTokenSigner", "Error generating signature", e)
            }

            val reqBuilder = Request.Builder()
                .url(httpUrl)
                .header("User-Agent", userAgent)
                .header("Accept", accept)
                .header("Accept-Language", acceptLanguage)
                .header("Content-Type", contentType)
                .header("X-M-Version", CLIENT_VERSION_NAME)
                .header("X-Sign-Version", "2.0")
                .header("appid", "4U01pxRu278GqCZKY9")
                .header("region", region)
                .header("lang", lang)
                .header("os", "android")
                .header("X-Timestamp", timestamp)
                .header("Referer", "$baseUrl/")
                .header("X-Client-Token", clientToken)
                .header("X-Client-Build", clientBuild)
                .header("x-tr-signature", signatureHeader)
                .header("X-Play-Mode", "2")
                .header("X-Family-Mode", "0")
                .header("X-Idle-Data", "1")
                .header("X-Client-Info", clientInfoJson)

            if (regionalIp.isNotEmpty()) {
                reqBuilder.header("X-Forwarded-For", regionalIp)
                reqBuilder.header("X-Real-IP", regionalIp)
                reqBuilder.header("CF-Connecting-IP", regionalIp)
            }

            if (!activeToken.isNullOrEmpty()) {
                reqBuilder.header("Authorization", "Bearer $activeToken")
                reqBuilder.header("X-Client-Status", "0")
            } else {
                reqBuilder.header("X-Client-Status", "1")
            }

            reqBuilder.method(method, requestBody)
            val builtRequest = reqBuilder.build()
            lastBuiltRequest = builtRequest

            try {
                val response = okHttpClient.newCall(builtRequest).execute()
                lastResponseCode = response.code
                val resBody = response.body?.string() ?: ""

                // Dynamic Token Refresh via x-user response header
                val xUser = response.header("x-user") ?: response.header("X-User")
                if (!xUser.isNullOrEmpty()) {
                    try {
                        val uData = LocalServerJsonUtils.parseJsonToMap(xUser)
                        val t = uData["token"]?.toString()
                        if (!t.isNullOrEmpty()) {
                            if (isUserLoggedIn) {
                                prefs.edit().putString("user_auth_token", t).putString("auth_token", t).apply()
                            } else {
                                regionalGuestTokens[region] = t
                                prefs.edit().putString("visitor_token_$region", t).putString("visitor_token", t).putString("auth_token", t).apply()
                            }
                        }
                    } catch (_: Exception) {}
                }

                response.close()
                finalResBody = resBody

                if (lastResponseCode !in retryCodes) {
                    if (isTvBff) activeTvHostIdx = hostIdx else activeHostIdx = hostIdx
                    break
                }
                Log.w("MovieBoxTokenSigner", "Host $baseUrl returned HTTP $lastResponseCode, failing over...")
            } catch (e: Exception) {
                Log.w("MovieBoxTokenSigner", "Host $baseUrl failed (${e.message}), failing over...")
            }
        }

        var resBody = finalResBody

        // Auto-recover from 401/403 JWT Token Expired by generating a fresh guest token and retrying immediately
        if ((lastResponseCode == 401 || lastResponseCode == 403 || resBody.contains("JWT token has expired") || resBody.contains("\"code\":401") || resBody.contains("\"code\": 401")) && lastBuiltRequest != null) {
            Log.w("MovieBoxTokenSigner", "$lastResponseCode Expired/Rejected Token encountered for $region: bootstrapping a fresh guest token...")
            if (isUserLoggedIn) {
                prefs.edit().remove("user_auth_token").remove("user_info_json").apply()
            }
            regionalGuestTokens.remove(tokenCacheKey)
            val rmEditor = prefs.edit().remove(tokenPrefKey)
            if (!isTvBff) rmEditor.remove("visitor_token").remove("auth_token")
            rmEditor.apply()
            bootstrapGuestToken(region, isTv = isTvBff)
            val freshToken = regionalGuestTokens[tokenCacheKey] ?: prefs.getString(tokenPrefKey, null)
            if (!freshToken.isNullOrEmpty()) {
                val retryReq = lastBuiltRequest.newBuilder()
                    .header("Authorization", "Bearer $freshToken")
                    .header("X-Client-Status", "0")
                    .build()
                try {
                    okHttpClient.newCall(retryReq).execute().use { retryResp ->
                        resBody = retryResp.body?.string() ?: ""
                    }
                } catch (_: Exception) {}
            }
        }

        if (isCacheable && resBody.isNotEmpty() && !resBody.contains("Internal Server Error") && !resBody.contains("JWT token has expired")) {
            val now = System.currentTimeMillis()
            responseCache[cacheKey] = Pair(now, resBody)
            diskCachePrefs.edit()
                .putString(cacheKey, "$now|$resBody")
                .apply()
        }

        return resBody
    }

    fun isTokenExpired(jwt: String?): Boolean {
        if (jwt.isNullOrEmpty()) return true
        if (jwt == "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJ1aWQiOjcwNjU5NDg0MTAyMTM4MTYyMzIsInV0cCI6MSwiZXhwIjoxNzkxNzMyMjMzLCJpYXQiOjE3ODM5NTU5MzN9.7iyEzTj4vWAbOF0oXwNnZ0p3Nc1QaO6K9eMiGFyVfGs") return true
        return try {
            val parts = jwt.split(".")
            if (parts.size < 2) return true
            val payloadBytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            val payload = String(payloadBytes, Charsets.UTF_8)
            val expIdx = payload.indexOf("\"exp\":")
            if (expIdx != -1) {
                val start = expIdx + 6
                val end = payload.indexOfAny(charArrayOf(',', '}'), start)
                val expSec = payload.substring(start, if (end != -1) end else payload.length).trim().toLongOrNull()
                if (expSec != null) {
                    (expSec * 1000) <= (System.currentTimeMillis() + 60000)
                } else false
            } else false
        } catch (_: Exception) {
            true
        }
    }

    private fun getRegionalIp(region: String): String {
        val r1 = (1..254).random()
        val r2 = (1..254).random()
        return when (region.uppercase()) {
            "IN" -> "49.36.$r1.$r2"
            "AU", "US" -> "101.160.$r1.$r2"
            "DE" -> "85.214.$r1.$r2"
            "NL" -> "145.14.$r1.$r2"
            "FR" -> "51.15.$r1.$r2"
            "IT" -> "151.15.$r1.$r2"
            "MX" -> "189.130.$r1.$r2"
            "ID" -> "103.10.$r1.$r2"
            "PH" -> "112.198.$r1.$r2"
            "MY" -> "175.136.$r1.$r2"
            "BR" -> "177.136.$r1.$r2"
            "RU" -> "95.173.$r1.$r2"
            "KE" -> "197.237.$r1.$r2"
            "NG" -> "102.89.$r1.$r2"
            "CI" -> "160.154.$r1.$r2"
            "DZ" -> "197.112.$r1.$r2"
            "PK" -> "111.119.$r1.$r2"
            "BD" -> "103.242.$r1.$r2"
            else -> "49.36.$r1.$r2"
        }
    }

    fun bootstrapGuestToken(targetRegion: String = "", isTv: Boolean = false) {
        val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)
        val region = if (targetRegion.isNotEmpty()) targetRegion.uppercase() else (prefs.getString("custom_local_iso", "")?.takeIf { it.isNotEmpty() }?.uppercase() ?: "IN")
        val lockKey = if (isTv) "tv_$region" else region
        val prefKey = if (isTv) "tv_visitor_token_$region" else "visitor_token_$region"
        val loginEp = if (isTv) "/wefeed-tv-bff/user/visitor-login" else "/wefeed-mobile-bff/user-api/visitor-login"
        val lock = tokenLocks.computeIfAbsent(lockKey) { Any() }

        synchronized(lock) {
            val existing = regionalGuestTokens[lockKey] ?: prefs.getString(prefKey, null)
            if (!existing.isNullOrEmpty() && !isTokenExpired(existing)) {
                regionalGuestTokens[lockKey] = existing
                return
            }

            try {
                Log.i("MovieBoxTokenSigner", "Bootstrapping dynamic guest token via $loginEp for region $region...")
                val devId = getDeviceId(region)
                val visitorPayload = LocalServerJsonUtils.toJsonString(mapOf("device_id" to devId, "deviceId" to devId))

                val rawResponse = makeOfficialRequest(
                    method = "POST",
                    endpoint = loginEp,
                    queryParams = emptyMap(),
                    bodyString = visitorPayload,
                    targetRegion = region
                )

                val map = LocalServerJsonUtils.parseJsonToMap(rawResponse)
                val data = map["data"] as? Map<String, Any?>
                val token = data?.get("token")?.toString()

                if (!token.isNullOrEmpty()) {
                    regionalGuestTokens[lockKey] = token
                    val editor = prefs.edit().putString(prefKey, token)
                    if (!isTv) {
                        editor.putString("visitor_token", token)
                        if (prefs.getString("user_auth_token", null).isNullOrEmpty()) {
                            editor.putString("auth_token", token)
                        }
                    }
                    editor.apply()
                    Log.i("MovieBoxTokenSigner", "Successfully bootstrapped dynamic visitor token for $lockKey: $token")
                } else {
                    Log.e("MovieBoxTokenSigner", "$loginEp did not return a token: $rawResponse")
                }
            } catch (e: Exception) {
                Log.e("MovieBoxTokenSigner", "Error bootstrapping visitor token ($loginEp)", e)
            }
        }
    }

    private fun getDeviceId(targetRegion: String = ""): String {
        val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)
        val region = if (targetRegion.isNotEmpty()) targetRegion.uppercase() else (prefs.getString("custom_local_iso", "")?.takeIf { it.isNotEmpty() }?.uppercase() ?: "IN")
        val key = if (region == "IN") "device_id" else "device_id_$region"
        var deviceId = prefs.getString(key, null)
        if (deviceId.isNullOrEmpty()) {
            deviceId = java.util.UUID.randomUUID().toString().replace("-", "")
            prefs.edit().putString(key, deviceId).apply()
        }
        return deviceId
    }

    private fun md5(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { String.format("%02x", it) }
    }

    private fun md5Bytes(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(bytes)
        return digest.joinToString("") { String.format("%02x", it) }
    }

    private fun hmacMd5(keyBytes: ByteArray, dataBytes: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacMD5")
        val secretKey = SecretKeySpec(keyBytes, "HmacMD5")
        mac.init(secretKey)
        return mac.doFinal(dataBytes)
    }
}
