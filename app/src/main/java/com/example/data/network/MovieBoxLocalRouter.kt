package com.example.data.network

import android.content.Context
import android.util.Log
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * In-process MovieBox API router & response normalizer.
 * Handles signing, guest token bootstrapping, 401 recovery, caching, and JSON mapping
 * without requiring a localhost HTTP server.
 */
class MovieBoxLocalRouter(private val context: Context) {
    companion object {
        private val regionalGuestTokens = ConcurrentHashMap<String, String>()
        private val tokenLocks = ConcurrentHashMap<String, Any>()

        @Volatile
        private var instance: MovieBoxLocalRouter? = null

        fun getInstance(context: Context): MovieBoxLocalRouter {
            return instance ?: synchronized(this) {
                instance ?: MovieBoxLocalRouter(context.applicationContext).also {
                    it.ensureBootstrappedAsync()
                    instance = it
                }
            }
        }
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val moshi = Moshi.Builder().build()
    private val mapAdapter = moshi.adapter(Map::class.java)

    private val okHttpClient = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectionPool(AppDohDns.registerConnectionPool(okhttp3.ConnectionPool(10, 5, TimeUnit.MINUTES)))
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    // Public MovieBox web playback contract (returns full streams + captions, unlike the
    // mobile play-info/v2 API which now serves only the 23-second anti-piracy placeholder).
    private val webOkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @Volatile
    private var webBearerToken: String? = null

    @Volatile
    private var webBearerExpiresAt: Long = 0L

    private val webDetailPathCache = ConcurrentHashMap<String, String>()

    private val responseCache = ConcurrentHashMap<String, Pair<Long, String>>()
    private val diskCachePrefs = context.getSharedPreferences("moviebox_api_cache", Context.MODE_PRIVATE)

    private val tokenSigner = MovieBoxTokenSigner(
        context = context,
        okHttpClient = okHttpClient,
        responseCache = responseCache,
        diskCachePrefs = diskCachePrefs,
        regionalGuestTokens = regionalGuestTokens,
        tokenLocks = tokenLocks
    )

    private fun ensureBootstrappedAsync() {
        scope.launch {
            try {
                val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)
                val userToken = prefs.getString("user_auth_token", null)
                if (isTokenExpired(userToken)) {
                    prefs.edit().remove("user_auth_token").remove("user_info_json").apply()
                }
                val region = prefs.getString("custom_local_iso", "")?.takeIf { it.isNotEmpty() }?.uppercase() ?: "IN"
                val visitorToken = prefs.getString("visitor_token_$region", null) ?: prefs.getString("visitor_token", null)
                if (isTokenExpired(visitorToken)) {
                    regionalGuestTokens.remove(region)
                    prefs.edit().remove("visitor_token_$region").remove("visitor_token").apply()
                    bootstrapGuestToken(region)
                } else if (!visitorToken.isNullOrEmpty()) {
                    regionalGuestTokens[region] = visitorToken
                }
            } catch (e: Exception) {
                Log.e("MovieBoxLocalRouter", "Pre-bootstrap token error", e)
            }
        }
    }
    fun clearCache() {
        responseCache.clear()
        diskCachePrefs.edit().clear().apply()
        regionalGuestTokens.clear()
        val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit()
        editor.remove("visitor_token")
        prefs.all.keys.filter { it.startsWith("visitor_token") || it.startsWith("device_id") }.forEach {
            editor.remove(it)
        }
        editor.apply()
        Log.i("LocalMovieBoxServer", "All caches and regional visitor tokens cleared.")
    }

    fun routeRequest(method: String, path: String, query: String, body: String): Pair<Int, String> {
        return try {
            val qParams = parseQueryParams(query)

            when {
                path == "/clear-cache" -> {
                    clearCache()
                    Pair(200, "{\"code\": 0, \"message\": \"Cache cleared\"}")
                }

                path == "/docs" || path == "/docs/" -> {
                    Pair(200, DocsHtml.getHtml(3000))

                }

                path == "/filter" -> {
                    val channelId = qParams["channelId"] ?: "0"
                    val genre = qParams["genre"] ?: ""
                    val country = qParams["country"] ?: ""
                    val year = qParams["year"] ?: ""
                    val page = qParams["page"]?.toIntOrNull() ?: 1
                    val body = mutableMapOf<String, Any>(
                        "page" to page,
                        "perPage" to 18,
                        "sort" to "ForYou"
                    )
                    val chInt = channelId.toIntOrNull() ?: 0
                    val apiChannelId = when (chInt) {
                        8 -> "1006"
                        in 1..Int.MAX_VALUE -> chInt.toString()
                        else -> ""
                    }
                    if (apiChannelId.isNotEmpty()) body["channelId"] = apiChannelId
                    if (genre.isNotBlank() && !genre.equals("All", ignoreCase = true)) body["genre"] = genre
                    if (country.isNotBlank() && !country.equals("All", ignoreCase = true)) body["country"] = country
                    if (year.isNotBlank() && !year.equals("All", ignoreCase = true)) body["year"] = year

                    fun fetchList(reqBody: Map<String, Any>): List<Map<String, Any?>> {
                        return try {
                            val r = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/list", emptyMap(), toJsonString(reqBody))
                            val d = (parseJsonToMap(r)["data"] as? Map<String, Any?>) ?: emptyMap()
                            (d["items"] ?: d["list"] ?: d["subjects"]) as? List<Map<String, Any?>> ?: emptyList()
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }

                    var rawItems = fetchList(body)
                    if (rawItems.isEmpty() && apiChannelId.isNotEmpty()) {
                        val noChannelBody = body.toMutableMap()
                        noChannelBody.remove("channelId")
                        rawItems = fetchList(noChannelBody)
                    }
                    val mapped = rawItems
                        .map { ((it["subject"] ?: it["info"]) as? Map<String, Any?>) ?: it }
                        .filterNot { isAdultOr18PlusItem(it) }
                        .mapNotNull { mapItem(it) }
                    Pair(200, toJsonString(mapOf("code" to 200, "items" to mapped)))
                }

                path == "/staff" -> {
                    val staffId = qParams["staffId"] ?: ""
                    val infoRaw = try {
                        makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/staff-info", mapOf("staffId" to staffId))
                    } catch (_: Exception) { "{}" }
                    val listRaw = try {
                        makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/staff-subject-list", mapOf("staffId" to staffId, "page" to "1", "perPage" to "50"))
                    } catch (_: Exception) { "{}" }
                    val infoData = (parseJsonToMap(infoRaw)["data"] as? Map<String, Any?>) ?: emptyMap()
                    val listData = (parseJsonToMap(listRaw)["data"] as? Map<String, Any?>) ?: emptyMap()
                    val rawItems = (listData["items"] ?: listData["list"] ?: listData["subjects"]) as? List<Map<String, Any?>> ?: emptyList()
                    val filmography = rawItems.mapNotNull { mapItem(it) }
                    val avatar = when (val av = infoData["avatar"] ?: infoData["avatarUrl"] ?: infoData["image"]) {
                        is Map<*, *> -> av["url"]?.toString() ?: ""
                        is String -> av
                        else -> ""
                    }
                    Pair(200, toJsonString(mapOf(
                        "code" to 200,
                        "staffId" to staffId,
                        "name" to (infoData["name"] ?: infoData["staffName"] ?: "").toString(),
                        "role" to (infoData["role"] ?: infoData["staffType"] ?: "Actor").toString(),
                        "avatar" to avatar,
                        "bio" to (infoData["description"] ?: infoData["intro"] ?: infoData["bio"] ?: "").toString(),
                        "filmography" to filmography
                    )))
                }

                path == "/collection" -> {
                    val id = qParams["id"] ?: ""
                    val kind = qParams["kind"] ?: "COLLECTION"
                    val title = qParams["title"] ?: "Collection"
                    val raw = when {
                        kind.equals("RANKING", ignoreCase = true) -> {
                            makeOfficialRequest("GET", "/wefeed-mobile-bff/tab/ranking-list", mapOf("rankingListId" to id, "page" to "1", "perPage" to "30"))
                        }
                        kind.equals("PLAYLIST", ignoreCase = true) -> {
                            makeOfficialRequest("GET", "/wefeed-mobile-bff/playlist/content", mapOf("id" to id, "page" to "1", "perPage" to "30"))
                        }
                        kind.equals("CATEGORY", ignoreCase = true) -> {
                            val catBody = toJsonString(mapOf("type" to id, "page" to 1, "perPage" to 30))
                            makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/genre-top", emptyMap(), catBody)
                        }
                        else -> {
                            val postBody = toJsonString(mapOf("opId" to id, "id" to id, "page" to 1, "perPage" to 30))
                            val opRaw = try {
                                makeOfficialRequest("POST", "/wefeed-mobile-bff/operating-module/item-list", emptyMap(), postBody)
                            } catch (_: Exception) { "{}" }
                            val opList = ((parseJsonToMap(opRaw)["data"] as? Map<*, *>)?.get("items") as? List<*>)
                            if (!opList.isNullOrEmpty()) opRaw else {
                                val plRaw = try {
                                    makeOfficialRequest("GET", "/wefeed-mobile-bff/playlist/content", mapOf("id" to id, "page" to "1", "perPage" to "30"))
                                } catch (_: Exception) { "{}" }
                                val plData = (parseJsonToMap(plRaw)["data"] as? Map<*, *>)
                                val plList = (plData?.get("items") ?: plData?.get("list")) as? List<*>
                                if (!plList.isNullOrEmpty()) plRaw else {
                                    try {
                                        val catBody = toJsonString(mapOf("type" to id, "page" to 1, "perPage" to 30))
                                        makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/genre-top", emptyMap(), catBody)
                                    } catch (_: Exception) { "{}" }
                                }
                            }
                        }
                    }
                    val data = (parseJsonToMap(raw)["data"] as? Map<String, Any?>) ?: emptyMap()
                    val rawItems = (data["items"] ?: data["list"] ?: data["subjects"] ?: data["subjectList"]) as? List<Map<String, Any?>> ?: emptyList()
                    val mapped = rawItems.mapNotNull {
                        val sub = (it["subject"] ?: it["info"]) as? Map<String, Any?>
                        mapItem(sub ?: it)
                    }
                    val bannerUrl = when (val b = data["banner"] ?: data["cover"] ?: data["image"]) {
                        is Map<*, *> -> b["url"]?.toString() ?: ""
                        is String -> b
                        else -> mapped.firstOrNull()?.get("backdrop")?.toString() ?: mapped.firstOrNull()?.get("poster")?.toString() ?: ""
                    }
                    Pair(200, toJsonString(mapOf(
                        "code" to 200,
                        "title" to ((data["title"] ?: data["desc"])?.toString()?.takeIf { it.isNotBlank() } ?: title),
                        "bannerUrl" to bannerUrl,
                        "items" to mapped
                    )))
                }

                path == "/user-info" -> {
                    val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)

                    val userToken = prefs.getString("user_auth_token", null)

                    if (userToken.isNullOrEmpty() || isTokenExpired(userToken)) {
                        Pair(200, "{\"logged_in\": false, \"mode\": \"Guest Access\", \"session_id\": \"local_session\"}")

                    } else {
                        val rawProfile = try {
                            makeOfficialRequest("GET", "/wefeed-mobile-bff/user-api/profile/v2")

                        } catch(e: Exception) { "" }

                        val responseMap = try {
                            parseJsonToMap(rawProfile)

                        } catch(e: Exception) { emptyMap() }

                        val userMap = responseMap["data"] as? Map<String, Any?> ?: run {
                            val userInfoJson = prefs.getString("user_info_json", null)

                            if (!userInfoJson.isNullOrEmpty()) {
                                try {
                                    parseJsonToMap(userInfoJson)

                                } catch (e: Exception) { null }

                            } else null

                        }

                        val userInfo = userMap?.get("userInfo") as? Map<String, Any?>

                        val rawNickname = (userInfo?.get("nickname") ?: userMap?.get("nickname") ?: "").toString()

                        val rawUsername = (userInfo?.get("username") ?: userMap?.get("userName") ?: "").toString()

                        if (userMap == null || rawNickname.startsWith("Tourist ") || rawUsername.startsWith("Tourist ")) {
                            prefs.edit().remove("user_auth_token").remove("user_info_json").apply()

                            Pair(200, "{\"logged_in\": false, \"mode\": \"Guest Access\", \"session_id\": \"local_session\"}")

                        } else {
                            val vipInfo = userMap?.get("vipInfo") as? Map<String, Any?>

                            val mySubject = userMap?.get("mySubject") as? Map<String, Any?>

                            val favoriteInfo = userMap?.get("favoriteInfo") as? Map<String, Any?>

                            val targetUser = mapOf(

                                "username" to (userInfo?.get("username") ?: userMap?.get("userName") ?: rawNickname.ifEmpty { "User" }),

                                "nickname" to rawNickname.ifEmpty { "User" },

                                "avatar" to (userInfo?.get("avatar") ?: userMap?.get("avatarUrl") ?: ""),

                                "email" to (userInfo?.get("mail") ?: userMap?.get("email") ?: ""),

                                "vip" to (if (vipInfo?.get("isActive") == true || userMap?.get("vip")?.toString()?.toDoubleOrNull()?.toInt() == 1) 1 else 0),

                                "userId" to (userInfo?.get("userId") ?: userMap?.get("userId") ?: ""),

                                "vipExpire" to (vipInfo?.get("expiryDate") ?: ""),

                                "vipDaysLeft" to (vipInfo?.get("daysLeft")?.toString()?.toDoubleOrNull()?.toInt() ?: 0),

                                "vipPoint" to (vipInfo?.get("point")?.toString()?.toDoubleOrNull()?.toInt() ?: 0),

                                "wantToSeeCount" to (mySubject?.get("wantToSeeCount")?.toString()?.toDoubleOrNull()?.toInt() ?: 0),

                                "haveSeenCount" to (mySubject?.get("haveSeenCount")?.toString()?.toDoubleOrNull()?.toInt() ?: 0),

                                "favoriteCount" to (favoriteInfo?.get("favoriteCount")?.toString()?.toDoubleOrNull()?.toInt() ?: 0)

                            )

                            val responseObj = mapOf(

                                "logged_in" to true,

                                "mode" to "Official Account",

                                "user" to targetUser,

                                "session_id" to "local_session"

                            )

                            Pair(200, toJsonString(responseObj))

                        }

                    }

                }

                path == "/request-otp" -> {
                    val requestMap = parseJsonToMap(body)

                    val account = requestMap["account"]?.toString() ?: ""

                    val type = requestMap["type"]?.toString()?.toDoubleOrNull()?.toInt() ?: 1

                    val payload = mutableMapOf<String, Any>(

                        "package_name" to "com.community.mbox.in",

                        "type" to type,

                        "mail" to account,

                        "authType" to 1

                    )

                    val payloadString = toJsonString(payload)

                    val rawResponse = makeOfficialRequest("POST", "/wefeed-mobile-bff/user-api/get-sms-code", emptyMap(), payloadString)

                    val responseMap = parseJsonToMap(rawResponse)

                    val code = responseMap["code"]?.toString()?.toDoubleOrNull()?.toInt() ?: -1

                    if (code == 0 || code == 200) {
                        Pair(200, "{\"status\": \"success\", \"msg\": \"OTP Sent\"}")

                    } else {
                        val msg = responseMap["msg"]?.toString() ?: responseMap["message"]?.toString() ?: "Failed to send OTP"

                        Pair(400, "{\"status\": \"error\", \"message\": \"$msg\"}")

                    }

                }

                path == "/login" -> {
                    val requestMap = parseJsonToMap(body)

                    val account = requestMap["account"]?.toString() ?: ""

                    val password = requestMap["password"]?.toString() ?: ""

                    val authType = requestMap["authType"]?.toString()?.toDoubleOrNull()?.toInt() ?: 1

                    val hashedPwd = md5(password)

                    val payload = mutableMapOf<String, Any>(

                        "password" to hashedPwd,

                        "package_name" to "com.community.mbox.in",

                        "authType" to 1,

                        "type" to 0,

                        "mail" to account

                    )

                    val payloadString = toJsonString(payload)

                    val rawResponse = makeOfficialRequest("POST", "/wefeed-mobile-bff/user-api/login", emptyMap(), payloadString)

                    val responseMap = parseJsonToMap(rawResponse)

                    val code = responseMap["code"]?.toString()?.toDoubleOrNull()?.toInt() ?: -1

                    val data = responseMap["data"] as? Map<String, Any?>

                    val token = data?.get("token")?.toString()

                    if ((code == 0 || code == 200) && !token.isNullOrEmpty()) {
                        val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)

                        prefs.edit()

                            .putString("user_auth_token", token)

                            .putString("auth_token", token)

                            .putString("user_info_json", toJsonString(data))

                            .apply()

                        val avatar = (data["avatarUrl"] ?: data["avatar"] ?: "").toString()

                        val targetResponse = mapOf(

                            "status" to "success",

                            "user" to mapOf(

                                "username" to (data["userName"] ?: data["nickname"] ?: account),

                                "nickname" to (data["nickname"] ?: account),

                                "avatar" to avatar,

                                "email" to (data["email"] ?: account),

                                "vip" to (data["vip"] ?: 0),

                                "userId" to (data["userId"] ?: "")

                            )

                        )

                        Pair(200, toJsonString(targetResponse))

                    } else {
                        val msg = responseMap["msg"]?.toString() ?: responseMap["message"]?.toString() ?: "Login failed"

                        Pair(400, "{\"status\": \"error\", \"message\": \"$msg\"}")

                    }

                }

                path == "/register" -> {
                    val requestMap = parseJsonToMap(body)

                    val account = requestMap["account"]?.toString() ?: ""

                    val password = requestMap["password"]?.toString() ?: ""

                    val otp = requestMap["otp"]?.toString() ?: ""

                    val authType = requestMap["authType"]?.toString()?.toDoubleOrNull()?.toInt() ?: 1

                    val hashedPwd = md5(password)

                    val payload = mutableMapOf<String, Any>(

                        "password" to hashedPwd,

                        "verificationCode" to otp,

                        "package_name" to "com.community.mbox.in",

                        "authType" to 1,

                        "type" to 1,

                        "mail" to account

                    )

                    val payloadString = toJsonString(payload)

                    android.util.Log.d("LocalMovieBoxServer", "Register payload: $payloadString")

                    val rawResponse = makeOfficialRequest("POST", "/wefeed-mobile-bff/user-api/register", emptyMap(), payloadString)

                    android.util.Log.d("LocalMovieBoxServer", "Register rawResponse: $rawResponse")

                    val responseMap = parseJsonToMap(rawResponse)

                    val code = responseMap["code"]?.toString()?.toDoubleOrNull()?.toInt() ?: -1

                    val data = responseMap["data"] as? Map<String, Any?>

                    if (code == 0 || code == 200) {
                        val token = data?.get("token")?.toString()

                        if (!token.isNullOrEmpty()) {
                            val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)

                            prefs.edit()

                                .putString("user_auth_token", token)

                                .putString("auth_token", token)

                                .putString("user_info_json", toJsonString(data))

                                .apply()

                        }

                        val avatar = (data?.get("avatarUrl") ?: data?.get("avatar") ?: "").toString()

                        val targetResponse = mapOf(

                            "status" to "success",

                            "user" to mapOf(

                                "username" to (data?.get("userName") ?: account),

                                "nickname" to (data?.get("nickname") ?: account),

                                "avatar" to avatar,

                                "email" to (data?.get("email") ?: account),

                                "vip" to (data?.get("vip") ?: 0),

                                "userId" to (data?.get("userId") ?: "")

                            )

                        )

                        Pair(200, toJsonString(targetResponse))

                    } else {
                        val msg = responseMap["msg"]?.toString() ?: responseMap["message"]?.toString() ?: "Registration failed"

                        Pair(400, "{\"status\": \"error\", \"message\": \"$msg\"}")

                    }

                }

                path == "/logout" -> {
                    val prefs = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)

                    prefs.edit().remove("user_auth_token").remove("auth_token").remove("user_info_json").apply()

                    Pair(200, "{\"status\": \"success\"}")

                }

                path == "/modify" -> {
                    try {
                        val requestMap = parseJsonToMap(body)

                        val nickname = requestMap["nickname"]?.toString() ?: ""

                        val avatar = requestMap["avatar"]?.toString() ?: ""

                        val payload = mutableMapOf<String, Any>(

                            "nickname" to nickname

                        )

                        if (avatar.isNotEmpty()) {
                            payload["avatar"] = avatar

                        }

                        val payloadString = toJsonString(payload)

                        val rawResponse = makeOfficialRequest("POST", "/wefeed-mobile-bff/user-api/modify", emptyMap(), payloadString)

                        Pair(200, rawResponse)

                    } catch (e: Exception) {
                        Pair(500, "{\"code\": 500, \"message\": \"${e.message}\"}")

                    }

                }

                path == "/wefeed-mobile-bff/upload/sts-token" || path == "/wefeed-mobile-bff/upload/sts-token/v2" -> {
                    try {
                        val rawResponse = makeOfficialRequest("GET", path)

                        Pair(200, rawResponse)

                    } catch (e: Exception) {
                        Pair(500, "{\"code\": 500, \"message\": \"${e.message}\"}")

                    }

                }

                path == "/upload-avatar" -> {
                    try {
                        val requestMap = parseJsonToMap(body)

                        val base64Str = requestMap["image"]?.toString() ?: ""

                        if (base64Str.isNotEmpty()) {
                            val decodedBytes = android.util.Base64.decode(base64Str, android.util.Base64.NO_WRAP)

                            val file = java.io.File(context.filesDir, "moviebox_avatar.jpg")

                            file.outputStream().use { out ->

                                out.write(decodedBytes)

                            }

                            Pair(200, "{\"status\": \"success\", \"url\": \"file://${context.filesDir.absolutePath}/moviebox_avatar.jpg\"}")

                        } else {
                            Pair(400, "{\"status\": \"error\", \"message\": \"Image data is empty\"}")

                        }

                    } catch (e: Exception) {
                        Pair(500, "{\"status\": \"error\", \"message\": \"${e.message}\"}")

                    }

                }

                path == "/uploads/avatar.jpg" || path == "/uploads/moviebox_avatar.jpg" -> {
                    try {
                        val file = java.io.File(context.filesDir, "moviebox_avatar.jpg").let { if (it.exists()) it else java.io.File(context.filesDir, "avatar.jpg") }

                        if (file.exists()) {
                            val bytes = file.readBytes()

                            val bodyString = String(bytes, Charsets.ISO_8859_1)

                            Pair(200, bodyString)

                        } else {
                            Pair(404, "Not Found")

                        }

                    } catch (e: Exception) {
                        Pair(500, e.message ?: "Error")

                    }

                }

                path == "/wefeed-mobile-bff/subject-api/want-to-see" -> {
                    try {
                        val rawResponse = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/want-to-see", emptyMap(), body)

                        Pair(200, rawResponse)

                    } catch (e: Exception) {
                        Pair(500, "{\"code\": 500, \"message\": \"${e.message}\"}")

                    }

                }

                path == "/wefeed-mobile-bff/subject-api/see-list-v2" -> {
                    try {
                        val page = qParams["page"] ?: "1"

                        val pageSize = qParams["pageSize"] ?: "20"

                        val seeType = qParams["seeType"] ?: "1"

                        val params = mapOf(

                            "page" to page,

                            "pageSize" to pageSize,

                            "seeType" to seeType

                        )

                        val rawResponse = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/see-list-v2", params)

                        Pair(200, rawResponse)

                    } catch (e: Exception) {
                        Pair(500, "{\"code\": 500, \"message\": \"${e.message}\"}")

                    }

                }

                path == "/detail-rec" -> {
                    try {
                        val subjectId = qParams["subjectId"] ?: ""

                        val bodyJson = "{\"subjectId\":\"$subjectId\",\"page\":1,\"pageSize\":30}"

                        val rawResponse = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/detail-rec", emptyMap(), bodyJson)
                        val responseMap = parseJsonToMap(rawResponse)
                        val dataMap = responseMap["data"] as? Map<String, Any?>
                        if (dataMap != null) {
                            val rawList = (dataMap["list"] as? List<Map<String, Any?>>)
                                ?: (dataMap["items"] as? List<Map<String, Any?>>)
                                ?: emptyList()
                            val safeList = rawList.filterNot { isAdultOr18PlusItem(it) }
                            val mutableData = dataMap.toMutableMap()
                            if (dataMap.containsKey("list")) mutableData["list"] = safeList
                            if (dataMap.containsKey("items")) mutableData["items"] = safeList
                            val mutableResp = responseMap.toMutableMap()
                            mutableResp["data"] = mutableData
                            Pair(200, toJsonString(mutableResp))
                        } else {
                            Pair(200, rawResponse)
                        }

                    } catch (e: Exception) {
                        Pair(500, "{\"code\":-1,\"message\":\"${e.message}\"}")

                    }

                }

                path == "/trending" -> {
                    try {
                        val rawResponse = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/trending/v2", emptyMap(), "{}")

                        val responseMap = parseJsonToMap(rawResponse)

                        val dataMap = responseMap["data"] as? Map<String, Any?>

                        val list = (dataMap?.get("list") ?: dataMap?.get("items") ?: dataMap?.get("subjects")) as? List<Map<String, Any?>> 

                            ?: responseMap["data"] as? List<Map<String, Any?>> 

                            ?: emptyList()

                        val mapped = list.mapNotNull { mapItem(it) }

                        val responseBody = mapOf(

                            "code" to 0,

                            "data" to mapped

                        )

                        Pair(200, toJsonString(responseBody))

                    } catch (e: Exception) {
                        Log.e("LocalMovieBoxServer", "Trending error: ${e.message}")

                        val responseBody = mapOf(

                            "code" to 0,

                            "data" to emptyList<Map<String, Any?>>()

                        )

                        Pair(200, toJsonString(responseBody))

                    }

                }

                path == "/playlist-content" || path == "/wefeed-mobile-bff/playlist/content" -> {
                    try {
                        val queryMap = mutableMapOf(
                            "page" to (qParams["page"] ?: "1"),
                            "perPage" to (qParams["perPage"] ?: "50"),
                            "label" to (qParams["label"] ?: ""),
                            "category" to (qParams["category"] ?: ""),
                            "recType" to (qParams["recType"] ?: ""),
                            "topIds" to (qParams["topIds"] ?: ""),
                            "tabId" to (qParams["tabId"] ?: "0")
                        )
                        val rawResponse = makeOfficialRequest("GET", "/wefeed-mobile-bff/playlist/content", queryMap)
                        val responseMap = parseJsonToMap(rawResponse)
                        val dataMap = responseMap["data"] as? Map<String, Any?>
                        val rawList = (dataMap?.get("subjects") ?: dataMap?.get("list") ?: dataMap?.get("items")) as? List<Map<String, Any?>> ?: emptyList()
                        val mapped = rawList.mapNotNull { mapItem(it) }
                        val responseBody = mapOf(
                            "code" to 0,
                            "message" to "ok",
                            "data" to mapOf(
                                "title" to (dataMap?.get("title") ?: ""),
                                "list" to mapped,
                                "items" to mapped
                            )
                        )
                        Pair(200, toJsonString(responseBody))
                    } catch (e: Exception) {
                        Log.e("LocalMovieBoxServer", "PlaylistContent error: ${e.message}")
                        Pair(200, toJsonString(mapOf("code" to 0, "message" to "error", "data" to mapOf("list" to emptyList<Any>(), "items" to emptyList<Any>()))))
                    }
                }

                path == "/genre-top" || path == "/wefeed-mobile-bff/subject-api/genre-top" -> {
                    try {
                        val type = qParams["type"] ?: ""
                        val page = (qParams["page"] ?: "1").toIntOrNull() ?: 1
                        val perPage = (qParams["perPage"] ?: "50").toIntOrNull() ?: 50
                        val reqBody = toJsonString(mapOf("type" to type, "page" to page, "perPage" to perPage))
                        val rawResponse = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/genre-top", bodyString = reqBody)
                        val responseMap = parseJsonToMap(rawResponse)
                        val dataMap = responseMap["data"] as? Map<String, Any?>
                        val rawList = dataMap?.get("list") as? List<Map<String, Any?>> ?: emptyList()
                        val mapped = rawList.mapNotNull { entry ->
                            val info = entry["info"] as? Map<String, Any?> ?: entry
                            mapItem(info)
                        }
                        val responseBody = mapOf(
                            "code" to 0,
                            "message" to "ok",
                            "data" to mapOf(
                                "title" to (dataMap?.get("desc") ?: ""),
                                "list" to mapped,
                                "items" to mapped
                            )
                        )
                        Pair(200, toJsonString(responseBody))
                    } catch (e: Exception) {
                        Log.e("LocalMovieBoxServer", "GenreTop error: ${e.message}")
                        Pair(200, toJsonString(mapOf("code" to 0, "message" to "error", "data" to mapOf("list" to emptyList<Any>(), "items" to emptyList<Any>()))))
                    }
                }

                path == "/ranking-list" || path == "/wefeed-mobile-bff/tab/ranking-list" -> {
                    try {
                        val tabId = qParams["tabId"] ?: "2"
                        val categoryType = qParams["categoryType"] ?: qParams["category"] ?: "all"
                        val rankingListId = qParams["rankingListId"] ?: ""
                        val page = qParams["page"] ?: "1"
                        val perPage = qParams["perPage"] ?: qParams["pageSize"] ?: "100"

                        val queryMap = mutableMapOf(
                            "tabId" to tabId,
                            "categoryType" to categoryType,
                            "page" to page,
                            "perPage" to perPage
                        )
                        if (rankingListId.isNotEmpty()) {
                            queryMap["rankingListId"] = rankingListId
                        }

                        val rawResponse = makeOfficialRequest("GET", "/wefeed-mobile-bff/tab/ranking-list", queryMap)
                        val responseMap = parseJsonToMap(rawResponse)
                        val dataMap = responseMap["data"] as? Map<String, Any?>
                        val list = (dataMap?.get("subjects") ?: dataMap?.get("list") ?: dataMap?.get("items")) as? List<Map<String, Any?>> ?: emptyList()
                        val mapped = list.mapNotNull { mapItem(it) }
                        val rawCats = dataMap?.get("categoryList") as? List<Map<String, Any?>> ?: emptyList()
                        val categories = rawCats.mapNotNull { cat ->
                            val cName = cat["name"]?.toString()?.trim().orEmpty()
                            val cType = cat["type"]?.toString()?.trim().orEmpty()
                            if (cName.isNotEmpty() && cType.isNotEmpty()) mapOf("name" to cName, "type" to cType) else null
                        }

                        val responseBody = mapOf(
                            "code" to 0,
                            "message" to "ok",
                            "data" to mapOf(
                                "title" to (dataMap?.get("title") ?: "Rankings"),
                                "list" to mapped,
                                "items" to mapped,
                                "categories" to categories
                            )
                        )
                        Pair(200, toJsonString(responseBody))
                    } catch (e: Exception) {
                        Log.e("LocalMovieBoxServer", "RankingList error: ${e.message}")
                        val responseBody = mapOf(
                            "code" to 0,
                            "message" to "error",
                            "data" to mapOf(
                                "list" to emptyList<Map<String, Any?>>(),
                                "items" to emptyList<Map<String, Any?>>()
                            )
                        )
                        Pair(200, toJsonString(responseBody))
                    }
                }

                path == "/discovery" -> {
                    try {
                        val rawResponse = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/top-rec", emptyMap(), "{}")

                        val responseMap = parseJsonToMap(rawResponse)

                        val dataMap = responseMap["data"] as? Map<String, Any?>

                        val list = (dataMap?.get("list") ?: dataMap?.get("items") ?: dataMap?.get("subjects")) as? List<Map<String, Any?>> 

                            ?: responseMap["data"] as? List<Map<String, Any?>> 

                            ?: emptyList()

                        val mapped = list.mapNotNull { mapItem(it) }

                        val responseBody = mapOf(

                            "code" to 0,

                            "data" to mapped

                        )

                        Pair(200, toJsonString(responseBody))

                    } catch (e: Exception) {
                        Log.e("LocalMovieBoxServer", "Discovery error: ${e.message}")

                        val responseBody = mapOf(

                            "code" to 0,

                            "data" to emptyList<Map<String, Any?>>()

                        )

                        Pair(200, toJsonString(responseBody))

                    }

                }

                path == "/search" || path == "/wefeed-mobile-bff/subject-api/search" -> {
                    val q = qParams["keyword"] ?: qParams["q"] ?: ""
                    val page = qParams["page"]?.toIntOrNull() ?: 1
                    if (isAdultSearchQuery(q)) {
                        val emptyBody = mapOf(
                            "code" to 0,
                            "data" to mapOf("items" to emptyList<Map<String, Any?>>(), "list" to emptyList<Map<String, Any?>>())
                        )
                        return Pair(200, toJsonString(emptyBody))
                    }
                    try {
                        val allRawItems = mutableListOf<Map<String, Any?>>()
                        val startSubPage = (page - 1) * 4 + 1
                        val endSubPage = startSubPage + 3

                        val executor = java.util.concurrent.Executors.newFixedThreadPool(4)
                        val futures = (startSubPage..endSubPage).map { p ->
                            executor.submit(java.util.concurrent.Callable {
                                try {
                                    val payload = mapOf("keyword" to q, "page" to p, "pageSize" to 20)
                                    val raw = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/search", emptyMap(), toJsonString(payload))
                                    val respMap = parseJsonToMap(raw)
                                    val dMap = respMap["data"] as? Map<String, Any?>
                                    ((dMap?.get("items") ?: dMap?.get("list") ?: dMap?.get("subjects")) as? List<Map<String, Any?>>) ?: emptyList()
                                } catch (_: Exception) {
                                    emptyList<Map<String, Any?>>()
                                }
                            })
                        }
                        futures.forEach { fut ->
                            try {
                                allRawItems.addAll(fut.get())
                            } catch (_: Exception) {}
                        }
                        executor.shutdown()

                        val mapped = allRawItems
                            .filterNot { isAdultOr18PlusItem(it) }
                            .mapNotNull { mapItem(it) }
                        val distinctMapped = mapped.distinctBy { it["id"] ?: it["subjectId"] }
                        val responseBody = mapOf(
                            "code" to 0,
                            "data" to mapOf(
                                "items" to distinctMapped,
                                "list" to distinctMapped
                            )
                        )
                        Pair(200, toJsonString(responseBody))
                    } catch (e: Exception) {
                        Log.e("LocalMovieBoxServer", "Search error: ${e.message}")
                        val responseBody = mapOf(
                            "code" to 0,
                            "data" to mapOf("items" to emptyList<Map<String, Any?>>(), "list" to emptyList<Map<String, Any?>>())
                        )
                        Pair(200, toJsonString(responseBody))
                    }
                }

                path == "/wefeed-mobile-bff/subject-api/trending/v2" || path == "/search-suggestions" -> {
                    val q = qParams["q"] ?: ""

                    try {
                        if (q.isNotEmpty()) {
                            if (isAdultSearchQuery(q)) {
                                return Pair(200, toJsonString(mapOf("code" to 0, "data" to emptyList<String>())))
                            }
                            val payload = mapOf(

                                "keyword" to q,

                                "page" to 1,

                                "pageSize" to 20

                            )

                            val payloadString = toJsonString(payload)

                            val rawResponse = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/search", emptyMap(), payloadString)

                            val responseMap = parseJsonToMap(rawResponse)

                            val dataMap = responseMap["data"] as? Map<String, Any?>

                            val list = (dataMap?.get("list") ?: dataMap?.get("items") ?: dataMap?.get("subjects")) as? List<Map<String, Any?>> 

                                ?: responseMap["data"] as? List<Map<String, Any?>> 

                                ?: emptyList()

                            val suggestions = list
                                .filterNot { isAdultOr18PlusItem(it) }
                                .mapNotNull { i ->

                                i["title"]?.toString() ?: i["name"]?.toString() ?: i["keyword"]?.toString()

                            }

                            val responseBody = mapOf(

                                "code" to 0,

                                "data" to suggestions

                            )

                            Pair(200, toJsonString(responseBody))

                        } else {
                            val trendRaw = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/trending/v2", emptyMap(), "{}")

                            val trendMap = parseJsonToMap(trendRaw)

                            val trendDataMap = trendMap["data"] as? Map<String, Any?>

                            val trendList = (trendDataMap?.get("list") ?: trendDataMap?.get("items") ?: trendDataMap?.get("subjects")) as? List<Map<String, Any?>> 

                                ?: trendMap["data"] as? List<Map<String, Any?>> 

                                ?: emptyList()

                            var suggestions = trendList.mapNotNull { itMap ->

                                val subj = itMap["subject"] as? Map<String, Any?> ?: itMap

                                (subj["title"] ?: subj["name"] ?: itMap["title"] ?: itMap["name"])?.toString()

                            }.take(10)

                            if (suggestions.isEmpty()) {
                                val rawRank = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/search-rank/v2", mapOf("page" to "1", "pageSize" to "10"))

                                val rankMap = parseJsonToMap(rawRank)

                                val rankData = rankMap["data"] as? Map<String, Any?>

                                val hotArray = rankData?.get("hot") as? List<Map<String, Any?>> ?: emptyList()

                                val firstHotObj = hotArray.firstOrNull() ?: emptyMap()

                                val rankItems = (firstHotObj["items"] ?: firstHotObj["list"]) as? List<Map<String, Any?>> ?: emptyList()

                                suggestions = rankItems.mapNotNull { i ->

                                    (i["keyword"] ?: i["title"] ?: i["name"])?.toString()

                                }.take(10)

                            }

                            if (suggestions.isEmpty()) {
                                suggestions = listOf(
                                    "Deadpool & Wolverine",
                                    "Dune: Part Two",
                                    "Loki",
                                    "Stranger Things",
                                    "House of the Dragon",
                                    "Oppenheimer",
                                    "The Boys",
                                    "Avengers: Endgame",
                                    "Breaking Bad",
                                    "Spider-Man: Across the Spider-Verse"
                                )
                            }

                            val responseBody = mapOf(

                                "code" to 0,

                                "data" to suggestions

                            )

                            Pair(200, toJsonString(responseBody))

                        }

                    } catch (e: Exception) {
                        Log.w("LocalMovieBoxServer", "Search-suggestions fallback triggered: ${e.message}")

                        var fallbackSuggestions = listOf(
                            "Deadpool & Wolverine",
                            "Dune: Part Two",
                            "Loki",
                            "Stranger Things",
                            "House of the Dragon",
                            "Oppenheimer",
                            "The Boys",
                            "Avengers: Endgame",
                            "Breaking Bad",
                            "Spider-Man: Across the Spider-Verse"
                        )

                        try {
                            val trendRaw = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/trending/v2", emptyMap(), "{}")

                            val trendMap = parseJsonToMap(trendRaw)

                            val trendDataMap = trendMap["data"] as? Map<String, Any?>

                            val trendList = (trendDataMap?.get("list") ?: trendDataMap?.get("items") ?: trendDataMap?.get("subjects")) as? List<Map<String, Any?>> 

                                ?: trendMap["data"] as? List<Map<String, Any?>> 

                                ?: emptyList()

                            val trendTitles = trendList.mapNotNull { itMap ->

                                val subj = itMap["subject"] as? Map<String, Any?> ?: itMap

                                (subj["title"] ?: subj["name"] ?: itMap["title"] ?: itMap["name"])?.toString()

                            }.take(10)

                            if (trendTitles.isNotEmpty()) {
                                fallbackSuggestions = trendTitles

                            }

                        } catch (ex: Exception) {}

                        val responseBody = mapOf(

                            "code" to 0,

                            "data" to fallbackSuggestions

                        )

                        Pair(200, toJsonString(responseBody))

                    }

                }

                path.startsWith("/detail/") -> {
                    val subjectId = path.substringAfter("/detail/").substringBefore("?").substringBefore("/")

                    try {
                        val rawResponse = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/get", mapOf("subjectId" to subjectId))

                        val responseMap = parseJsonToMap(rawResponse)

                        var data = responseMap["data"] as? Map<String, Any?> ?: return Pair(404, "{\"code\": 1, \"msg\": \"Not found\"}")

                        // Resolve original series metadata if this is a dub entry

                        val dubsList = data["dubs"] as? List<Map<String, Any?>> ?: emptyList()

                        val originalDub = dubsList.find { it["original"] == true || it["original"]?.toString()?.toBoolean() == true }

                        val mainSubjectId = originalDub?.get("subjectId")?.toString()

                        if (!mainSubjectId.isNullOrEmpty() && mainSubjectId != subjectId) {
                            try {
                                val mainResponseRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/get", mapOf("subjectId" to mainSubjectId))

                                val mainResponseMap = parseJsonToMap(mainResponseRaw)

                                val mainData = mainResponseMap["data"] as? Map<String, Any?>

                                if (mainData != null) {
                                    val mutableData = data.toMutableMap()

                                    listOf("description", "duration", "year", "imdbRating", "genres", "staffList", "actorList", "totalSeasons", "totalEpisode").forEach { key ->

                                        val mainVal = mainData[key]

                                        val currVal = data[key]

                                        if (mainVal != null && (currVal == null || currVal.toString().isEmpty() || currVal.toString() == "0" || currVal.toString() == "0 min")) {
                                            mutableData[key] = mainVal

                                        }

                                    }

                                    data = mutableData

                                }

                            } catch (e: Exception) {
                                Log.w("LocalMovieBoxServer", "Failed to fetch main detail for dub: ${e.message}")

                            }

                        }

                        val mapped = mapItem(data) ?: data

                        val mutableMapped = mapped.toMutableMap()

                        // Cast mapping

                        val rawCast = data["staffList"] as? List<Map<String, Any?>> ?: data["actorList"] as? List<Map<String, Any?>> ?: emptyList()

                        val cast = rawCast.mapNotNull { castMember ->

                            val name = castMember["name"] ?: castMember["actorName"] ?: "Unknown"

                            val role = castMember["character"] ?: castMember["role"] ?: "Cast"

                            val rawAvatar = (castMember["avatarUrl"] ?: castMember["avatar"] ?: castMember["photo"] ?: castMember["poster"] ?: "").toString()
                            val avatar = com.example.util.ImageOptimizer.getOptimalUrl(rawAvatar, 180)

                            mapOf("name" to name, "role" to role, "avatar" to avatar)

                        }

                        mutableMapped["cast"] = cast

                        // Available Languages / Dubs (Consolidated into resourceDetectors)

                        val consolidatedDetectors = mutableListOf<Map<String, Any?>>()

                        val rawDubs = data["dubs"] as? List<Map<String, Any?>> ?: emptyList()

                        for (dub in rawDubs) {
                            val dubSubId = dub["subjectId"]?.toString() ?: continue

                            consolidatedDetectors.add(mapOf(

                                "resourceId" to "dub_$dubSubId",

                                "name" to (dub["lanName"] ?: "Custom Dub"),

                                "totalEpisode" to 0

                            ))

                        }

                        val detectors = data["resourceDetectors"] as? List<Map<String, Any?>> ?: emptyList()

                        for (d in detectors) {
                            val resId = d["resourceId"]?.toString() ?: continue

                            consolidatedDetectors.add(mapOf(

                                "resourceId" to "res_$resId",

                                "name" to (d["name"] ?: d["uploadBy"] ?: "Resource"),

                                "totalEpisode" to (d["totalEpisode"] ?: 0)

                            ))

                        }

                        mutableMapped["resourceDetectors"] = consolidatedDetectors

                        val responseBody = mapOf(

                            "code" to 0,

                            "data" to mutableMapped

                        )

                        Pair(200, toJsonString(responseBody))

                    } catch (e: Exception) {
                        Log.w("LocalMovieBoxServer", "Detail fallback triggered: ${e.message}")

                        val mockMovie = getMockTrending().find { it["subjectId"] == subjectId } ?: getMockTrending()[0]

                        val mutableMapped = mockMovie.toMutableMap()

                        mutableMapped["cast"] = listOf(

                            mapOf("name" to "Keanu Reeves", "role" to "Neo", "avatar" to "https://image.tmdb.org/t/p/w500/b9v69EMT2g7uY78MKg6Y67688v6.jpg"),

                            mapOf("name" to "Carrie-Anne Moss", "role" to "Trinity", "avatar" to "https://image.tmdb.org/t/p/w500/8gRE3687bcu6797hY0A1vGZ6P6V.jpg")

                        )

                        mutableMapped["languages"] = listOf(

                            mapOf("id" to "sub_en", "subjectId" to subjectId, "name" to "English Dub", "type" to "dub"),

                            mapOf("id" to "res_hd", "subjectId" to subjectId, "name" to "Google Resource (1080p)", "type" to "resource")

                        )

                        val responseBody = mapOf(

                            "code" to 0,

                            "data" to mutableMapped

                        )

                        Pair(200, toJsonString(responseBody))

                    }

                }

                path.startsWith("/episodes/") -> {
                    val seriesId = path.substringAfter("/episodes/").substringBefore("?").substringBefore("/")

                    try {
                        val rawResponse = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/season-info/v2", mapOf("subjectId" to seriesId))

                        val responseMap = parseJsonToMap(rawResponse)

                        val data = responseMap["data"] as? Map<String, Any?> ?: responseMap

                        val rawSeasons = data["seasons"] as? List<Map<String, Any?>> ?: data["seasonList"] as? List<Map<String, Any?>> ?: data["list"] as? List<Map<String, Any?>> ?: emptyList()

                        val mappedSeasons = mutableListOf<Map<String, Any?>>()

                        for (sRaw in rawSeasons) {
                            val num = sRaw["se"] ?: sRaw["seasonNumber"] ?: 1

                            val eps = mutableListOf<Map<String, Any?>>()

                            val pool = when {
                                sRaw["allEp"] != null -> sRaw["allEp"]

                                sRaw["epList"] != null -> sRaw["epList"]

                                sRaw["episodeList"] != null -> sRaw["episodeList"]

                                sRaw["episodes"] != null -> sRaw["episodes"]

                                sRaw["list"] != null -> sRaw["list"]

                                sRaw["items"] != null -> sRaw["items"]

                                else -> null

                            }

                            if (pool is String) {
                                pool.split(",").forEach { eNum ->

                                    if (eNum.isNotEmpty()) {
                                        eps.add(mapOf("episodeNumber" to eNum, "title" to "Episode $eNum", "id" to "${seriesId}_${num}_${eNum}"))

                                    }

                                }

                            } else if (pool is List<*>) {
                                for (item in pool) {
                                    if (item is Map<*, *>) {
                                        val en = item["ep"] ?: item["episodeNumber"] ?: item["episode_number"]

                                        if (en != null) {
                                            eps.add(mapOf("episodeNumber" to en.toString(), "title" to (item["title"] ?: "Episode $en"), "id" to "${seriesId}_${num}_${en}"))

                                        }

                                    } else if (item != null) {
                                        eps.add(mapOf("episodeNumber" to item.toString(), "title" to "Episode $item", "id" to "${seriesId}_${num}_${item}"))

                                    }

                                }

                            }

                            if (eps.isEmpty()) {
                                val maxEpVal = sRaw["maxEp"] ?: sRaw["max_ep"] ?: 0

                                val maxEp = maxEpVal.toString().toDoubleOrNull()?.toInt() ?: 0

                                if (maxEp > 0) {
                                    for (i in 1..maxEp) {
                                        eps.add(mapOf("episodeNumber" to i.toString(), "title" to "Episode $i", "id" to "${seriesId}_${num}_${i}"))

                                    }

                                }

                            }

                            if (eps.isNotEmpty()) {
                                val resEpCounts = mutableMapOf<String, Int>()
                                val resRaw = (sRaw["resolutions"] as? List<*>)?.mapNotNull { r ->
                                    if (r is Map<*, *>) {
                                        val resVal = (r["resolution"] as? Number)?.toInt() ?: r["resolution"]?.toString()?.toIntOrNull()
                                        val epVal = (r["epNum"] as? Number)?.toInt() ?: r["epNum"]?.toString()?.toIntOrNull() ?: 0
                                        if (resVal != null) {
                                            resEpCounts[resVal.toString()] = epVal
                                            resVal
                                        } else null
                                    } else if (r is Number) {
                                        r.toInt()
                                    } else {
                                        r?.toString()?.toIntOrNull()
                                    }
                                } ?: emptyList()
                                mappedSeasons.add(mapOf(
                                    "seasonNumber" to num,
                                    "episodes" to eps,
                                    "resolutions" to resRaw,
                                    "resolutionEpCounts" to resEpCounts
                                ))

                            }

                        }

                        if (mappedSeasons.isEmpty()) {
                            throw Exception("No seasons from official API")

                        }

                        val responseBody = mapOf(

                            "code" to 0,

                            "data" to mapOf("seasons" to mappedSeasons)

                        )

                        Pair(200, toJsonString(responseBody))

                    } catch (e: Exception) {
                        Log.w("LocalMovieBoxServer", "Episodes fallback triggered: ${e.message}")

                        val mappedSeasons = listOf(

                            mapOf(

                                "seasonNumber" to 1,

                                "episodes" to listOf(

                                    mapOf("episodeNumber" to "1", "title" to "Pilot", "id" to "${seriesId}_1_1"),

                                    mapOf("episodeNumber" to "2", "title" to "The Beginning", "id" to "${seriesId}_1_2"),

                                    mapOf("episodeNumber" to "3", "title" to "Into the Dark", "id" to "${seriesId}_1_3")

                                )

                            )

                        )

                        val responseBody = mapOf(

                            "code" to 0,

                            "data" to mapOf("seasons" to mappedSeasons)

                        )

                        Pair(200, toJsonString(responseBody))

                    }

                }

                path.startsWith("/stream/") -> {
                    val subjectId = path.substringAfter("/stream/").substringBefore("?").substringBefore("/")

                    val season = qParams["season"] ?: "1"

                    val episode = qParams["episode"] ?: "1"

                    val quality = qParams["quality"] ?: "720p"

                    val resourceId = qParams["resource_id"]

                    try {
                        var isMovie = false

                        var subResourceId = subjectId

                        var allDetectors: List<Map<String, Any?>> = emptyList()

                        var allDubs: List<Map<String, Any?>> = emptyList()

                        var mainSubjectId: String = subjectId

                        var movieTitle: String = ""

                        var detailData: Map<String, Any?>? = null

                        try {
                            val detailResponseRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/get", mapOf("subjectId" to subjectId))

                            val detailResponse = parseJsonToMap(detailResponseRaw)

                            detailData = detailResponse["data"] as? Map<String, Any?>

                            movieTitle = (detailData?.get("title") ?: detailData?.get("name") ?: detailData?.get("subjectName") ?: detailData?.get("title_en") ?: "").toString()

                            val type = detailData?.get("subjectType") ?: detailData?.get("type") ?: 1

                            val typeNum = type.toString().toDoubleOrNull()?.toInt() ?: 1

                            val hasTvIndicators = (detailData?.get("seNum") != null && (detailData?.get("seNum").toString().toIntOrNull() ?: 0) > 0) ||
                                detailData?.get("episodeCount") != null ||
                                detailData?.get("seasonCount") != null ||
                                (detailData?.get("seasons") as? List<*>)?.isNotEmpty() == true

                            isMovie = (typeNum == 1) && !hasTvIndicators

                            val detectors = detailData?.get("resourceDetectors") as? List<Map<String, Any?>> ?: emptyList()

                            allDetectors = detectors

                            allDubs = detailData?.get("dubs") as? List<Map<String, Any?>> ?: emptyList()

                            val origDub = allDubs.find { 
                                it["original"] == true || 

                                it["original"]?.toString()?.toBoolean() == true || 

                                (it["lanName"] ?: "").toString().contains("orig", ignoreCase = true) 

                            }

                            mainSubjectId = origDub?.get("subjectId")?.toString() ?: subjectId

                            if (detectors.isNotEmpty()) {
                                subResourceId = detectors[0]["resourceId"]?.toString() ?: subjectId

                            }

                        } catch (e: Exception) {}

                        var finalSubjectId = subjectId

                        var finalResourceId: String? = null

                        var seasonSpecificSubjectId: String? = null

                        if (!isMovie) {
                            val requestedSe = season.toIntOrNull() ?: 1
                            if (requestedSe > 1) {
                                val seasonsInDetail = (detailData?.get("seasons") as? List<*>)?.filterIsInstance<Map<String, Any?>>() ?: emptyList()
                                val targetSeasonObj = seasonsInDetail.find {
                                    val sNum = (it["se"] ?: it["season"] ?: it["seasonNumber"])?.toString()?.toIntOrNull()
                                    sNum == requestedSe
                                }
                                seasonSpecificSubjectId = targetSeasonObj?.get("subjectId")?.toString()?.takeIf { it.isNotEmpty() && it != "0" && it != subjectId }
                            }
                        }

                        if (resourceId != null) {
                            if (resourceId.startsWith("dub_")) {
                                finalSubjectId = resourceId.substringAfter("dub_")

                            } else if (resourceId.startsWith("res_")) {
                                finalResourceId = resourceId.substringAfter("res_")

                            } else {
                                finalResourceId = resourceId

                            }

                        } else if (!seasonSpecificSubjectId.isNullOrEmpty()) {
                            finalSubjectId = seasonSpecificSubjectId
                        }

                        var resolvedTitle: String? = (detailData?.get("title") ?: detailData?.get("name"))?.toString()
                        var resolvedDetailUrl: String? = detailData?.get("detailUrl")?.toString()?.takeIf { it.isNotBlank() }
                        if (finalSubjectId != subjectId) {
                            resolvedDetailUrl = null
                            try {
                                val dubDetailRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/get", mapOf("subjectId" to finalSubjectId))
                                val dubDetailResponse = parseJsonToMap(dubDetailRaw)
                                val dubDetailData = dubDetailResponse["data"] as? Map<String, Any?>
                                (dubDetailData?.get("title") ?: dubDetailData?.get("name"))?.toString()?.takeIf { it.isNotBlank() }?.let {
                                    resolvedTitle = it
                                }
                                dubDetailData?.get("detailUrl")?.toString()?.takeIf { it.isNotBlank() }?.let {
                                    resolvedDetailUrl = it
                                }
                                val dubDetectors = dubDetailData?.get("resourceDetectors") as? List<Map<String, Any?>> ?: emptyList()
                                if (dubDetectors.isNotEmpty()) {
                                    allDetectors = dubDetectors
                                    subResourceId = dubDetectors[0]["resourceId"]?.toString() ?: finalSubjectId
                                }
                            } catch (_: Exception) {}
                        }

                        val resSe = if (isMovie) null else season

                        val resEp = if (isMovie) null else episode

                        val params = mutableMapOf<String, String>(

                            "subjectId" to finalSubjectId,

                            "host" to "api6.aoneroom.com",

                            "isVip" to "true"

                        )

                        if (resSe != null) params["se"] = resSe

                        if (resEp != null) params["ep"] = resEp

                        if (finalResourceId != null) params["resourceId"] = finalResourceId

                        val playV2 = MovieBoxPlayV2Client.resolve(
                            client = webOkHttpClient,
                            subjectId = finalSubjectId,
                            season = if (isMovie) 0 else (resSe?.toIntOrNull() ?: 1),
                            episode = if (isMovie) 0 else (resEp?.toIntOrNull() ?: 1),
                            detailUrl = resolvedDetailUrl,
                            title = resolvedTitle
                        )
                        val webPlay = if (playV2 != null && playV2.streams.isNotEmpty()) {
                            null
                        } else {
                            tryResolveWebPlayback(
                                subjectId = finalSubjectId,
                                season = if (isMovie) 0 else (resSe?.toIntOrNull() ?: 1),
                                episode = if (isMovie) 0 else (resEp?.toIntOrNull() ?: 1),
                                detailUrl = resolvedDetailUrl
                            )
                        }

                        var data: Map<String, Any?> = emptyMap()

                        var streams: MutableList<Map<String, Any?>> = mutableListOf()

                        var globalCookie: Any = ""

                        var webCaptions: List<MovieBoxWebCaption> = emptyList()

                        if (playV2 != null && playV2.streams.isNotEmpty()) {
                            webCaptions = playV2.captions
                            val directMp4s = playV2.streams.filter { it.format == "MP4" }
                            val chosenPlayV2 = if (directMp4s.isNotEmpty()) directMp4s else playV2.streams
                            streams = chosenPlayV2.map { ws ->
                                mapOf<String, Any?>(
                                    "quality" to ws.quality,
                                    "url" to ws.url,
                                    "resolutions" to (if (ws.resolution > 0) ws.resolution.toString() else ""),
                                    "resolution" to ws.resolution,
                                    "size" to ws.size,
                                    "duration" to ws.duration,
                                    "format" to ws.format,
                                    "signCookie" to ws.headerCookie,
                                    "id" to ws.id,
                                    "streamId" to ws.id
                                )
                            }.toMutableList()
                            Log.i("LocalMovieBoxServer", "Play V2 resolved for $finalSubjectId: ${streams.size} full-length stream(s)")
                        } else if (webPlay != null && webPlay.streams.isNotEmpty()) {
                            webCaptions = webPlay.captions
                            streams = webPlay.streams.map { ws ->
                                mapOf<String, Any?>(
                                    "quality" to ws.quality,
                                    "url" to ws.url,
                                    "resolutions" to (if (ws.resolution > 0) ws.resolution.toString() else ""),
                                    "resolution" to ws.resolution,
                                    "size" to ws.size,
                                    "signCookie" to MovieBoxWebContract.MEDIA_COOKIE,
                                    "id" to ws.id,
                                    "streamId" to ws.id
                                )
                            }.toMutableList()
                            Log.i("LocalMovieBoxServer", "Web playback resolved for $finalSubjectId: ${streams.size} stream(s), restricted=${webPlay.restricted}")
                        } else {

                        val rawResponse = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/play-info/v2", params)

                        val responseMap = parseJsonToMap(rawResponse)

                        data = responseMap["data"] as? Map<String, Any?> ?: emptyMap<String, Any?>()

                        streams = (data["streamList"] as? List<Map<String, Any?>> ?: data["streams"] as? List<Map<String, Any?>> ?: emptyList()).toMutableList()

                        globalCookie = responseMap["signCookie"] ?: data["signCookie"] ?: ""

                        val targetSeInt = resSe?.toIntOrNull()
                        val targetEpInt = resEp?.toIntOrNull()

                        // 2. Append VIP-spoofed mirror resources from /subject-api/resource/v2 only when play-info/v2 has no real stream
                        val hasRealPrimaryStream = streams.any { st ->
                            val u = st["url"]?.toString() ?: ""
                            u.isNotEmpty() && !isMovieBoxTrapUrl(u)
                        }
                        if (!hasRealPrimaryStream) {
                            val r2Mirrors = fetchResourceV2Mirrors(
                                subjectId = finalSubjectId,
                                season = targetSeInt ?: 0,
                                episode = targetEpInt ?: 0,
                                isMovie = isMovie
                            )
                            if (r2Mirrors.isNotEmpty()) {
                                streams.addAll(r2Mirrors)
                                Log.i("LocalMovieBoxServer", "Appended ${r2Mirrors.size} mirror resources from /resource/v2 (isVip=true)")
                            }
                        }

                        // 3. Recover trap/dummy clips via signCookie urlprefix= or /subject-api/resource-position/v2
                        if (streams.isNotEmpty()) {
                            val recovered = mutableListOf<Map<String, Any?>>()
                            for (st in streams) {
                                val stUrl = st["url"]?.toString() ?: ""
                                if (isMovieBoxTrapUrl(stUrl)) {
                                    val recStream = recoverTrapStreamPositionV2(
                                        subjectId = finalSubjectId,
                                        stream = st,
                                        isMovie = isMovie,
                                        targetSe = targetSeInt,
                                        targetEp = targetEpInt
                                    )
                                    if (recStream != null) {
                                        recovered.add(recStream)
                                    }
                                } else if (stUrl.isNotEmpty()) {
                                    recovered.add(st)
                                }
                            }
                            streams = recovered
                        }

                        // 3b. TV BFF Fallback (/wefeed-tv-bff/subject/play-info/v2 across tv.aoneroom.com / api6 / api4sg / api.inmoviebox.com)
                        val hasRealAfterMobile = streams.any { st ->
                            val u = st["url"]?.toString() ?: ""
                            u.isNotEmpty() && !isMovieBoxTrapUrl(u)
                        }
                        val maxMobileDuration = streams.filter {
                            val u = it["url"]?.toString() ?: ""
                            u.isNotEmpty() && !isMovieBoxTrapUrl(u)
                        }.maxOfOrNull {
                            it["duration"]?.toString()?.toDoubleOrNull()?.toInt() ?: 0
                        } ?: 0
                        val isLikelyPreviewOnly = !hasRealAfterMobile || (maxMobileDuration in 1..960) || streams.any {
                            val u = (it["url"]?.toString() ?: "").lowercase()
                            u.contains("/preview/") || u.contains("/low/")
                        }
                        if (isLikelyPreviewOnly) {
                            try {
                                val tvParams = mutableMapOf(
                                    "subjectId" to finalSubjectId,
                                    "se" to (targetSeInt?.toString() ?: "0"),
                                    "ep" to (targetEpInt?.toString() ?: "0"),
                                    "vipLevel" to "1",
                                    "isVip" to "true"
                                )
                                val tvRaw = makeOfficialRequest("GET", "/wefeed-tv-bff/subject/play-info/v2", tvParams)
                                val tvMap = parseJsonToMap(tvRaw)
                                val tvData = tvMap["data"] as? Map<String, Any?> ?: emptyMap()
                                val tvStreams = (tvData["streams"] as? List<Map<String, Any?>>)
                                    ?: (tvData["streamList"] as? List<Map<String, Any?>>)
                                    ?: emptyList()
                                val tvResources = (tvData["resources"] as? List<Map<String, Any?>>) ?: emptyList()
                                val tvCandidates = (tvStreams + tvResources).mapNotNull { item ->
                                    val u = item["url"]?.toString() ?: ""
                                    if (u.isNotEmpty() && !isMovieBoxTrapUrl(u)) {
                                        val resLabel = (item["resolutions"] ?: item["resolution"] ?: item["quality"] ?: "Auto").toString()
                                        val m = item.toMutableMap()
                                        m["resolution"] = resLabel
                                        m["resolutions"] = resLabel
                                        m["quality"] = resLabel
                                        m
                                    } else null
                                }
                                if (tvCandidates.isNotEmpty()) {
                                    val tvMaxDur = tvCandidates.maxOfOrNull {
                                        it["duration"]?.toString()?.toDoubleOrNull()?.toInt() ?: 0
                                    } ?: 0
                                    if (hasRealAfterMobile && maxMobileDuration in 1..960 && tvMaxDur > maxMobileDuration + 120) {
                                        // Replace mobile 5-15 min VIP preview with full-length TV stream
                                        streams.clear()
                                        streams.addAll(tvCandidates)
                                        Log.i("LocalMovieBoxServer", "Replaced ${maxMobileDuration}s mobile preview with ${tvMaxDur}s full stream via /wefeed-tv-bff/subject/play-info/v2")
                                    } else if (!hasRealAfterMobile) {
                                        streams.addAll(tvCandidates)
                                        Log.i("LocalMovieBoxServer", "Recovered ${tvCandidates.size} streams via /wefeed-tv-bff/subject/play-info/v2")
                                    }
                                }
                            } catch (e: Exception) {
                                Log.w("LocalMovieBoxServer", "TV BFF fallback failed: ${e.message}")
                            }
                        }

                        // UGC BYPASS + CLOUD SNIFFER FALLBACK (when play-info/v2 + resource/v2 + resource-position/v2 yield no real URLs)

                        val allDummy = streams.none { st ->
                            val u = st["url"]?.toString() ?: ""
                            u.isNotEmpty() && !isMovieBoxTrapUrl(u)
                        }

                        if (allDummy) {
                            try {
                                val targetEpNum = resEp?.toIntOrNull() ?: 1
                                val targetSeNum = resSe?.toIntOrNull() ?: 1

                                val ugcStreams = mutableListOf<Map<String, Any?>>()
                                var foundTargetInCollection = false

                                // Candidate subject IDs: First try seasonSpecificSubjectId (if any), then finalSubjectId, then mainSubjectId
                                val candidateSubjectIds = mutableListOf<String>()
                                if (!seasonSpecificSubjectId.isNullOrEmpty() && !candidateSubjectIds.contains(seasonSpecificSubjectId)) {
                                    candidateSubjectIds.add(seasonSpecificSubjectId)
                                }
                                if (!candidateSubjectIds.contains(finalSubjectId)) {
                                    candidateSubjectIds.add(finalSubjectId)
                                }
                                if (mainSubjectId != finalSubjectId && !candidateSubjectIds.contains(mainSubjectId)) {
                                    candidateSubjectIds.add(mainSubjectId)
                                }

                                for (candSubId in candidateSubjectIds) {
                                    if (foundTargetInCollection) break

                                    val isSpecificSeasonSubject = (!seasonSpecificSubjectId.isNullOrEmpty() && candSubId == seasonSpecificSubjectId)

                                    // 1. Calculate cumulative episode offset using season-info/v2 for multi-season shows
                                    var cumulativeOffset = 0
                                    if (!isMovie && targetSeNum > 1 && !isSpecificSeasonSubject) {
                                        try {
                                            val sinfoRaw = makeOfficialRequest(
                                                "GET",
                                                "/wefeed-mobile-bff/subject-api/season-info/v2",
                                                mapOf("subjectId" to subjectId)
                                            )
                                            val sinfoMap = parseJsonToMap(sinfoRaw)
                                            val sinfoData = sinfoMap["data"] as? Map<String, Any?> ?: sinfoMap
                                            val sinfoSeasons = (sinfoData["seasons"] ?: sinfoData["seasonList"] ?: sinfoData["list"]) as? List<Map<String, Any?>> ?: emptyList()
                                            for (s in sinfoSeasons) {
                                                val sNum = (s["se"] ?: s["seasonNumber"] ?: s["season"])?.toString()?.toIntOrNull() ?: 0
                                                val maxEp = (s["maxEp"] ?: s["max_ep"] ?: s["allEp"])?.toString()?.toIntOrNull() ?: 0
                                                if (sNum in 1 until targetSeNum) {
                                                    cumulativeOffset += maxEp
                                                }
                                            }
                                        } catch (e: Exception) {
                                            Log.w("LocalMovieBoxServer", "Failed to compute cumulative offset: ${e.message}")
                                        }
                                    }
                                    val targetIndex = if (cumulativeOffset > 0) cumulativeOffset + targetEpNum else targetEpNum

                                    val ugcFirstRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/ugc/video/first-by-subject", mapOf("subjectId" to candSubId))
                                    val ugcFirstMap = parseJsonToMap(ugcFirstRaw)
                                    val ugcFirstData = ugcFirstMap["data"] as? Map<String, Any?>
                                    val ugcVidId = ugcFirstData?.get("ugcVideoId")?.toString()
                                    val belongToCollection = ugcFirstData?.get("belongToCollection") as? Map<String, Any?>
                                    val collectionId = belongToCollection?.get("collectionId")?.toString()
                                    val totalVideos = (belongToCollection?.get("videoNum") ?: 0).toString().toIntOrNull() ?: 0
                                    val totalPages = maxOf(1, ((totalVideos - 1) / 50) + 1)

                                    if (!collectionId.isNullOrEmpty()) {
                                        val primaryPage = maxOf(1, minOf(totalPages, ((targetIndex - 1) / 50) + 1))
                                        val pagesToTry = mutableListOf(primaryPage)
                                        for (p in listOf(primaryPage - 1, primaryPage + 1, primaryPage - 2, primaryPage + 2, primaryPage - 3, primaryPage + 3, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10)) {
                                            if (p in 1..totalPages && !pagesToTry.contains(p)) {
                                                pagesToTry.add(p)
                                            }
                                        }

                                        var targetItem: Map<String, Any?>? = null

                                        for (p in pagesToTry) {
                                            val ugcDlRaw = makeOfficialRequest(
                                                "GET",
                                                "/wefeed-mobile-bff/ugc/collection/download-list",
                                                mapOf("collectionId" to collectionId, "page" to p.toString(), "perPage" to "50")
                                            )
                                            val ugcDlMap = parseJsonToMap(ugcDlRaw)
                                            val ugcDlData = ugcDlMap["data"] as? Map<String, Any?>
                                            val ugcItems = ugcDlData?.get("items") as? List<Map<String, Any?>> ?: emptyList()
                                            if (ugcItems.isEmpty() && p > primaryPage) {
                                                break
                                            }

                                            for (item in ugcItems) {
                                                val epTitle = (item["epTitle"] ?: "").toString()
                                                val title = (item["title"] ?: "").toString()
                                                val itemSe = (item["se"] ?: item["season"] ?: item["seasonNumber"])?.toString()?.toIntOrNull()
                                                val itemEp = (item["episode"] ?: item["ep"] ?: item["episodeNumber"])?.toString()?.toIntOrNull()
                                                val itemOrder = (item["order"] ?: item["seq"])?.toString()?.toIntOrNull()

                                                var isMatch = false

                                                val seEpRegex = Regex("""(?i)(?:s|season)\s*0*(\d+)\s*(?:ep|episode|e|#|x|\.)\s*0*(\d+)""")
                                                val xPattern = Regex("""(?i)\b0*(\d+)x0*(\d+)\b""")

                                                // 1. Check epTitle first (most specific), then check title after stripping multi-season range tags like S1-S2, S01-S09
                                                val m1 = seEpRegex.find(epTitle) ?: xPattern.find(epTitle) ?: run {
                                                    val cleanTitle = Regex("""(?i)\bs\d+\s*-\s*s\d+\b""").replace(title, "")
                                                    seEpRegex.find(cleanTitle) ?: xPattern.find(cleanTitle)
                                                }

                                                if (m1 != null) {
                                                    val s = m1.groupValues[1].toIntOrNull()
                                                    val e = m1.groupValues[2].toIntOrNull()
                                                    if (s != null && e != null) {
                                                        if (s == targetSeNum && e == targetEpNum) {
                                                            isMatch = true
                                                        } else {
                                                            // Explicitly belongs to another season or episode -> SKIP
                                                            continue
                                                        }
                                                    }
                                                }

                                                if (!isMatch && itemSe != null) {
                                                    if (itemSe == targetSeNum) {
                                                        if (itemEp != null && itemEp == targetEpNum) {
                                                            isMatch = true
                                                        }
                                                    } else {
                                                        // Explicitly marked with another season -> SKIP
                                                        continue
                                                    }
                                                }

                                                if (!isMatch && cumulativeOffset > 0) {
                                                    if (itemOrder != null && itemOrder == targetIndex) {
                                                        isMatch = true
                                                    } else if (itemEp != null && itemEp == targetIndex) {
                                                        isMatch = true
                                                    } else {
                                                        val epRegex = Regex("""(?i)(?:ep|episode|e|#|\b)0*${targetIndex}(?:[^\d]|$)""")
                                                        if (epRegex.containsMatchIn(epTitle) || epRegex.containsMatchIn(title)) {
                                                            isMatch = true
                                                        }
                                                    }
                                                }

                                                if (!isMatch && isSpecificSeasonSubject) {
                                                    if (itemEp != null && itemEp == targetEpNum) {
                                                        isMatch = true
                                                    } else if (itemOrder != null && itemOrder == targetEpNum) {
                                                        isMatch = true
                                                    }
                                                }

                                                if (!isMatch) {
                                                    if (targetSeNum == 1) {
                                                        val otherSeasonRegex = Regex("""(?i)(?:s|season)\s*0*([2-9]|\d{2,})""")
                                                        val mentionsOtherSeason = otherSeasonRegex.containsMatchIn(title) || otherSeasonRegex.containsMatchIn(epTitle)
                                                        if (!mentionsOtherSeason) {
                                                            if (itemEp != null && itemEp == targetEpNum) {
                                                                isMatch = true
                                                            } else if (itemOrder != null && itemOrder == targetEpNum) {
                                                                isMatch = true
                                                            } else {
                                                                val epOnlyRegex = Regex("""(?i)(?:ep|episode|e|#|\b)0*${targetEpNum}(?:[^\d]|$)""")
                                                                if (epOnlyRegex.containsMatchIn(epTitle) || epOnlyRegex.containsMatchIn(title)) {
                                                                    isMatch = true
                                                                }
                                                            }
                                                        }
                                                    } else {
                                                        val cleanTitle = Regex("""(?i)\bs\d+\s*-\s*s\d+\b""").replace(title, "")
                                                        val seasonStrictRegex = Regex("""(?i)(?:s|season)\s*0*${targetSeNum}(?:[^\d]|$)""")
                                                        val epStrictRegex = Regex("""(?i)(?:ep|episode|e|#|\b)0*${targetEpNum}(?:[^\d]|$)""")
                                                        if ((seasonStrictRegex.containsMatchIn(cleanTitle) || seasonStrictRegex.containsMatchIn(epTitle)) &&
                                                            (epStrictRegex.containsMatchIn(cleanTitle) || epStrictRegex.containsMatchIn(epTitle))) {
                                                            isMatch = true
                                                        }
                                                    }
                                                }

                                                if (isMatch) {
                                                    targetItem = item
                                                    Log.i("LocalMovieBoxServer", "UGC MATCH FOUND: S${targetSeNum}E${targetEpNum} -> title='${item["title"]}', epTitle='${item["epTitle"]}', order=$itemOrder, ep=$itemEp")
                                                    break
                                                }
                                            }

                                            if (targetItem == null && targetSeNum == 1 && targetEpNum == 1 && p == 1 && ugcItems.isNotEmpty()) {
                                                targetItem = ugcItems[0]
                                            }

                                            if (targetItem != null) {
                                                break
                                            }
                                        }

                                        if (targetItem != null) {
                                            foundTargetInCollection = true
                                            val resources = targetItem["resources"] as? List<Map<String, Any?>> ?: emptyList()
                                            for (res in resources) {
                                                val rUrl = res["url"]?.toString() ?: ""
                                                if (rUrl.isNotEmpty() && !rUrl.contains("macdn.aoneroom.com") && !rUrl.contains("b164fbfb43")) {
                                                    val mutableRes = res.toMutableMap()
                                                    val uLower = rUrl.lowercase()
                                                    val rawResVal = res["resolutions"] ?: res["resolution"] ?: res["quality"] ?: res["definition"]
                                                    val parsedResNum = rawResVal?.toString()?.filter { it.isDigit() }?.toIntOrNull()
                                                    if (parsedResNum != null && parsedResNum > 0) {
                                                        mutableRes["resolution"] = parsedResNum
                                                        mutableRes["quality"] = "${parsedResNum}p"
                                                    } else {
                                                        if (uLower.contains("1080") || uLower.contains("nyaa")) {
                                                            mutableRes["resolution"] = 1080
                                                            mutableRes["quality"] = "1080p"
                                                        } else if (uLower.contains("720")) {
                                                            mutableRes["resolution"] = 720
                                                            mutableRes["quality"] = "720p"
                                                        } else if (uLower.contains("480")) {
                                                            mutableRes["resolution"] = 480
                                                            mutableRes["quality"] = "480p"
                                                        } else {
                                                            mutableRes["resolution"] = 720
                                                            mutableRes["quality"] = "720p"
                                                        }
                                                    }
                                                    ugcStreams.add(mutableRes)
                                                }
                                            }
                                        }
                                    }

                                    // Single video fallback: ONLY for Movies or Ep 1 if collection didn't yield anything
                                    if (!foundTargetInCollection && !ugcVidId.isNullOrEmpty() && (isMovie || (targetSeNum == 1 && targetEpNum == 1) || isSpecificSeasonSubject)) {
                                        val ugcDlRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/ugc/video/download", mapOf("ugcVideoId" to ugcVidId))
                                        val ugcDlMap = parseJsonToMap(ugcDlRaw)
                                        val ugcDlData = ugcDlMap["data"] as? Map<String, Any?>
                                        val ugcItems = ugcDlData?.get("items") as? List<Map<String, Any?>> ?: emptyList()
                                        for (item in ugcItems) {
                                            val resources = item["resources"] as? List<Map<String, Any?>> ?: emptyList()
                                            for (res in resources) {
                                                val rUrl = res["url"]?.toString() ?: ""
                                                if (rUrl.isNotEmpty() && !rUrl.contains("macdn.aoneroom.com") && !rUrl.contains("b164fbfb43")) {
                                                    val mutableRes = res.toMutableMap()
                                                    val uLower = rUrl.lowercase()
                                                    val rawResVal = res["resolutions"] ?: res["resolution"] ?: res["quality"] ?: res["definition"]
                                                    val parsedResNum = rawResVal?.toString()?.filter { it.isDigit() }?.toIntOrNull()
                                                    if (parsedResNum != null && parsedResNum > 0) {
                                                        mutableRes["resolution"] = parsedResNum
                                                        mutableRes["quality"] = "${parsedResNum}p"
                                                    } else {
                                                        if (uLower.contains("1080") || uLower.contains("nyaa")) {
                                                            mutableRes["resolution"] = 1080
                                                            mutableRes["quality"] = "1080p"
                                                        } else if (uLower.contains("720")) {
                                                            mutableRes["resolution"] = 720
                                                            mutableRes["quality"] = "720p"
                                                        } else if (uLower.contains("480")) {
                                                            mutableRes["resolution"] = 480
                                                            mutableRes["quality"] = "480p"
                                                        } else {
                                                            mutableRes["resolution"] = 720
                                                            mutableRes["quality"] = "720p"
                                                        }
                                                    }
                                                    ugcStreams.add(mutableRes)
                                                }
                                            }
                                        }
                                    }

                                    // Engine 2: Cloud Sniffer Engine (/sniff/config) via /subject-api/resource
                                    try {
                                        val effectiveEp = if (cumulativeOffset > 0) targetIndex else targetEpNum
                                        val page = maxOf(0, (effectiveEp - 1) / 20)
                                        val pagesToSniff = mutableListOf(page)
                                        for (p in listOf(page - 1, page + 1, page + 2)) {
                                            if (p >= 0 && !pagesToSniff.contains(p)) {
                                                pagesToSniff.add(p)
                                            }
                                        }

                                        for (p in pagesToSniff) {
                                            val resRaw = makeOfficialRequest(
                                                "GET",
                                                "/wefeed-mobile-bff/subject-api/resource",
                                                mapOf("subjectId" to candSubId, "page" to p.toString(), "perPage" to "20", "pagerMode" to "0")
                                            )
                                            val resMap = parseJsonToMap(resRaw)
                                            val resData = resMap["data"] as? Map<String, Any?>
                                            val resItems = (resData?.get("list") ?: resData?.get("items")) as? List<Map<String, Any?>> ?: emptyList()
                                            if (resItems.isEmpty() && p > page) break

                                            for (it in resItems) {
                                                val itEp = (it["ep"] ?: it["episode"])?.toString()?.toIntOrNull()
                                                val itSe = (it["se"] ?: it["season"])?.toString()?.toIntOrNull()
                                                val itOrder = (it["order"] ?: it["seq"])?.toString()?.toIntOrNull()

                                                var snifferMatch = false
                                                if (itSe != null && itSe == targetSeNum && itEp == targetEpNum) {
                                                    snifferMatch = true
                                                } else if (itSe != null && itSe != targetSeNum) {
                                                    continue
                                                } else if (cumulativeOffset > 0 && (itEp == effectiveEp || itOrder == effectiveEp)) {
                                                    snifferMatch = true
                                                } else if (isSpecificSeasonSubject && (itEp == targetEpNum || itOrder == targetEpNum)) {
                                                    snifferMatch = true
                                                } else if (targetSeNum == 1 && (itSe == null || itSe == 1) && itEp == targetEpNum) {
                                                    snifferMatch = true
                                                }

                                                if (snifferMatch) {
                                                    val sourceUrl = (it["sourceUrl"] ?: it["resourceLink"])?.toString() ?: ""
                                                    if (sourceUrl.isNotEmpty() && !sourceUrl.contains("macdn.aoneroom.com") && !sourceUrl.contains("b164fbfb43")) {
                                                        val sniffRaw = makeOfficialRequest(
                                                            "GET",
                                                            "/wefeed-mobile-bff/sniff/config",
                                                            mapOf("linkUrl" to sourceUrl, "subjectId" to candSubId)
                                                        )
                                                        val sniffMap = parseJsonToMap(sniffRaw)
                                                        val sniffData = sniffMap["data"] as? Map<String, Any?>
                                                        val dlUrl = sniffData?.get("downloadUrl")?.toString() ?: ""
                                                        if (dlUrl.isNotEmpty() && !dlUrl.contains("macdn.aoneroom.com") && !dlUrl.contains("b164fbfb43") && !ugcStreams.any { it["url"] == dlUrl }) {
                                                            val snRes = (it["resolution"] ?: it["resolutions"] ?: 720).toString().filter { c -> c.isDigit() }.toIntOrNull() ?: 720
                                                            val snCodec = it["codecName"]?.toString() ?: "hevc"
                                                            val snSize = it["size"]?.toString() ?: "${snRes}p HD"
                                                            ugcStreams.add(mutableMapOf(
                                                                "url" to dlUrl,
                                                                "resolution" to snRes,
                                                                "quality" to "${snRes}p",
                                                                "codecName" to snCodec,
                                                                "size" to snSize,
                                                                "id" to (it["resourceId"]?.toString() ?: System.currentTimeMillis().toString()),
                                                                "format" to "MP4"
                                                            ))
                                                            Log.i("LocalMovieBoxServer", "SNIFFER SUCCESS: Recovered stream for S${targetSeNum}E${targetEpNum} (${snRes}p): $dlUrl")
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    } catch (e: Exception) {
                                        Log.w("LocalMovieBoxServer", "Sniffer episode resolution failed: ${e.message}")
                                    }

                                    // Engine 3: Movie detector sniffer
                                    if (isMovie) {
                                        for (d in allDetectors) {
                                            val resList = d["resolutionList"] as? List<Map<String, Any?>> ?: emptyList()
                                            for (rItem in resList) {
                                                val rLink = (rItem["resourceLink"] ?: rItem["url"] ?: rItem["sourceUrl"])?.toString() ?: ""
                                                if (rLink.isNotEmpty() && !rLink.contains("macdn.aoneroom.com") && !rLink.contains("b164fbfb43") && !ugcStreams.any { it["url"] == rLink }) {
                                                    val rNum = (rItem["resolution"] ?: rItem["quality"] ?: 1080).toString().filter { it.isDigit() }.toIntOrNull() ?: 1080
                                                    val mutableR = rItem.toMutableMap()
                                                    mutableR["url"] = rLink
                                                    mutableR["resolution"] = rNum
                                                    mutableR["quality"] = "${rNum}p"
                                                    mutableR["format"] = "MP4"
                                                    ugcStreams.add(mutableR)
                                                }
                                            }
                                            val directDl = d["downloadUrl"]?.toString() ?: ""
                                            val rLink = (d["resourceLink"] ?: d["sourceUrl"])?.toString() ?: ""
                                            if (directDl.isNotEmpty() && !directDl.contains("macdn.aoneroom.com") && !directDl.contains("b164fbfb43") && !ugcStreams.any { it["url"] == directDl }) {
                                                val mutableD = d.toMutableMap()
                                                mutableD["url"] = directDl
                                                val dRes = (d["resolutions"] ?: d["resolution"] ?: 1080).toString().filter { c -> c.isDigit() }.toIntOrNull() ?: 1080
                                                mutableD["resolution"] = dRes
                                                mutableD["quality"] = "${dRes}p"
                                                ugcStreams.add(mutableD)
                                            } else if (rLink.isNotEmpty() && !rLink.contains("macdn.aoneroom.com") && !rLink.contains("b164fbfb43")) {
                                                try {
                                                    val sniffRaw = makeOfficialRequest(
                                                        "GET",
                                                        "/wefeed-mobile-bff/sniff/config",
                                                        mapOf("linkUrl" to rLink, "subjectId" to candSubId)
                                                    )
                                                    val sniffMap = parseJsonToMap(sniffRaw)
                                                    val sniffData = sniffMap["data"] as? Map<String, Any?>
                                                    val dlUrl = sniffData?.get("downloadUrl")?.toString() ?: ""
                                                    if (dlUrl.isNotEmpty() && !dlUrl.contains("macdn.aoneroom.com") && !dlUrl.contains("b164fbfb43") && !ugcStreams.any { it["url"] == dlUrl }) {
                                                        val mutableD = d.toMutableMap()
                                                        mutableD["url"] = dlUrl
                                                        val dRes = (d["resolutions"] ?: d["resolution"] ?: 1080).toString().filter { c -> c.isDigit() }.toIntOrNull() ?: 1080
                                                        mutableD["resolution"] = dRes
                                                        mutableD["quality"] = "${dRes}p"
                                                        ugcStreams.add(mutableD)
                                                        Log.i("LocalMovieBoxServer", "SNIFFER MOVIE SUCCESS: $dlUrl")
                                                    }
                                                } catch (_: Exception) {}
                                            }
                                        }
                                    }

                                    // Break if the requested candidate already resolved valid streams
                                    if (ugcStreams.isNotEmpty()) {
                                        break
                                    }
                                }

                                if (ugcStreams.isNotEmpty()) {
                                    streams = ugcStreams
                                    Log.i("LocalMovieBoxServer", "UGC BYPASS SUCCESS: Recovered ${ugcStreams.size} REAL streams for episode $targetEpNum!")
                                }

                            } catch (e: Exception) {
                                Log.w("LocalMovieBoxServer", "UGC bypass failed: ${e.message}")
                            }
                        }

                        }

                        val prioritizedStreams = streams.map { it }

                        var workingUrl = ""

                        var workingCookie = globalCookie.toString()

                        if (prioritizedStreams.isNotEmpty()) {
                            val sortedDescending = prioritizedStreams.sortedWith { s1, s2 ->

                                val u1 = (s1["url"] ?: "").toString().lowercase()

                                val u2 = (s2["url"] ?: "").toString().lowercase()

                                fun getScore(u: String): Int {
                                    val isH265 = u.contains("h265") || u.contains("x265") || u.contains("hev1")

                                    if (u.contains(".m3u8")) return if (isH265) 3 else 10

                                    if (u.contains(".mpd")) return if (isH265) 2 else 9

                                    if (u.contains(".mp4")) return if (isH265) 1 else 8

                                    return if (isH265) 0 else 5

                                }

                                getScore(u2).compareTo(getScore(u1))

                            }

                            val bestStream = prioritizedStreams.maxWithOrNull { s1, s2 ->
                                val d1 = s1["duration"]?.toString()?.toDoubleOrNull()?.toInt() ?: 0
                                val d2 = s2["duration"]?.toString()?.toDoubleOrNull()?.toInt() ?: 0
                                val full1 = if (d1 > 960 || d1 == 0) 1 else 0
                                val full2 = if (d2 > 960 || d2 == 0) 1 else 0
                                if (full1 != full2) {
                                    full1.compareTo(full2)
                                } else {
                                    val r1 = (s1["resolutions"] ?: s1["resolution"] ?: s1["quality"] ?: "").toString().filter { it.isDigit() }.toIntOrNull() ?: 0
                                    val r2 = (s2["resolutions"] ?: s2["resolution"] ?: s2["quality"] ?: "").toString().filter { it.isDigit() }.toIntOrNull() ?: 0
                                    if (r1 != r2) {
                                        r1.compareTo(r2)
                                    } else {
                                        val size1 = (s1["size"] ?: "").toString().filter { it.isDigit() }.toLongOrNull() ?: 0L
                                        val size2 = (s2["size"] ?: "").toString().filter { it.isDigit() }.toLongOrNull() ?: 0L
                                        size1.compareTo(size2)
                                    }
                                }
                            } ?: sortedDescending[0]

                            var url = bestStream["url"]?.toString() ?: ""

                            val bestCookie = bestStream["signCookie"]?.toString() ?: ""

                            var isDummy = url.contains("macdn.aoneroom.com") || url.contains("please_update") || url.contains("update_app")

                            // Anti-Piracy Dummy Video Bypass

                            if (isDummy && bestCookie.contains("urlprefix=")) {
                                try {
                                    val prefixStart = bestCookie.indexOf("urlprefix=") + "urlprefix=".length

                                    var prefixEnd = bestCookie.indexOf(":", prefixStart)

                                    if (prefixEnd == -1) prefixEnd = bestCookie.indexOf(";", prefixStart)

                                    if (prefixEnd == -1) prefixEnd = bestCookie.length

                                    var base64Str = bestCookie.substring(prefixStart, prefixEnd)

                                    val padding = (4 - base64Str.length % 4) % 4

                                    base64Str += "=".repeat(padding)

                                    val decodedPathBytes = android.util.Base64.decode(base64Str, android.util.Base64.DEFAULT)

                                    val decodedPath = String(decodedPathBytes, StandardCharsets.UTF_8)

                                    url = if (decodedPath.endsWith("/")) "${decodedPath}index.m3u8" else "${decodedPath}/index.m3u8"

                                    isDummy = false // Bypass successful, no longer a dummy!

                                    Log.i("LocalMovieBoxServer", "Dummy video bypassed. Real URL: $url")

                                } catch (e: Exception) {
                                    Log.w("LocalMovieBoxServer", "Failed to bypass dummy video: ${e.message}")

                                }

                            }

                            if (isDummy) {
                                Log.w("LocalMovieBoxServer", "Skipping un-bypassed dummy video trap: $url")

                                workingUrl = ""

                            } else {
                                workingUrl = url

                            }

                            if (bestCookie.isNotEmpty()) {
                                workingCookie = bestCookie

                            }

                        }

                        if (workingUrl.isEmpty() && prioritizedStreams.isNotEmpty()) {
                            // Try to find any fallback stream that isn't a dummy

                            for (st in prioritizedStreams) {
                                val fallbackUrl = st["url"]?.toString() ?: ""

                                val fallbackIsDummy = fallbackUrl.contains("macdn.aoneroom.com") || fallbackUrl.contains("please_update") || fallbackUrl.contains("update_app")

                                if (!fallbackIsDummy && fallbackUrl.isNotEmpty()) {
                                    workingUrl = fallbackUrl

                                    workingCookie = st["signCookie"]?.toString() ?: ""

                                    break

                                }

                            }

                        }

                        val subtitlesMapped = mutableListOf<Map<String, Any?>>()
                        val seenSubtitleUrls = mutableSetOf<String>()
                        fun addSubIfUnique(lan: String, lanName: String, rawUrl: String) {
                            val cleanUrl = rawUrl.trim()
                            if (cleanUrl.isEmpty()) return
                            val normKey = cleanUrl.lowercase()
                            if (seenSubtitleUrls.add(normKey)) {
                                subtitlesMapped.add(mapOf(
                                    "lan" to lan,
                                    "lanName" to lanName,
                                    "url" to cleanUrl
                                ))
                            }
                        }

                        // 0. Web-contract captions (when web playback resolved the stream).
                        for (cap in webCaptions) {
                            addSubIfUnique(cap.lan, cap.lanName.ifEmpty { cap.lan }, cap.url)
                        }

                        // 1. Primary: Fetch episode-accurate stream captions via get-stream-captions using streamId from play-info/v2
                        val streamIdsToTry = mutableListOf<String>()
                        val rawStreamsForSubs = (data["streamList"] as? List<Map<String, Any?>> ?: data["streams"] as? List<Map<String, Any?>> ?: emptyList())
                        for (st in rawStreamsForSubs) {
                            val sId = (st["id"] ?: st["streamId"])?.toString()
                            if (!sId.isNullOrEmpty() && !streamIdsToTry.contains(sId)) {
                                streamIdsToTry.add(sId)
                            }
                        }

                        val candidateSubIdsForSubs = mutableListOf(finalSubjectId)
                        if (mainSubjectId != finalSubjectId && !candidateSubIdsForSubs.contains(mainSubjectId)) {
                            candidateSubIdsForSubs.add(mainSubjectId)
                        }

                        for (candSubId in candidateSubIdsForSubs) {
                            for (sId in streamIdsToTry) {
                                try {
                                    val streamCapRaw = makeOfficialRequest(
                                        "GET",
                                        "/wefeed-mobile-bff/subject-api/get-stream-captions",
                                        mapOf("subjectId" to candSubId, "streamId" to sId)
                                    )
                                    val streamCapMap = parseJsonToMap(streamCapRaw)
                                    val streamCapData = streamCapMap["data"] as? Map<String, Any?> ?: emptyMap()
                                    val extList = (streamCapData["extCaptions"] ?: streamCapData["list"] ?: emptyList<Any?>()) as? List<Map<String, Any?>> ?: emptyList()
                                    for (sub in extList) {
                                        val lan = sub["lan"]?.toString() ?: ""
                                        val lanName = sub["lanName"]?.toString() ?: ""
                                        val subUrl = sub["url"]?.toString() ?: ""
                                        addSubIfUnique(lan, lanName, subUrl)
                                    }
                                } catch (e: Exception) {
                                    Log.w("LocalMovieBoxServer", "Failed to fetch stream captions for streamId $sId: ${e.message}")
                                }
                            }
                        }

                        // Helper to fetch and extract captions for a given subjectId + resourceId
                        fun fetchCaptions(targetSubId: String, targetResId: String, extraLan: String? = null) {
                            if (targetSubId.isBlank() || targetResId.isBlank() || targetResId == "0" ||
                                targetResId.startsWith("-") || !targetResId.all { it.isDigit() }
                            ) {
                                return
                            }
                            try {
                                val subParams = mutableMapOf(
                                    "subjectId" to targetSubId,
                                    "resourceId" to targetResId
                                )
                                if (!isMovie) {
                                    subParams["se"] = season
                                    subParams["ep"] = episode
                                }
                                if (!extraLan.isNullOrEmpty()) {
                                    subParams["lan"] = extraLan
                                }
                                val subResponseRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/get-ext-captions", subParams)
                                val subResponseMap = parseJsonToMap(subResponseRaw)
                                val subData = subResponseMap["data"] as? Map<String, Any?> ?: emptyMap()
                                val extList = (subData["extCaptions"] ?: subData["list"] ?: emptyList<Any?>()) as? List<Map<String, Any?>> ?: emptyList()
                                for (sub in extList) {
                                    val lan = sub["lan"]?.toString() ?: ""
                                    val lanName = sub["lanName"]?.toString() ?: ""
                                    val subUrl = sub["url"]?.toString() ?: ""
                                    addSubIfUnique(lan, lanName, subUrl)
                                }
                            } catch (e: Exception) {
                                Log.w("LocalMovieBoxServer", "Failed to fetch external subtitles for ($targetSubId, $targetResId): ${e.message}")
                            }
                        }

                        // 2. Secondary: Fetch multi-language external subtitles from detectors (get-ext-captions)
                        val targetResources = mutableListOf<Pair<String, String>>() // Pair(subjectId, resourceId)
                        var mainDetectors = allDetectors
                        var combinedDubs = allDubs
                        if (mainSubjectId != subjectId) {
                            try {
                                val mainDetailRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/get", mapOf("subjectId" to mainSubjectId))
                                val mainDetailMap = parseJsonToMap(mainDetailRaw)
                                val mainDetailData = mainDetailMap["data"] as? Map<String, Any?>
                                val dList = mainDetailData?.get("resourceDetectors") as? List<Map<String, Any?>> ?: emptyList()
                                if (dList.isNotEmpty()) {
                                    mainDetectors = dList
                                }
                                val mDubs = mainDetailData?.get("dubs") as? List<Map<String, Any?>> ?: emptyList()
                                if (mDubs.isNotEmpty()) {
                                    combinedDubs = (allDubs + mDubs).distinctBy { it["subjectId"]?.toString() ?: it.toString() }
                                }
                            } catch (_: Exception) {}
                        }
                        for (d in mainDetectors) {
                            val rId = d["resourceId"]?.toString()
                            if (!rId.isNullOrEmpty()) {
                                targetResources.add(Pair(mainSubjectId, rId))
                            }
                        }
                        if (mainSubjectId != subjectId) {
                            for (d in allDetectors) {
                                val rId = d["resourceId"]?.toString()
                                if (!rId.isNullOrEmpty()) {
                                    targetResources.add(Pair(subjectId, rId))
                                }
                            }
                        }
                        // Scan ALL audio language dubs and all detectors so switching audio language never loses any subtitle
                        for (dub in combinedDubs) {
                            val dubSubId = dub["subjectId"]?.toString()
                            if (!dubSubId.isNullOrEmpty()) {
                                try {
                                    val dubDetailRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/get", mapOf("subjectId" to dubSubId))
                                    val dubDetailMap = parseJsonToMap(dubDetailRaw)
                                    val dubDetailData = dubDetailMap["data"] as? Map<String, Any?>
                                    val dubDList = dubDetailData?.get("resourceDetectors") as? List<Map<String, Any?>> ?: emptyList()
                                    for (d in dubDList) {
                                        val rId = d["resourceId"]?.toString()
                                        if (!rId.isNullOrEmpty() && !rId.startsWith("-") && rId != "0") {
                                            targetResources.add(Pair(dubSubId, rId))
                                        }
                                    }
                                } catch (_: Exception) {}
                            }
                        }
                        if (!finalResourceId.isNullOrEmpty()) {
                            targetResources.add(Pair(finalSubjectId, finalResourceId))
                        }
                        targetResources.add(Pair(finalSubjectId, subResourceId))
                        targetResources.add(Pair(subjectId, subResourceId))

                        val uniqueTargets = targetResources.distinct()
                        for (target in uniqueTargets) {
                            fetchCaptions(target.first, target.second)
                        }

                        // 2b. Scan play-info/v2 & get-stream-captions of all other language dubs (e.g., Original Audio when watching Hindi dub)
                        val otherDubSubjectIds = (listOf(mainSubjectId, subjectId) + combinedDubs.mapNotNull { it["subjectId"]?.toString() })
                            .filter { it.isNotEmpty() && it != finalSubjectId }
                            .distinct()
                        for (dubSubId in otherDubSubjectIds) {
                            try {
                                val dubPlayParams = mutableMapOf("subjectId" to dubSubId, "isVip" to "true")
                                if (!isMovie) {
                                    dubPlayParams["se"] = season
                                    dubPlayParams["ep"] = episode
                                }
                                val dubPlayRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/play-info/v2", dubPlayParams)
                                val dubPlayMap = parseJsonToMap(dubPlayRaw)
                                val dubPlayData = dubPlayMap["data"] as? Map<String, Any?> ?: emptyMap()
                                val dubInlineSubs = dubPlayData["subTitleList"] as? List<Map<String, Any?>> ?: emptyList()
                                for (sub in dubInlineSubs) {
                                    addSubIfUnique(
                                        sub["lan"]?.toString() ?: "",
                                        sub["lanName"]?.toString() ?: "",
                                        sub["url"]?.toString() ?: ""
                                    )
                                }
                                val dubRawStreams = (dubPlayData["streamList"] as? List<Map<String, Any?>>
                                    ?: dubPlayData["streams"] as? List<Map<String, Any?>>
                                    ?: emptyList())
                                val dubStreamIds = dubRawStreams.mapNotNull { (it["id"] ?: it["streamId"])?.toString()?.takeIf { id -> id.isNotEmpty() } }.distinct()
                                for (sId in dubStreamIds) {
                                    try {
                                        val streamCapRaw = makeOfficialRequest(
                                            "GET",
                                            "/wefeed-mobile-bff/subject-api/get-stream-captions",
                                            mapOf("subjectId" to dubSubId, "streamId" to sId)
                                        )
                                        val streamCapMap = parseJsonToMap(streamCapRaw)
                                        val streamCapData = streamCapMap["data"] as? Map<String, Any?> ?: emptyMap()
                                        val extList = (streamCapData["extCaptions"] ?: streamCapData["list"] ?: emptyList<Any?>()) as? List<Map<String, Any?>> ?: emptyList()
                                        for (sub in extList) {
                                            addSubIfUnique(
                                                sub["lan"]?.toString() ?: "",
                                                sub["lanName"]?.toString() ?: "",
                                                sub["url"]?.toString() ?: ""
                                            )
                                        }
                                        if (extList.isNotEmpty()) break
                                    } catch (_: Exception) {}
                                }
                            } catch (_: Exception) {}
                        }

                        // 3. Tertiary: Fetch stream-internal subtitles and merge
                        val subtitleList = data["subTitleList"] as? List<Map<String, Any?>> ?: emptyList()
                        for (sub in subtitleList) {
                            val lan = sub["lan"]?.toString() ?: ""
                            val lanName = sub["lanName"]?.toString() ?: ""
                            val subUrl = sub["url"]?.toString() ?: ""
                            addSubIfUnique(lan, lanName, subUrl)
                        }

                        // 4. Quaternary: OpenSubtitles v1 Fallback (Reverse-engineered from MovieBox com.transsion.subtitle.helper.d)
                        if (subtitlesMapped.isEmpty() && movieTitle.isNotBlank()) {
                            try {
                                val openSub = com.example.util.OpenSubtitlesHelper.fetchSubtitle(
                                    client = okHttpClient,
                                    title = movieTitle,
                                    isMovie = isMovie,
                                    season = resSe?.toIntOrNull(),
                                    episode = resEp?.toIntOrNull(),
                                    language = "en"
                                )
                                if (openSub != null) {
                                    subtitlesMapped.add(mapOf(
                                        "lan" to openSub.language,
                                        "lanName" to openSub.languageName,
                                        "url" to openSub.url
                                    ))
                                }
                            } catch (e: Exception) {
                                Log.w("LocalMovieBoxServer", "OpenSubtitles fallback exception: ${e.message}")
                            }
                        }

                        // Sort subtitles so English and Original appear first in the UI

                        val sortedSubtitles = subtitlesMapped.sortedWith { a, b ->

                            val aLan = (a["lanName"] ?: a["lan"] ?: "").toString().lowercase()

                            val bLan = (b["lanName"] ?: b["lan"] ?: "").toString().lowercase()

                            val aScore = if (aLan.contains("eng")) 2 else if (aLan.contains("orig")) 1 else 0

                            val bScore = if (bLan.contains("eng")) 2 else if (bLan.contains("orig")) 1 else 0

                            bScore.compareTo(aScore)

                        }

                        // Gather all qualities from all available streams
                        val discoveredResolutions = linkedSetOf<Int>()
                        val distinctStreams = mutableListOf<Map<String, Any?>>()
                        val seenStreamUrls = mutableSetOf<String>()

                        // Official displayResolutions from /subject-api/play-info/v2 (Section 3.A)
                        val displayResolutionsStr = (data["displayResolutions"] ?: "").toString()
                        if (displayResolutionsStr.isNotEmpty()) {
                            displayResolutionsStr.split(",").forEach { r ->
                                val num = r.filter { it.isDigit() }.toIntOrNull()
                                if (num != null && num > 0) discoveredResolutions.add(num)
                            }
                        }

                        for (st in prioritizedStreams) {
                            var sUrl = st["url"]?.toString() ?: ""
                            val sCookie = st["signCookie"]?.toString() ?: workingCookie
                            var isDummy = sUrl.contains("macdn.aoneroom.com") || sUrl.contains("please_update") || sUrl.contains("update_app") || sUrl.contains("b164fbfb43")
                            if (isDummy && (sCookie.contains("urlprefix=") || sCookie.contains("CloudFront-Policy="))) {
                                val decoded = decodeUrlPrefixFromCookie(sCookie)
                                if (!decoded.isNullOrEmpty()) {
                                    sUrl = decoded
                                    isDummy = false
                                }
                            }

                            val resStr = st["resolutions"]?.toString() ?: ""
                            if (resStr.isNotEmpty()) {
                                resStr.split(",").forEach { r ->
                                    val num = r.filter { it.isDigit() }.toIntOrNull()
                                    if (num != null && num > 0) discoveredResolutions.add(num)
                                }
                            }

                            val singleRes = (st["resolution"] ?: st["quality"] ?: st["definition"] ?: "").toString()
                            var num = if (singleRes.contains(",")) null else singleRes.filter { it.isDigit() }.toIntOrNull()
                            if (num == null && sUrl.isNotEmpty()) {
                                val urlResMatch = Regex("""/(?:low/|high/|hd/)?(\d{3,4})p/""", RegexOption.IGNORE_CASE).find(sUrl)
                                num = urlResMatch?.groupValues?.get(1)?.toIntOrNull()
                            }
                            if (num != null && num > 0) discoveredResolutions.add(num)

                            if (sUrl.isNotEmpty() && !isDummy && !seenStreamUrls.contains(sUrl)) {
                                seenStreamUrls.add(sUrl)
                                val qLabel = if (num != null && num > 0) "${num}p" else singleRes.ifEmpty { "Auto" }
                                distinctStreams.add(mapOf(
                                    "quality" to qLabel,
                                    "url" to sUrl,
                                    "size" to (st["size"]?.toString() ?: if (num != null) "${num}p HD" else "Dynamic"),
                                    "cookie" to sCookie
                                ))
                            }
                        }

                        // Inspect master playlist if HLS or DASH
                        val mpdHeights = linkedSetOf<Int>()
                        if (workingUrl.contains(".m3u8")) {
                            try {
                                val m3u8Req = Request.Builder().url(workingUrl)
                                if (workingCookie.isNotEmpty()) m3u8Req.header("Cookie", workingCookie)
                                m3u8Req.header("User-Agent", "MovieBox/4.0.02 (Android 14; Pixel 6)")
                                val m3u8Resp = okHttpClient.newCall(m3u8Req.build()).execute()
                                if (m3u8Resp.isSuccessful) {
                                    val m3u8Body = m3u8Resp.body?.string() ?: ""
                                    val resMatches = Regex("""RESOLUTION=\d+x(\d+)""").findAll(m3u8Body)
                                    for (m in resMatches) {
                                        val h = m.groupValues[1].toIntOrNull()
                                        if (h != null && h > 0) discoveredResolutions.add(h)
                                    }
                                }
                            } catch (_: Exception) {}
                        } else if (workingUrl.contains(".mpd")) {
                            try {
                                val mpdReq = Request.Builder().url(workingUrl)
                                if (workingCookie.isNotEmpty()) mpdReq.header("Cookie", workingCookie)
                                mpdReq.header("User-Agent", "MovieBoxPro/16.2.1 (Android 14; com.community.mbox.in)")
                                val mpdResp = okHttpClient.newCall(mpdReq.build()).execute()
                                if (mpdResp.isSuccessful) {
                                    val mpdBody = mpdResp.body?.string() ?: ""
                                    val hMatches = Regex("""height="(\d+)"""").findAll(mpdBody)
                                    for (m in hMatches) {
                                        val h = m.groupValues[1].toIntOrNull()
                                        if (h != null && h > 0) {
                                            mpdHeights.add(h)
                                            discoveredResolutions.add(h)
                                        }
                                    }
                                }
                            } catch (_: Exception) {}
                        }

                        val isAdaptiveUrl = workingUrl.contains(".m3u8", ignoreCase = true) || workingUrl.contains(".mpd", ignoreCase = true)
                        val distinctResNums = distinctStreams.mapNotNull {
                            (it["quality"] as? String)?.filter { c -> c.isDigit() }?.toIntOrNull()
                        }.distinct()

                        val effectiveResolutions = when {
                            distinctResNums.size > 1 -> distinctResNums
                            mpdHeights.isNotEmpty() -> mpdHeights.toList()
                            !isAdaptiveUrl && distinctResNums.size == 1 -> distinctResNums
                            discoveredResolutions.isNotEmpty() -> discoveredResolutions.toList()
                            else -> listOf(1080, 720, 480)
                        }

                        val sortedResolutionsList = effectiveResolutions.distinct().sortedDescending()
                        val resolutionsStr = sortedResolutionsList.joinToString(",")

                        val finalStreamList = mutableListOf<Map<String, Any?>>()
                        if (workingUrl.isNotEmpty()) {
                            // First item is always Auto
                            finalStreamList.add(mapOf(
                                "quality" to "Auto",
                                "url" to workingUrl,
                                "size" to "Auto",
                                "cookie" to workingCookie
                            ))

                            // Add all real qualities (1080p, 720p, 480p, 360p...)
                            for (res in sortedResolutionsList) {
                                val matchingDistinct = distinctStreams.filter {
                                    val qDigits = (it["quality"] as? String)?.filter { c -> c.isDigit() }?.toIntOrNull()
                                    qDigits == res
                                }.maxByOrNull {
                                    (it["size"]?.toString() ?: "").filter { c -> c.isDigit() }.toLongOrNull() ?: 0L
                                }
                                if (matchingDistinct == null && !isAdaptiveUrl && distinctStreams.isNotEmpty()) {
                                    continue
                                }
                                val streamUrl = matchingDistinct?.get("url")?.toString() ?: workingUrl
                                val streamCookie = matchingDistinct?.get("cookie")?.toString() ?: workingCookie
                                finalStreamList.add(mapOf(
                                    "quality" to "${res}p",
                                    "url" to streamUrl,
                                    "size" to (matchingDistinct?.get("size")?.toString() ?: "${res}p HD"),
                                    "cookie" to streamCookie
                                ))
                            }
                        }

                        val responseBody = mapOf(
                            "code" to 0,
                            "url" to workingUrl,
                            "quality" to quality,
                            "cookie" to workingCookie,
                            "resolutions" to resolutionsStr,
                            "streamList" to finalStreamList,
                            "subtitles" to sortedSubtitles
                        )

                        Pair(200, toJsonString(responseBody))

                    } catch (e: Exception) {
                        Log.w("LocalMovieBoxServer", "Stream fallback triggered: ${e.message}")

                        val responseBody = mapOf(

                            "code" to 0,

                            "url" to "",

                            "quality" to quality,

                            "cookie" to "",

                            "subtitles" to listOf(

                                mapOf("lan" to "en", "lanName" to "English", "url" to "https://raw.githubusercontent.com/andreyvit/subtitle-tools/master/test.srt")

                            )

                        )

                        Pair(200, toJsonString(responseBody))

                    }

                }

                else -> {
                    // Category list handlers

                    var categoryId: Int? = null

                    var page = "1"

                    if (path == "/home/v2/get-list") {
                        try {
                            val requestMap = parseJsonToMap(body)

                            categoryId = requestMap["categoryId"]?.toString()?.toDoubleOrNull()?.toInt()

                            page = requestMap["page"]?.toString()?.toDoubleOrNull()?.toInt()?.toString() ?: "1"

                        } catch (e: Exception) {
                            Log.e("LocalMovieBoxServer", "Error parsing get-list body", e)

                        }

                    } else {
                        categoryId = when {
                            path == "/movies" -> 2

                            path == "/series" -> 5

                            path == "/anime" -> 8

                            path == "/asian" -> 18

                            path == "/western" -> 19

                            path == "/short-tv" -> 13

                            path == "/kids" -> 23

                            path == "/education" -> 3

                            path == "/music" -> 4

                            path == "/nollywood" -> 28

                            path == "/game" -> 11

                            path.startsWith("/category/") -> path.removePrefix("/category/").toIntOrNull()

                            else -> null

                        }

                        if (qParams.containsKey("page")) {
                            page = qParams["page"] ?: "1"

                        }

                    }

                    if (categoryId != null) {
                        try {
                            val tabRegion = when (categoryId) {
                                14 -> "PH"
                                15 -> "PK"
                                20 -> "IN"
                                21, 26, 34 -> "DZ"
                                22 -> "BD"
                                28 -> "NG"
                                29 -> "ID"
                                else -> ""
                            }
                            var rawResponse = makeOfficialRequest(
                                "GET",
                                "/wefeed-mobile-bff/tab-operating",
                                mapOf("tabId" to categoryId.toString(), "page" to page, "pageSize" to "50"),
                                targetRegion = tabRegion
                            )

                            var responseMap = parseJsonToMap(rawResponse)
                            var dataMap = responseMap["data"] as? Map<String, Any?>
                            var list = (dataMap?.get("list") ?: dataMap?.get("items") ?: dataMap?.get("subjects")) as? List<Map<String, Any?>> 
                                ?: responseMap["data"] as? List<Map<String, Any?>> 
                                ?: emptyList()

                            var formatted = formatTabSections(list)

                            // If specific category is empty, try fallback regions (e.g., US, DZ) for regional catalog availability
                            if (formatted.isEmpty() && (categoryId == 8 || categoryId == 18)) {
                                val altRegions = listOf("US", "DZ", "PH")
                                for (altReg in altRegions) {
                                    try {
                                        val altRaw = makeOfficialRequest(
                                            "GET",
                                            "/wefeed-mobile-bff/tab-operating",
                                            mapOf("tabId" to categoryId.toString(), "page" to page, "pageSize" to "50"),
                                            targetRegion = altReg
                                        )
                                        val altMap = parseJsonToMap(altRaw)
                                        val altData = altMap["data"] as? Map<String, Any?>
                                        val altList = (altData?.get("list") ?: altData?.get("items") ?: altData?.get("subjects")) as? List<Map<String, Any?>>
                                            ?: altMap["data"] as? List<Map<String, Any?>>
                                            ?: emptyList()
                                        val altFormatted = formatTabSections(altList)
                                        if (altFormatted.isNotEmpty()) {
                                            formatted = altFormatted
                                            break
                                        }
                                    } catch (_: Exception) {}
                                }
                            }

                            // If Anime (8) or Asian (18) is still empty, fetch from ranking list or search
                            if (formatted.isEmpty() && categoryId == 8) {
                                Log.w("LocalMovieBoxServer", "Empty Anime feed, attempting ranking-list & keyword fallback")
                                try {
                                    // Try ranking list for Anime
                                    val rankRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/tab/ranking-list", mapOf("tabId" to "8", "page" to page, "perPage" to "50"))
                                    val rankMap = parseJsonToMap(rankRaw)
                                    val rData = rankMap["data"] as? Map<String, Any?>
                                    val rList = (rData?.get("subjects") ?: rData?.get("list") ?: rData?.get("items")) as? List<Map<String, Any?>> ?: emptyList()
                                    val mappedRank = rList.mapNotNull { mapItem(it) }
                                    if (mappedRank.isNotEmpty()) {
                                        formatted = listOf(mapOf(
                                            "title" to "Anime",
                                            "type" to "SUBJECTS_SERIES",
                                            "items" to mappedRank
                                        ))
                                    }
                                } catch (_: Exception) {}

                                if (formatted.isEmpty()) {
                                    try {
                                        val pNum: Int = page.toIntOrNull() ?: 1
                                        val searchPayload: Map<String, Any> = mapOf("keyword" to "Anime", "page" to pNum, "pageSize" to 30)
                                        val sRaw = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/search", emptyMap(), toJsonString(searchPayload))
                                        val sMap = parseJsonToMap(sRaw)
                                        val sdMap = sMap["data"] as? Map<String, Any?>
                                        val sList = (sdMap?.get("items") ?: sdMap?.get("list") ?: sdMap?.get("subjects")) as? List<Map<String, Any?>> ?: emptyList()
                                        val mappedSearch = sList.mapNotNull { mapItem(it) }
                                        if (mappedSearch.isNotEmpty()) {
                                            formatted = listOf(mapOf(
                                                "title" to "Popular Anime",
                                                "type" to "SUBJECTS_SERIES",
                                                "items" to mappedSearch
                                            ))
                                        }
                                    } catch (_: Exception) {}
                                }
                            }

                            if (formatted.isEmpty() && categoryId == 18) {
                                Log.w("LocalMovieBoxServer", "Empty Asian feed, attempting ranking-list & keyword fallback")
                                try {
                                    val rankRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/tab/ranking-list", mapOf("tabId" to "18", "page" to page, "perPage" to "50"))
                                    val rankMap = parseJsonToMap(rankRaw)
                                    val rData = rankMap["data"] as? Map<String, Any?>
                                    val rList = (rData?.get("subjects") ?: rData?.get("list") ?: rData?.get("items")) as? List<Map<String, Any?>> ?: emptyList()
                                    val mappedRank = rList.mapNotNull { mapItem(it) }
                                    if (mappedRank.isNotEmpty()) {
                                        formatted = listOf(mapOf(
                                            "title" to "Asian Dramas & Movies",
                                            "type" to "SUBJECTS_SERIES",
                                            "items" to mappedRank
                                        ))
                                    }
                                } catch (_: Exception) {}

                                if (formatted.isEmpty()) {
                                    try {
                                        val pNum: Int = page.toIntOrNull() ?: 1
                                        val searchPayload: Map<String, Any> = mapOf("keyword" to "Korean Drama", "page" to pNum, "pageSize" to 30)
                                        val sRaw = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/search", emptyMap(), toJsonString(searchPayload))
                                        val sMap = parseJsonToMap(sRaw)
                                        val sdMap = sMap["data"] as? Map<String, Any?>
                                        val sList = (sdMap?.get("items") ?: sdMap?.get("list") ?: sdMap?.get("subjects")) as? List<Map<String, Any?>> ?: emptyList()
                                        val mappedSearch = sList.mapNotNull { mapItem(it) }
                                        if (mappedSearch.isNotEmpty()) {
                                            formatted = listOf(mapOf(
                                                "title" to "Asian Dramas",
                                                "type" to "SUBJECTS_SERIES",
                                                "items" to mappedSearch
                                            ))
                                        }
                                    } catch (_: Exception) {}
                                }
                            }

                            // If Home/Trending returns empty, fallback to tabId=1
                            if (formatted.isEmpty() && (categoryId == 0 || categoryId == 1 || categoryId == 2)) {
                                Log.w("LocalMovieBoxServer", "Empty list for tabId $categoryId, falling back to tabId=1")
                                rawResponse = makeOfficialRequest(
                                    "GET",
                                    "/wefeed-mobile-bff/tab-operating",
                                    mapOf("tabId" to "1", "page" to page, "pageSize" to "50")
                                )
                                responseMap = parseJsonToMap(rawResponse)
                                dataMap = responseMap["data"] as? Map<String, Any?>
                                list = (dataMap?.get("list") ?: dataMap?.get("items") ?: dataMap?.get("subjects")) as? List<Map<String, Any?>> 
                                    ?: responseMap["data"] as? List<Map<String, Any?>> 
                                    ?: emptyList()
                                formatted = formatTabSections(list)
                            }

                            // Ultimate safety net: if still empty, fall back to top-rec (Discovery) or trending
                            if (formatted.isEmpty()) {
                                Log.w("LocalMovieBoxServer", "Feed still empty for categoryId $categoryId, using trending fallback")
                                try {
                                    val topRecRaw = makeOfficialRequest("POST", "/wefeed-mobile-bff/subject-api/top-rec", emptyMap(), "{}")
                                    val topMap = parseJsonToMap(topRecRaw)
                                    val tdMap = topMap["data"] as? Map<String, Any?>
                                    val tList = (tdMap?.get("list") ?: tdMap?.get("items") ?: tdMap?.get("subjects")) as? List<Map<String, Any?>>
                                        ?: topMap["data"] as? List<Map<String, Any?>>
                                        ?: emptyList()
                                    val mappedTop = tList.mapNotNull { mapItem(it) }
                                    if (mappedTop.isNotEmpty()) {
                                        formatted = listOf(mapOf(
                                            "title" to "Recommended",
                                            "type" to "SUBJECTS_SERIES",
                                            "items" to mappedTop
                                        ))
                                    }
                                } catch (_: Exception) {}
                            }

                            if (formatted.isEmpty()) {
                                throw Exception("Empty list from official API")
                            }

                            val allMovies = mutableListOf<Map<String, Any?>>()
                            formatted.forEach { sec ->
                                (sec["items"] as? List<Map<String, Any?>>)?.let { allMovies.addAll(it) }
                            }

                            val responseBody = mapOf(
                                "code" to 0,
                                "data" to mapOf(
                                    "sections" to formatted,
                                    "list" to allMovies,
                                    "items" to allMovies
                                )
                            )

                            Pair(200, toJsonString(responseBody))
                        } catch (e: Exception) {
                            Log.w("LocalMovieBoxServer", "Category fallback triggered: ${e.message}")
                            val responseBody = mapOf(
                                "code" to 0,
                                "data" to mapOf(
                                    "sections" to emptyList<Map<String, Any?>>(),
                                    "list" to emptyList<Map<String, Any?>>(),
                                    "items" to emptyList<Map<String, Any?>>()
                                )
                            )
                            Pair(200, toJsonString(responseBody))
                        }

                    } else {
                        Pair(404, "{\"code\": 404, \"msg\": \"Not Found\"}")

                    }

                }

            }

        } catch (e: Exception) {
            Log.e("LocalMovieBoxServer", "Error routing request $path", e)

            Pair(500, "{\"code\": 500, \"msg\": \"${e.localizedMessage}\"}")

        }

    }

    private fun formatTabSections(items: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val sections = mutableListOf<Map<String, Any?>>()

        var isDirectMovies = true

        for (row in items) {
            if (row.containsKey("list") || row.containsKey("items") || row.containsKey("subjects") || row.containsKey("movieList") || row.containsKey("customData") || row.containsKey("banner") || row.containsKey("rankingListData")) {
                isDirectMovies = false

                break

            }

        }

        if (isDirectMovies && items.isNotEmpty()) {
            val mapped = items.mapNotNull { mapItem(it) }

            return listOf(mapOf(

                "title" to "Movies",

                "type" to "SUBJECTS_MOVIE",

                "items" to mapped

            ))

        }

        for (row in items) {
            val title = row["title"] ?: row["name"] ?: "Section"
            val titleStr = (row["title"] ?: row["name"] ?: "Section").toString()
            val rowType = (row["type"] ?: row["subjectType"] ?: "").toString()

            if (titleStr.contains("Join Us", ignoreCase = true) ||
                (rowType != "SPORT_POST_LIST" && titleStr.contains("Short", ignoreCase = true)) ||
                titleStr.contains("Watch on TV", ignoreCase = true) ||
                titleStr.contains("Get Free Premium", ignoreCase = true) ||
                titleStr.contains("Diwali", ignoreCase = true) ||
                titleStr.contains("Offer", ignoreCase = true) ||
                rowType.contains("SINGLE_IMAGE", ignoreCase = true)
            ) continue

            val realMovies = mutableListOf<Map<String, Any?>>()
            val customEntries = mutableListOf<Map<String, Any?>>()
            val customOrdered = mutableListOf<Map<String, Any?>>()
            val isCustomRow = rowType.equals("CUSTOM", ignoreCase = true)
            var detectedShape = "PORTRAIT"

            val isFilterRow = rowType.contains("FILTER", ignoreCase = true) ||
                (titleStr.equals("Categories", ignoreCase = true) && row["filters"] is List<*>)
            val isStarRow = rowType.contains("STAR", ignoreCase = true) ||
                rowType.contains("ACTOR", ignoreCase = true) ||
                rowType.contains("STAFF", ignoreCase = true) ||
                titleStr.contains("Star", ignoreCase = true) ||
                titleStr.contains("Actor", ignoreCase = true)

            val inner = when {
                isFilterRow && row["filters"].let { it is List<*> && it.isNotEmpty() } -> {
                    detectedShape = "CHIP"
                    row["filters"] as List<Map<String, Any?>>
                }

                row["postData"].let { it is List<*> && it.isNotEmpty() } -> {
                    row["postData"] as List<Map<String, Any?>>
                }

                (row["customData"] as? Map<*, *>)?.get("items").let { it is List<*> && it.isNotEmpty() } -> {
                    val customData = row["customData"] as Map<String, Any?>
                    customData["items"] as List<Map<String, Any?>>
                }

                (row["banner"] as? Map<*, *>)?.get("banners").let { it is List<*> && it.isNotEmpty() } -> {
                    val banner = row["banner"] as Map<String, Any?>
                    val bannerList = banner["banners"] as List<Map<String, Any?>>
                    bannerList.filter { b ->
                        val hasRes = b["hasResource"] as? Boolean ?: false
                        val sub = b["subject"] as? Map<*, *>
                        val subId = (b["subjectId"] ?: "").toString()
                        val content = (b["content"] ?: "").toString()
                        hasRes && sub != null && subId != "0" && subId.isNotBlank() &&
                            !content.contains("Diwali", ignoreCase = true) &&
                            !content.contains("Offer", ignoreCase = true) &&
                            !content.contains("Premium", ignoreCase = true) &&
                            !content.contains("TV", ignoreCase = true) &&
                            !content.contains("Join", ignoreCase = true)
                    }
                }

                row["rankingListData"].let { it is Map<*, *> && it.isNotEmpty() } -> {
                    detectedShape = "RANKED"
                    val ranking = row["rankingListData"] as Map<String, Any?>
                    val directSubjects = (ranking["subjects"] ?: ranking["subjectList"]) as? List<Map<String, Any?>>
                    if (!directSubjects.isNullOrEmpty()) {
                        directSubjects
                    } else {
                        val subTabs = ranking["items"] as? List<Map<String, Any?>> ?: emptyList()
                        val firstSubId = (subTabs.firstOrNull()?.get("id") ?: subTabs.firstOrNull()?.get("rankingListId") ?: row["rankingListId"])?.toString() ?: ""
                        if (firstSubId.isNotBlank()) {
                            try {
                                val rRaw = makeOfficialRequest("GET", "/wefeed-mobile-bff/tab/ranking-list", mapOf("rankingListId" to firstSubId, "page" to "1", "perPage" to "15"))
                                val rData = (parseJsonToMap(rRaw)["data"] as? Map<String, Any?>) ?: emptyMap()
                                (rData["subjects"] ?: rData["items"] ?: rData["list"]) as? List<Map<String, Any?>> ?: emptyList()
                            } catch (_: Exception) {
                                emptyList()
                            }
                        } else emptyList()
                    }
                }

                row["staffs"].let { it is List<*> && it.isNotEmpty() } -> {
                    detectedShape = "STAR"
                    row["staffs"] as List<Map<String, Any?>>
                }

                row["stars"].let { it is List<*> && it.isNotEmpty() } -> {
                    detectedShape = "STAR"
                    row["stars"] as List<Map<String, Any?>>
                }

                row["list"].let { it is List<*> && it.isNotEmpty() } -> {
                    row["list"] as List<Map<String, Any?>>
                }

                row["items"].let { it is List<*> && it.isNotEmpty() } -> {
                    row["items"] as List<Map<String, Any?>>
                }

                row["subjects"].let { it is List<*> && it.isNotEmpty() } -> {
                    row["subjects"] as List<Map<String, Any?>>
                }

                row["movieList"].let { it is List<*> && it.isNotEmpty() } -> {
                    row["movieList"] as List<Map<String, Any?>>
                }

                else -> emptyList()
            }

            if (isStarRow) detectedShape = "STAR"
            if (rowType.contains("RANKING", ignoreCase = true)) detectedShape = "RANKED"

            val hasBanners = ((row["banner"] as? Map<*, *>)?.get("banners") as? List<*>)?.isNotEmpty() == true
            val isBannerRow = rowType.contains("BANNER", ignoreCase = true) || hasBanners

            var wideCount = 0
            var squareCount = 0
            var portraitCount = 0

            for ((idx, i) in inner.withIndex()) {
                val subjectMap = i["subject"] as? Map<String, Any?>
                val imgObj = i["image"] ?: i["avatar"] ?: i["cover"] ?: i["poster"]
                val imgUrl = when (imgObj) {
                    is Map<*, *> -> (imgObj["url"] ?: "").toString()
                    is String -> imgObj
                    else -> (i["avatarUrl"] ?: "").toString()
                }
                if (isCustomRow) {
                    val imgW = (imgObj as? Map<*, *>)?.get("width")?.toString()?.toIntOrNull() ?: 0
                    val imgH = (imgObj as? Map<*, *>)?.get("height")?.toString()?.toIntOrNull() ?: 0
                    if (imgW > 0 && imgH > 0) {
                        when {
                            imgW > imgH * 1.25 -> wideCount++
                            imgH > imgW * 1.2 -> portraitCount++
                            else -> squareCount++
                        }
                    }
                }

                if (subjectMap != null) {
                    val modSubject = subjectMap.toMutableMap()
                    val wideImage = when (val img = i["image"] ?: i["horizontalPoster"] ?: i["banner"] ?: i["poster"]) {
                        is Map<*, *> -> img["url"]?.toString()
                        is String -> img
                        else -> null
                    }
                    if (!wideImage.isNullOrEmpty()) {
                        modSubject["backdrop"] = wideImage
                        modSubject["horizontalPoster"] = wideImage
                    }
                    if (isCustomRow) {
                        mapItem(modSubject)?.toMutableMap()?.let { mappedSub ->
                            if (imgUrl.isNotBlank()) {
                                mappedSub["poster"] = com.example.util.ImageOptimizer.getOptimalUrl(imgUrl, 360)
                            }
                            val itemUrl = (i["url"] ?: i["deepLink"] ?: "").toString()
                            if (itemUrl.isNotBlank()) mappedSub["deepLink"] = itemUrl
                            mappedSub["itemType"] = "SUBJECT"
                            customOrdered.add(mappedSub)
                        }
                    } else {
                        realMovies.add(modSubject)
                    }
                } else if ((i.containsKey("subjectId") || i.containsKey("id")) && !isCustomRow && !isStarRow && !isFilterRow) {
                    realMovies.add(i)
                } else if (isCustomRow && i["hasResource"] == true && (i["title"] ?: i["name"]) != null) {
                    mapItem(i)?.toMutableMap()?.let { mappedSub ->
                        if (imgUrl.isNotBlank()) {
                            mappedSub["poster"] = com.example.util.ImageOptimizer.getOptimalUrl(imgUrl, 360)
                        }
                        val itemUrl = (i["url"] ?: i["deepLink"] ?: "").toString()
                        if (itemUrl.isNotBlank()) mappedSub["deepLink"] = itemUrl
                        mappedSub["itemType"] = "SUBJECT"
                        customOrdered.add(mappedSub)
                    }
                } else {
                    if (!isCustomRow) {
                        val imgW = (imgObj as? Map<*, *>)?.get("width")?.toString()?.toIntOrNull() ?: 0
                        val imgH = (imgObj as? Map<*, *>)?.get("height")?.toString()?.toIntOrNull() ?: 0
                        if (imgW > 0 && imgH > 0) {
                            when {
                                imgW > imgH * 1.25 -> wideCount++
                                imgH > imgW * 1.2 -> portraitCount++
                                else -> squareCount++
                            }
                        }
                    }
                    var itemTitle = (i["title"] ?: i["name"] ?: i["content"] ?: "").toString()
                    val itemUrl = (i["url"] ?: i["deepLink"] ?: "").toString()
                    if (isFilterRow && itemTitle.isBlank() && (i["isAll"] == true || itemUrl.contains("movieFilter", ignoreCase = true))) {
                        itemTitle = "All"
                    }
                    val itemId = (i["staffId"] ?: i["collectionId"] ?: i["playlistId"] ?: i["subjectId"] ?: i["opId"] ?: i["id"] ?: "${rowType}_${idx}_${itemTitle.hashCode()}").toString()
                    val iType = when {
                        isFilterRow -> "FILTER"
                        isStarRow -> "STAFF"
                        itemUrl.contains("/movie/detail", ignoreCase = true) -> "SUBJECT"
                        else -> "COLLECTION"
                    }
                    if (itemTitle.isNotBlank() || imgUrl.isNotBlank()) {
                        val optPoster = if (imgUrl.isNotBlank()) com.example.util.ImageOptimizer.getOptimalUrl(imgUrl, 360) else ""
                        val optBackdrop = if (imgUrl.isNotBlank()) com.example.util.ImageOptimizer.getOptimalUrl(imgUrl, 720) else ""
                        val blurHash = (imgObj as? Map<*, *>)?.get("thumbnail")?.toString() ?: ""
                        val avgHue = ((imgObj as? Map<*, *>)?.get("averageHueDark") ?: (imgObj as? Map<*, *>)?.get("averageHueLight"))?.toString() ?: ""
                        val entry = mapOf(
                            "id" to itemId,
                            "name" to itemTitle,
                            "poster" to optPoster,
                            "backdrop" to optBackdrop,
                            "blurHash" to blurHash,
                            "averageHue" to avgHue,
                            "deepLink" to itemUrl,
                            "itemType" to iType,
                            "description" to (i["subTitle"] ?: i["role"] ?: "").toString()
                        )
                        if (isCustomRow) customOrdered.add(entry) else customEntries.add(entry)
                    }
                }
            }

            if (isCustomRow && detectedShape == "PORTRAIT") {
                detectedShape = when {
                    wideCount > squareCount && wideCount >= portraitCount -> "WIDE"
                    portraitCount > squareCount && portraitCount > wideCount -> "TALL_CARD"
                    else -> "SQUARE"
                }
            }

            val mapped = when {
                isCustomRow && customOrdered.isNotEmpty() -> customOrdered
                realMovies.isNotEmpty() -> realMovies.mapNotNull { mapItem(it) }
                else -> customEntries
            }

            if (mapped.isNotEmpty()) {
                val dl = (row["deepLink"] ?: "").toString()
                val rId = (row["rankingListId"] ?: "").toString()
                val sectionData = mapOf(
                    "title" to title,
                    "type" to (if (isBannerRow) "BANNER" else (row["subjectType"] ?: row["type"] ?: "SUBJECTS_MOVIE")),
                    "items" to mapped,
                    "deepLink" to dl,
                    "rankingListId" to rId,
                    "cardShape" to detectedShape
                )
                if (isBannerRow) {
                    sections.add(0, sectionData)
                } else {
                    sections.add(sectionData)
                }
            }

        }

        return sections

    }

    private val adultRegex = Regex(
        """(?i)(?:^|[\s(\[\-_/,:])(18\+|18yo|r-?18|nc-?17|xxx|porn|porno|pornography|hentai|erotic|erotica|nsfw|softcore|hardcore|onlyfans|brazzers|pornhub|xvideos|xnxx|uncensored|sextape|sex\s*tape|step\s*sis|stepsis|stepsister|step\s*bro|stepbro|stepbrother|step\s*mom|step\s*son|fuck|fucking|fucked|pussy|cock|cocks|creampie|squirt|busty|milf|blowjob|handjob|anal|threesome|gangbang|cumshot|orgasm|masturbating|masturbate|horny|dildo|kooku|altbalaji|altt|primeflix|fliz|voovi|besharams|nuefliks|hotshots|moodx|xtramood|kamukta|bhabhi|nude|nudity|stripper)(?:$|[\s)\]\-_/,:!?.])"""
    )

    private val adultGenreRegex = Regex(
        """(?i)\b(18\+|adult|erotic|erotica|hentai|porn|xxx|nsfw|softcore|hardcore|r-?18|nc-?17)\b"""
    )

    private fun isAdultSearchQuery(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return false
        return adultRegex.containsMatchIn(q) || Regex("""(?i)\b(sex|nude|boobs|naked)\b""").containsMatchIn(q)
    }

    private fun isAdultOr18PlusItem(item: Map<String, Any?>): Boolean {
        val itemData = (item["subject"] as? Map<String, Any?>) ?: item

        val flagKeys = listOf("isAdult", "adult", "is18Plus", "isRestricted", "nsfw")
        for (k in flagKeys) {
            val v = itemData[k]
            if (v == true || v?.toString()?.equals("true", ignoreCase = true) == true || v?.toString() == "1") {
                return true
            }
        }

        val restrictionStr = listOf(
            itemData["restriction"],
            itemData["ageLimit"],
            itemData["rating"],
            itemData["maturityRating"],
            itemData["contentRating"]
        ).mapNotNull { it?.toString()?.trim() }.joinToString(" ")
        if (restrictionStr.isNotEmpty() && Regex("""(?i)(18\+|r-?18|nc-?17|xxx|adult|\bx\b)""").containsMatchIn(restrictionStr)) {
            return true
        }

        val genreRaw = itemData["genres"] ?: itemData["genre"] ?: itemData["tagList"] ?: itemData["categoryList"] ?: itemData["tags"]
        val genreText = when (genreRaw) {
            is List<*> -> genreRaw.mapNotNull {
                when (it) {
                    is Map<*, *> -> (it["name"] ?: it["title"])?.toString()
                    else -> it?.toString()
                }
            }.joinToString(" ")
            else -> genreRaw?.toString() ?: ""
        }
        if (genreText.isNotEmpty() && (adultGenreRegex.containsMatchIn(genreText) || genreText.contains("18+"))) {
            return true
        }

        val titleAndDesc = listOf(
            itemData["title"],
            itemData["name"],
            itemData["subjectName"],
            itemData["description"],
            itemData["intro"]
        ).mapNotNull { it?.toString() }.joinToString(" ")
        return adultRegex.containsMatchIn(titleAndDesc)
    }

    private fun mapItem(item: Map<String, Any?>): Map<String, Any?>? {
        val itemData = (item["subject"] as? Map<String, Any?>) ?: item

        val sid = (itemData["subjectId"] ?: itemData["id"] ?: "").toString()

        if (sid.isEmpty() || sid == "0") return null

        val title = (

            itemData["title"] ?: 

            itemData["name"] ?: 

            itemData["subjectName"] ?: 

            itemData["subject_name"] ?: 

            itemData["categoryName"] ?: 

            itemData["content"] ?: 

            itemData["keyword"] ?: 

            itemData["keywordName"] ?: 

            itemData["itemName"] ?: 

            itemData["show_name"] ?: 

            itemData["showTitle"] ?: 

            itemData["titleName"] ?: 

            itemData["title_en"] ?: 

            itemData["tag"] ?: 

            itemData["label"] ?: 

            item["title"] ?:

            item["name"] ?:

            "Unknown"

        ).toString()

        if (title.contains("Diwali Dhamaka", ignoreCase = true) ||
            title.contains("Special Offer", ignoreCase = true) ||
            title.contains("Free Premium", ignoreCase = true) ||
            title.contains("Join Communities", ignoreCase = true) ||
            title.contains("MovieBoxTV", ignoreCase = true)
        ) return null

        var posterUrl = ""

        val poster = itemData["poster"] ?: itemData["image"] ?: itemData["img"] ?: itemData["banner"] ?: item["poster"] ?: item["image"]

        if (poster is Map<*, *>) {
            posterUrl = poster["url"]?.toString() ?: ""

        } else if (poster is String) {
            posterUrl = poster

        }

        if (posterUrl.isEmpty()) {
            val cover = itemData["cover"]

            if (cover is Map<*, *>) {
                posterUrl = cover["url"]?.toString() ?: ""

            } else if (cover is String) {
                posterUrl = cover

            }

        }

        if (posterUrl.isEmpty()) {
            val hp = itemData["horizontalPoster"] ?: itemData["horizontalCover"]

            if (hp is Map<*, *>) {
                posterUrl = hp["url"]?.toString() ?: ""

            } else if (hp is String) {
                posterUrl = hp

            }

        }

        if (posterUrl.startsWith("//")) {
            posterUrl = "https:$posterUrl"

        }

        val score = (itemData["imdbRatingValue"] ?: itemData["imdbRate"] ?: itemData["starRating"] ?: itemData["score"] ?: "8.5").toString()

        val releaseDate = (itemData["releaseDate"] ?: itemData["releaseTime"] ?: itemData["year"] ?: "2026").toString()

        val year = if (releaseDate.length >= 4) releaseDate.substring(0, 4) else "2026"

        val runtime = itemData["duration"] ?: itemData["runtime"] ?: itemData["minute"] ?: ""

        if (title.isEmpty() || title == "Unknown" || title.isBlank() || posterUrl.isEmpty() || posterUrl.isBlank()) {
            return null

        }

        var blurHash = ""
        var averageHue = ""
        val coverObj = (itemData["cover"] as? Map<*, *>) ?: (itemData["poster"] as? Map<*, *>) ?: (itemData["horizontalPoster"] as? Map<*, *>)
        if (coverObj != null) {
            blurHash = (coverObj["thumbnail"] ?: coverObj["blurHash"])?.toString() ?: ""
            averageHue = (coverObj["averageHueDark"] ?: coverObj["averageHueLight"] ?: coverObj["averageHue"])?.toString() ?: ""
        }
        if (blurHash.isEmpty()) {
            blurHash = (itemData["blurHash"] ?: itemData["thumbnail"])?.toString() ?: ""
        }
        if (averageHue.isEmpty()) {
            averageHue = (itemData["averageHueDark"] ?: itemData["averageHueLight"] ?: itemData["averageHue"])?.toString() ?: ""
        }

        val optimalPoster = com.example.util.ImageOptimizer.getOptimalUrl(posterUrl, 360)

        var backdropUrl = ""
        val backdropObj = itemData["backdrop"] ?: itemData["horizontalPoster"] ?: itemData["horizontalCover"] ?: item["image"] ?: item["banner"]
        if (backdropObj is Map<*, *>) {
            backdropUrl = backdropObj["url"]?.toString() ?: ""
        } else if (backdropObj is String) {
            backdropUrl = backdropObj
        }
        if (backdropUrl.startsWith("//")) {
            backdropUrl = "https:$backdropUrl"
        }
        val optimalBackdrop = if (backdropUrl.isNotEmpty()) {
            com.example.util.ImageOptimizer.getOptimalUrl(backdropUrl, 1080)
        } else optimalPoster

        val genreList = when (val g = itemData["genres"] ?: itemData["genre"] ?: itemData["tagList"] ?: itemData["categoryList"]) {
            is List<*> -> g.mapNotNull {
                when (it) {
                    is Map<*, *> -> (it["name"] ?: it["title"])?.toString()
                    else -> it?.toString()
                }
            }
            is String -> g.split(",", "/", "•").map { it.trim() }.filter { it.isNotEmpty() }
            else -> emptyList()
        }

        return mapOf(

            "subjectId" to sid,

            "id" to sid,

            "title" to title,

            "name" to title,

            "poster" to optimalPoster,

            "cover" to optimalPoster,

            "backdrop" to optimalBackdrop,

            "horizontalPoster" to optimalBackdrop,

            "genres" to genreList,

            "originalPoster" to posterUrl,

            "blurHash" to blurHash,

            "averageHue" to averageHue,

            "rating" to score,

            "score" to score,

            "year" to year,

            "releaseTime" to year,

            "subjectType" to (itemData["subjectType"] ?: itemData["type"] ?: 1),

            "runtime" to runtime,

            "description" to (itemData["description"] ?: "")

        )

    }

    private fun isMovieBoxTrapUrl(url: String): Boolean {
        if (url.isEmpty()) return false
        val lower = url.lowercase()
        return lower.contains("notice.mp4") ||
            lower.contains("macdn.aoneroom.com") ||
            lower.contains("please_update") ||
            lower.contains("update_app") ||
            lower.contains("1c7de0bd3393702d9191801f15f88f8d") ||
            lower.contains("9a0461bc39da389663bf3dbb17091d3f") ||
            lower.contains("80da52722ee7de7a4303290af6783424") ||
            lower.contains("b164fbfb43")
    }

    private fun decodeUrlPrefixFromCookie(cookie: String): String? {
        if (cookie.contains("CloudFront-Policy=")) {
            try {
                val start = cookie.indexOf("CloudFront-Policy=") + "CloudFront-Policy=".length
                val end = cookie.indexOf(";", start).let { if (it == -1) cookie.length else it }
                val policy = cookie.substring(start, end)
                    .replace('-', '+').replace('_', '=').replace('~', '/')
                val json = String(android.util.Base64.decode(policy, android.util.Base64.DEFAULT), StandardCharsets.UTF_8)
                val obj = parseJsonToMap(json)
                val statements = obj["Statement"] as? List<Map<String, Any?>>
                val resource = statements?.firstOrNull()?.get("Resource")?.toString() ?: ""
                if (resource.startsWith("https://") && resource.endsWith("/*")) {
                    return resource.substring(0, resource.length - 2) + "/index.mpd"
                }
            } catch (_: Exception) {}
        }
        if (!cookie.contains("urlprefix=")) return null
        return try {
            val prefixStart = cookie.indexOf("urlprefix=") + "urlprefix=".length
            var prefixEnd = cookie.indexOf(":", prefixStart)
            if (prefixEnd == -1) prefixEnd = cookie.indexOf(";", prefixStart)
            if (prefixEnd == -1) prefixEnd = cookie.length
            val base64Str = cookie.substring(prefixStart, prefixEnd)
            val decodedPathBytes = android.util.Base64.decode(base64Str, android.util.Base64.URL_SAFE)
            val decodedPath = String(decodedPathBytes, StandardCharsets.UTF_8)
            if (!decodedPath.startsWith("https://")) return null
            if (decodedPath.endsWith("/")) "${decodedPath}index.mpd" else "${decodedPath}/index.mpd"
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchResourceV2Mirrors(
        subjectId: String,
        season: Int,
        episode: Int,
        isMovie: Boolean
    ): List<Map<String, Any?>> {
        val result = mutableListOf<Map<String, Any?>>()
        try {
            fun queryResources(se: Int, ep: Int): List<Map<String, Any?>> {
                val params = mutableMapOf(
                    "subjectId" to subjectId,
                    "page" to "1",
                    "perPage" to "20",
                    "all" to "0",
                    "startPosition" to "1",
                    "endPosition" to "1",
                    "pagerMode" to "2",
                    "resolution" to "0",
                    "isVip" to "true"
                )
                if (se > 0 || ep > 0) {
                    params["se"] = se.toString()
                    params["epFrom"] = ep.toString()
                    params["epTo"] = ep.toString()
                }
                val raw = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/resource/v2", params)
                val map = parseJsonToMap(raw)
                val d = map["data"] as? Map<String, Any?> ?: emptyMap()
                return d["list"] as? List<Map<String, Any?>> ?: emptyList()
            }

            var items = queryResources(season, episode)
            if (isMovie && items.isEmpty() && (season > 0 || episode > 0)) {
                items = queryResources(0, 0)
            }
            for (item in items) {
                val rLink = (item["resourceLink"] ?: item["downloadUrl"] ?: item["url"])?.toString() ?: ""
                if (rLink.isNotEmpty()) {
                    val resNum = item["resolution"]?.toString()?.filter { it.isDigit() }?.toIntOrNull()
                    result.add(
                        mutableMapOf(
                            "url" to rLink,
                            "quality" to if (resNum != null && resNum > 0) "${resNum}p" else "Auto",
                            "resolution" to (resNum ?: 0),
                            "signCookie" to (item["signCookie"]?.toString() ?: ""),
                            "codecName" to (item["codecName"]?.toString() ?: ""),
                            "id" to (item["resourceId"]?.toString() ?: ""),
                            "duration" to (item["duration"] ?: 0)
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w("LocalMovieBoxServer", "Failed to fetch /resource/v2 mirrors: ${e.message}")
        }
        return result
    }

    private fun recoverTrapStreamPositionV2(
        subjectId: String,
        stream: Map<String, Any?>,
        isMovie: Boolean,
        targetSe: Int?,
        targetEp: Int?
    ): Map<String, Any?>? {
        val stUrl = stream["url"]?.toString() ?: ""
        val stCookie = stream["signCookie"]?.toString() ?: ""
        val decodedUrl = decodeUrlPrefixFromCookie(stCookie)
        if (!decodedUrl.isNullOrEmpty() && !isMovieBoxTrapUrl(decodedUrl)) {
            Log.i("LocalMovieBoxServer", "Dummy video bypassed via signCookie urlprefix=. Real URL: $decodedUrl")
            val copy = stream.toMutableMap()
            copy["url"] = decodedUrl
            return copy
        }

        val stRid = (stream["id"] ?: stream["resourceId"])?.toString() ?: ""
        if (stRid.isEmpty() || stUrl.isEmpty()) return null

        return try {
            Log.i("LocalMovieBoxServer", "Detected trap clip for resource $stRid. Engaging /resource-position/v2 failover...")
            val params = mapOf(
                "subjectId" to subjectId,
                "resourceId" to stRid,
                "failUrl" to stUrl,
                "failCode" to "404",
                "resourceNum" to "0",
                "isVip" to "true"
            )
            val raw = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/resource-position/v2", params)
            val map = parseJsonToMap(raw)
            val d = map["data"] as? Map<String, Any?> ?: emptyMap()
            val recList = d["list"] as? List<Map<String, Any?>> ?: emptyList()

            for (recItem in recList) {
                val recRid = (recItem["resourceId"] ?: stRid).toString()
                if (recRid != stRid) continue
                if (!isMovie && targetSe != null && targetEp != null) {
                    val rSe = (recItem["se"] ?: recItem["season"])?.toString()?.toIntOrNull()
                    val rEp = (recItem["ep"] ?: recItem["episode"])?.toString()?.toIntOrNull()
                    if (rSe != null && rEp != null && (rSe != targetSe || rEp != targetEp)) {
                        continue
                    }
                }
                val realLink = (recItem["resourceLink"] ?: recItem["url"])?.toString() ?: ""
                if ((realLink.startsWith("http://") || realLink.startsWith("https://")) && !isMovieBoxTrapUrl(realLink)) {
                    Log.i("LocalMovieBoxServer", "FAILOVER SUCCESS via /resource-position/v2: ${realLink.take(60)}...")
                    val resNum = recItem["resolution"]?.toString()?.filter { it.isDigit() }?.toIntOrNull()
                    return mutableMapOf(
                        "url" to realLink,
                        "quality" to if (resNum != null && resNum > 0) "${resNum}p" else (stream["quality"]?.toString() ?: "Auto"),
                        "resolution" to (resNum ?: stream["resolution"] ?: 0),
                        "signCookie" to ((recItem["signCookie"] ?: stream["signCookie"])?.toString() ?: ""),
                        "codecName" to ((recItem["codecName"] ?: stream["codecName"])?.toString() ?: ""),
                        "id" to recRid,
                        "duration" to (recItem["duration"] ?: stream["duration"] ?: 0)
                    )
                }
            }
            null
        } catch (e: Exception) {
            Log.w("LocalMovieBoxServer", "Recovery via /resource-position/v2 failed: ${e.message}")
            null
        }
    }

    private fun parseQueryParams(query: String): Map<String, String> = LocalServerJsonUtils.parseQueryParams(query)

    private fun webBearer(forceNew: Boolean = false): String? {
        val now = System.currentTimeMillis()
        if (!forceNew) {
            val cached = webBearerToken
            if (!cached.isNullOrEmpty() && now < webBearerExpiresAt) return cached
        }
        return try {
            val request = Request.Builder()
                .url(MovieBoxWebContract.WEB_API + "/wefeed-h5api-bff/home")
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("X-Client-Info", "{\"timezone\":\"Asia/Kolkata\"}")
                .header("X-Request-Lang", "en")
                .header("x-site-domain", "")
                .header("Referer", MovieBoxWebContract.ORIGIN + "/")
                .header("Origin", MovieBoxWebContract.ORIGIN)
                .header("User-Agent", MovieBoxWebContract.USER_AGENT)
                .header("X-Client-Token", MovieBoxWebContract.webClientToken())
                .get()
                .build()
            webOkHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val xUser = response.header("x-user") ?: return null
                val token = try {
                    org.json.JSONObject(xUser).optString("token")
                } catch (_: Exception) {
                    ""
                }
                if (token.isBlank()) return null
                webBearerToken = token
                webBearerExpiresAt = System.currentTimeMillis() + 30 * 60 * 1000L
                token
            }
        } catch (e: Exception) {
            Log.w("LocalMovieBoxServer", "Web guest token request failed: ${e.message}")
            null
        }
    }

    private fun webGetJson(pathWithQuery: String, detailPath: String? = null, postBody: String? = null): org.json.JSONObject? {
        var bearer = webBearer() ?: return null
        for (attempt in 0..1) {
            val referer = if (!detailPath.isNullOrEmpty()) {
                "${MovieBoxWebContract.ORIGIN}/detail/$detailPath"
            } else {
                "${MovieBoxWebContract.ORIGIN}/"
            }
            try {
                val requestBuilder = Request.Builder()
                    .url(MovieBoxWebContract.WEB_API + pathWithQuery)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("X-Client-Info", "{\"timezone\":\"Asia/Kolkata\"}")
                    .header("X-Request-Lang", "en")
                    .header("x-site-domain", "")
                    .header("Referer", referer)
                    .header("Origin", MovieBoxWebContract.ORIGIN)
                    .header("User-Agent", MovieBoxWebContract.USER_AGENT)
                    .header("Authorization", "Bearer $bearer")
                if (postBody != null) {
                    requestBuilder.post(postBody.toRequestBody("application/json;charset=UTF-8".toMediaTypeOrNull()))
                } else {
                    requestBuilder.get()
                }
                val request = requestBuilder.build()
                var retryWithFreshToken = false
                webOkHttpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string() ?: ""
                    val unauthorized = response.code == 401 ||
                        body.contains("JWT token has expired") ||
                        body.contains("\"code\":401") ||
                        body.contains("\"code\": 401") ||
                        body.contains("\"code\":441") ||
                        body.contains("\"code\": 441")
                    if (unauthorized && attempt == 0) {
                        retryWithFreshToken = true
                    } else {
                        if (!response.isSuccessful) return null
                        return try {
                            org.json.JSONObject(body)
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
                if (!retryWithFreshToken) return null
            } catch (e: Exception) {
                Log.w("LocalMovieBoxServer", "Web API request failed: ${e.message}")
                return null
            }
            bearer = webBearer(forceNew = true) ?: return null
        }
        return null
    }

    private fun movieBoxDetailPath(subjectId: String, fallbackDetailUrl: String?): String? {
        webDetailPathCache[subjectId]?.let { return it }
        var detailUrl = fallbackDetailUrl
        var title: String? = null
        var path = MovieBoxWebContract.detailPathFromDetailUrl(detailUrl)
        if (path == null) {
            try {
                val raw = makeOfficialRequest("GET", "/wefeed-mobile-bff/subject-api/get", mapOf("subjectId" to subjectId))
                val data = parseJsonToMap(raw)["data"] as? Map<String, Any?>
                val fetchedDetailUrl = data?.get("detailUrl")?.toString()
                if (!fetchedDetailUrl.isNullOrBlank()) detailUrl = fetchedDetailUrl
                title = (data?.get("title") ?: data?.get("name"))?.toString()
                path = MovieBoxWebContract.detailPathFromDetailUrl(detailUrl)
            } catch (_: Exception) {}
        }
        if (path == null && !title.isNullOrBlank()) {
            path = webSearchDetailPath(subjectId, title)
        }
        if (path == null) return null
        webDetailPathCache[subjectId] = path
        return path
    }

    private fun webSearchDetailPath(subjectId: String, title: String): String? {
        for (keyword in MovieBoxWebContract.searchKeywords(title)) {
            val body = MovieBoxWebContract.buildSearchBody(keyword)
            val json = webGetJson(MovieBoxWebContract.buildSearchPath(), detailPath = null, postBody = body) ?: continue
            val path = MovieBoxWebContract.detailPathForSubject(json, subjectId)
            if (path != null) {
                Log.i("LocalMovieBoxServer", "Web search resolved detail path for $subjectId")
                return path
            }
        }
        return null
    }

    private fun tryResolveWebPlayback(
        subjectId: String,
        season: Int,
        episode: Int,
        detailUrl: String?
    ): MovieBoxWebPlay? {
        if (subjectId.isBlank()) return null
        val detailPath = movieBoxDetailPath(subjectId, detailUrl) ?: return null
        val playJson = webGetJson(
            MovieBoxWebContract.buildPlayPath(subjectId, season, episode, detailPath),
            detailPath
        ) ?: return null
        val play = MovieBoxWebContract.parsePlay(playJson, season, episode)
        if (play.streams.isEmpty()) {
            Log.i("LocalMovieBoxServer", "Web playback has no full stream for $subjectId (restricted=${play.restricted})")
            return play
        }
        val streamId = play.streams.firstOrNull()?.id.orEmpty()
        val captions = if (streamId.isNotEmpty()) {
            webGetJson(MovieBoxWebContract.buildCaptionPath(subjectId, streamId), detailPath)
                ?.let { MovieBoxWebContract.parseCaptions(it) }
                ?: emptyList()
        } else {
            emptyList()
        }
        return play.copy(captions = captions)
    }

    private fun makeOfficialRequest(
        method: String,
        endpoint: String,
        queryParams: Map<String, String> = emptyMap(),
        bodyString: String = "",
        targetRegion: String = ""
    ): String = tokenSigner.makeOfficialRequest(method, endpoint, queryParams, bodyString, targetRegion)

    private fun isTokenExpired(jwt: String?): Boolean = tokenSigner.isTokenExpired(jwt)

    fun preBootstrapRegionToken(targetRegion: String) = tokenSigner.bootstrapGuestToken(targetRegion)

    private fun bootstrapGuestToken(targetRegion: String = "") = tokenSigner.bootstrapGuestToken(targetRegion)

    private fun getMockTrending(): List<Map<String, Any?>> = LocalServerJsonUtils.getMockTrending()

    private fun toJsonString(obj: Any?): String = LocalServerJsonUtils.toJsonString(obj)

    private fun parseJsonToMap(jsonStr: String): Map<String, Any?> = LocalServerJsonUtils.parseJsonToMap(jsonStr)

    private fun jsonToMap(json: org.json.JSONObject): Map<String, Any?> = LocalServerJsonUtils.jsonToMap(json)

    private fun jsonToList(array: org.json.JSONArray): List<Any?> = LocalServerJsonUtils.jsonToList(array)
}