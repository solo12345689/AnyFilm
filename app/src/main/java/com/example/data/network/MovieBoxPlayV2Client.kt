package com.example.data.network

import android.util.Base64
import android.util.Log
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * MovieBox encrypted Play V2 client (`https://officialmoviebox.com/wefeed-h5api-bff/subject/play/v2`).
 *
 * The legacy mobile `/wefeed-mobile-bff/subject-api/play-info/v2` and unencrypted H5
 * `/wefeed-h5api-bff/subject/play` endpoints now return 900-second (15-minute) `/preview/`
 * DASH clips or anti-piracy placeholders that cannot be downloaded. Play V2 negotiates a
 * P-256 ECDH session, derives AES-256-GCM + HMAC-SHA256 keys via HKDF-SHA256, and returns
 * full-length downloadable MP4s plus adaptive DASH streams with per-stream `X-MB-Token` headers.
 */
object MovieBoxPlayV2Client {
    const val OFFICIAL_BASE = "https://officialmoviebox.com"
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    const val PLAY_V2_MEDIA_COOKIE =
        "Referer=$OFFICIAL_BASE/;Origin=$OFFICIAL_BASE"

    private const val TAG = "MovieBoxPlayV2"
    private const val PLAY_V2_VERSION = 1
    private const val SIGN_VERSION = "1"
    private const val SESSION_PATH = "/wefeed-h5api-bff/play/crypto/session"
    private const val PLAY_V2_PATH = "/wefeed-h5api-bff/subject/play/v2"
    private const val CAPTION_PATH = "/wefeed-h5api-bff/subject/caption"
    private const val FINGERPRINT_PAGE_ID = "ssr-movieboxId"
    private const val PREVIEW_DURATION_LIMIT_SECONDS = 960

    private val HEADER_KEY_REGEX = Regex("^[!#$%&'*+\\-.^_`|~0-9A-Za-z]+$")
    private val NON_VIDEO_TITLE_REGEX = Regex(
        "\\b(guitar|piano|cover|8d audio|ambient|session|lyrics|remix|ost|soundtrack|ringtone|trailer|teaser|full video|karaoke|slowed|reverb|reaction)\\b",
        RegexOption.IGNORE_CASE
    )
    private val NUXT_DATA_REGEX = Regex(
        "<script[^>]*id=[\"']__NUXT_DATA__[\"'][^>]*>([\\s\\S]*?)</script>",
        RegexOption.IGNORE_CASE
    )

    private val sessionLock = Any()
    @Volatile
    private var cachedSession: PlaySession? = null
    private val detailPathCache = ConcurrentHashMap<String, Pair<String, String>>()
    private val secureRandom = SecureRandom()

    data class PlaySession(
        val kid: String,
        val site: String,
        val expiresAtSec: Long,
        val serverTimeOffsetMs: Long,
        val aesKey: ByteArray,
        val signKey: ByteArray,
    )

    data class ResolvedWebStream(
        val id: String,
        val url: String,
        val quality: String,
        val resolution: Int,
        val size: String,
        val duration: Int,
        val format: String,
        val headerCookie: String,
    )

    data class ResolvedWebPlay(
        val streams: List<ResolvedWebStream>,
        val captions: List<MovieBoxWebCaption>,
        val restricted: Boolean = false,
    )

    private data class CandidateSubject(
        val subjectId: String,
        val detailPath: String,
        val title: String,
        val subjectType: Int,
        val hasResource: Boolean,
    )

    fun resolve(
        client: OkHttpClient,
        subjectId: String,
        season: Int,
        episode: Int,
        detailUrl: String?,
        title: String?,
    ): ResolvedWebPlay? {
        if (subjectId.isBlank()) return null
        val isMovie = season <= 0 && episode <= 0
        val tried = HashSet<String>()
        var lastRestricted = false

        fun attempt(targetSubjectId: String, targetDetailPath: String): ResolvedWebPlay? {
            if (targetSubjectId.isBlank() || targetDetailPath.isBlank()) return null
            if (!tried.add("$targetSubjectId:$targetDetailPath")) return null
            val res = resolveForTarget(client, targetSubjectId, targetDetailPath, season, episode, isMovie)
            if (res != null && res.streams.isNotEmpty()) {
                detailPathCache[subjectId] = targetSubjectId to targetDetailPath
                return res
            }
            if (res?.restricted == true) lastRestricted = true
            return null
        }

        // 1. Try cached mapping or mobile detailUrl first.
        detailPathCache[subjectId]?.let { (cachedSid, cachedDp) ->
            attempt(cachedSid, cachedDp)?.let { return it }
        }
        MovieBoxWebContract.detailPathFromDetailUrl(detailUrl)?.let { dp ->
            attempt(subjectId, dp)?.let { return it }
        }

        // 2. Fall back to officialmoviebox.com web search when detailUrl is missing or returned empty/preview-only.
        val candidates = resolveSearchCandidates(client, subjectId, title, isMovie)
        for (cand in candidates) {
            val candSid = cand.subjectId.ifBlank { subjectId }
            attempt(candSid, cand.detailPath)?.let { return it }
        }

        return if (lastRestricted) ResolvedWebPlay(emptyList(), emptyList(), restricted = true) else null
    }

    private fun resolveForTarget(
        client: OkHttpClient,
        subjectId: String,
        detailPath: String,
        season: Int,
        episode: Int,
        isMovie: Boolean,
    ): ResolvedWebPlay? {
        val watchReferer = buildWatchReferer(subjectId, detailPath, isMovie, season, episode)

        val queryEntries = mutableListOf(
            "subjectId" to subjectId,
            "detailPath" to detailPath,
        )
        if (!isMovie) {
            queryEntries.add("se" to season.coerceAtLeast(1).toString())
            queryEntries.add("ep" to episode.coerceAtLeast(1).toString())
        }
        queryEntries.add("streamSignType" to "1")

        val playJson = fetchPlayV2(client, queryEntries, watchReferer) ?: return null
        val code = playJson.optInt("code", -1)
        if (code != 0) {
            val data = playJson.optJSONObject("data")
            val limited = data?.optBoolean("limited", false) == true
            return if (limited) ResolvedWebPlay(emptyList(), emptyList(), restricted = true) else null
        }

        val data = playJson.optJSONObject("data") ?: return null
        if (data.has("hasResource") && !data.optBoolean("hasResource", true)) {
            return ResolvedWebPlay(emptyList(), emptyList())
        }
        val restricted = data.optBoolean("limited", false) || data.optBoolean("vipLocked", false)

        val streams = parsePlayV2Streams(data, isMovie)
        if (streams.isEmpty()) {
            return ResolvedWebPlay(emptyList(), emptyList(), restricted = restricted)
        }

        val first = streams.first()
        val captions = if (first.id.isNotEmpty() && first.format.isNotEmpty()) {
            fetchCaptions(client, subjectId, detailPath, first.id, first.format, watchReferer)
        } else {
            emptyList()
        }
        return ResolvedWebPlay(streams, captions, restricted = false)
    }

    private fun parsePlayV2Streams(data: JSONObject, isMovie: Boolean): List<ResolvedWebStream> {
        val raw = mutableListOf<JSONObject>()
        listOf("streams", "hls", "dash").forEach { key ->
            val arr = data.optJSONArray(key) ?: return@forEach
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optBoolean("vipLocked", false)) continue
                val url = obj.optString("url").trim()
                if (!MovieBoxWebContract.isHttpsUrl(url) || MovieBoxWebContract.isPlaceholderUrl(url)) continue
                raw.add(obj)
            }
        }
        if (raw.isEmpty()) return emptyList()

        // Drop 15-minute (900s) /preview/ clips for movies whenever full-length streams exist.
        val fullOnly = raw.filter { obj ->
            val url = obj.optString("url")
            val duration = obj.optInt("duration", 0)
            val isPreviewUrl = url.contains("/preview/", ignoreCase = true)
            !isPreviewUrl && (!isMovie || duration <= 0 || duration > PREVIEW_DURATION_LIMIT_SECONDS)
        }
        if (isMovie && fullOnly.isEmpty()) {
            return emptyList()
        }
        val chosen = if (fullOnly.isNotEmpty()) fullOnly else raw

        val seen = LinkedHashSet<String>()
        val results = mutableListOf<ResolvedWebStream>()
        for (obj in chosen) {
            val url = obj.optString("url").trim()
            if (!seen.add(url)) continue
            val declaredFmt = obj.optString("format").trim().uppercase()
            val format = when {
                declaredFmt == "DASH" || declaredFmt == "MPD" || url.contains(".mpd", ignoreCase = true) -> "DASH"
                declaredFmt == "HLS" || declaredFmt == "M3U8" || url.contains(".m3u8", ignoreCase = true) -> "HLS"
                else -> "MP4"
            }
            val resolutionsStr = obj.optString("resolutions")
            val bestRes = resolutionsStr.split(',')
                .mapNotNull { it.trim().trimEnd('p', 'P').toIntOrNull() }
                .filter { it in 1..4320 }
                .maxOrNull() ?: obj.optInt("resolution", 0)
            val quality = if (bestRes > 0) "${bestRes}p" else format
            val signKey = obj.optString("signHeaderKey").trim()
            val signCookie = obj.optString("signCookie").trim()
            val headerCookie = buildString {
                append(PLAY_V2_MEDIA_COOKIE)
                if (signKey.isNotEmpty() && signCookie.isNotEmpty() && HEADER_KEY_REGEX.matches(signKey)) {
                    append(';').append(signKey).append('=').append(signCookie)
                }
            }
            results.add(
                ResolvedWebStream(
                    id = obj.optString("id").trim(),
                    url = url,
                    quality = quality,
                    resolution = bestRes,
                    size = obj.optString("size").trim(),
                    duration = obj.optInt("duration", 0),
                    format = format,
                    headerCookie = headerCookie,
                )
            )
        }

        // Prefer direct downloadable MP4 over DASH/HLS, then highest resolution.
        return results.sortedWith(
            compareByDescending<ResolvedWebStream> { it.format == "MP4" }
                .thenByDescending { it.resolution }
                .thenByDescending { it.size.toLongOrNull() ?: 0L }
        ).take(8)
    }

    private fun resolveSearchCandidates(
        client: OkHttpClient,
        subjectId: String,
        title: String?,
        isMovie: Boolean,
    ): List<CandidateSubject> {
        val cleanTitle = title?.trim().orEmpty()
        if (cleanTitle.isEmpty()) return emptyList()
        val candidates = searchWebSubjects(client, cleanTitle)
        if (candidates.isEmpty()) return emptyList()

        val exact = candidates.filter { it.subjectId == subjectId && it.detailPath.isNotEmpty() }
        val targetNorm = normalizeTitle(cleanTitle.replace(Regex("\\[[^\\]]*]"), " "))
        val scored = candidates
            .filter { it.subjectId != subjectId && it.detailPath.isNotEmpty() }
            .map { cand -> cand to scoreCandidate(cand, targetNorm, isMovie) }
            .filter { it.second >= 45 }
            .sortedByDescending { it.second }
            .map { it.first }
        return (exact + scored).take(3)
    }

    private fun searchWebSubjects(client: OkHttpClient, keyword: String): List<CandidateSubject> {
        return try {
            val url = "$OFFICIAL_BASE/web/searchResult?keyword=${enc(keyword)}"
            val req = Request.Builder()
                .url(url)
                .header("Cookie", "token=")
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Referer", "$OFFICIAL_BASE/")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val html = resp.body?.string() ?: return emptyList()
                val match = NUXT_DATA_REGEX.find(html) ?: return emptyList()
                val raw = JSONArray(match.groupValues[1])
                val root = hydrateNuxtData(raw)
                val out = mutableListOf<CandidateSubject>()
                val seen = HashSet<String>()
                collectSubjects(root, out, seen, java.util.Collections.newSetFromMap(java.util.IdentityHashMap()))
                out
            }
        } catch (e: Exception) {
            Log.w(TAG, "Web search failed for '$keyword': ${e.message}")
            emptyList()
        }
    }

    private fun hydrateNuxtData(values: JSONArray): Any? {
        val hydrated = HashMap<Int, Any?>()
        fun hydrate(indexObj: Any?): Any? {
            if (indexObj !is Number) return indexObj
            val idx = indexObj.toInt()
            if (idx < 0 || idx >= values.length()) return null
            if (hydrated.containsKey(idx)) return hydrated[idx]
            val value = values.opt(idx)
            when (value) {
                is JSONArray -> {
                    val tag = value.opt(0)
                    if (tag is String && tag in setOf("Reactive", "ShallowReactive", "Ref", "ShallowRef")) {
                        val res = hydrate(value.opt(1))
                        hydrated[idx] = res
                        return res
                    }
                    if (tag == "Set") {
                        val list = ArrayList<Any?>()
                        hydrated[idx] = list
                        for (i in 1 until value.length()) list.add(hydrate(value.opt(i)))
                        return list
                    }
                    if (tag is String && value.length() == 2 &&
                        tag in setOf("Date", "BigInt", "RegExp", "URL", "Map", "EmptyRef", "EmptyShallowRef", "Symbol")
                    ) return null
                    val list = ArrayList<Any?>(value.length())
                    hydrated[idx] = list
                    for (i in 0 until value.length()) {
                        val item = value.opt(i)
                        list.add(if (item is Number && item.toInt() == -2) null else hydrate(item))
                    }
                    return list
                }
                is JSONObject -> {
                    val map = LinkedHashMap<String, Any?>()
                    hydrated[idx] = map
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k == "__proto__") continue
                        map[k] = hydrate(value.opt(k))
                    }
                    return map
                }
                else -> {
                    hydrated[idx] = value
                    return value
                }
            }
        }
        return if (values.length() > 0) hydrate(0) else null
    }

    private fun collectSubjects(
        node: Any?,
        out: MutableList<CandidateSubject>,
        seenKeys: MutableSet<String>,
        visited: MutableSet<Any>,
    ) {
        if (node == null || node !is Collection<*> && node !is Map<*, *>) return
        if (!visited.add(node)) return
        when (node) {
            is Map<*, *> -> {
                val dp = node["detailPath"] as? String
                val title = node["title"] as? String
                if (!dp.isNullOrBlank() && !title.isNullOrBlank()) {
                    val sid = node["subjectId"]?.toString().orEmpty()
                    val key = "$sid:$dp"
                    if (seenKeys.add(key)) {
                        val st = (node["subjectType"] as? Number)?.toInt() ?: 0
                        val hasRes = node["hasResource"] as? Boolean ?: true
                        out.add(CandidateSubject(sid, dp, title, st, hasRes))
                    }
                }
                node.values.forEach { collectSubjects(it, out, seenKeys, visited) }
            }
            is Collection<*> -> node.forEach { collectSubjects(it, out, seenKeys, visited) }
        }
    }

    private fun normalizeTitle(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9\\s]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun scoreCandidate(cand: CandidateSubject, targetNorm: String, isMovie: Boolean): Int {
        if (NON_VIDEO_TITLE_REGEX.containsMatchIn(cand.title)) return -100
        val clean = normalizeTitle(cand.title.replace(Regex("\\[[^\\]]*]"), " "))
        if (clean.isEmpty() || targetNorm.isEmpty()) return -50
        var score = when {
            clean == targetNorm -> 90
            clean.startsWith("$targetNorm ") -> 65
            clean.contains(targetNorm) -> 45
            else -> return -50
        }
        if (isMovie && cand.subjectType == 2) score -= 50
        if (!isMovie && cand.subjectType == 1) score -= 50
        if (cand.title.contains("hindi", ignoreCase = true)) score += 10
        if (!cand.hasResource) score -= 40
        return score
    }

    private fun fetchCaptions(
        client: OkHttpClient,
        subjectId: String,
        detailPath: String,
        streamId: String,
        format: String,
        referer: String,
    ): List<MovieBoxWebCaption> {
        return try {
            val url = "$OFFICIAL_BASE$CAPTION_PATH?format=${enc(format)}&id=${enc(streamId)}" +
                "&subjectId=${enc(subjectId)}&detailPath=${enc(detailPath)}"
            val req = Request.Builder()
                .url(url)
                .header("Cookie", "token=")
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .header("x-client-info", "{\"timezone\":\"Asia/Colombo\"}")
                .header("x-source", "")
                .header("Referer", referer)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string() ?: return emptyList()
                MovieBoxWebContract.parseCaptions(JSONObject(body))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchPlayV2(
        client: OkHttpClient,
        entries: List<Pair<String, String>>,
        referer: String,
    ): JSONObject? {
        val qs = entries.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }
        val playUrl = "$OFFICIAL_BASE$PLAY_V2_PATH?$qs"

        for (attempt in 0..1) {
            val session = getOrNegotiateSession(client, referer, forceNew = attempt > 0) ?: return null
            val requestIdBytes = ByteArray(16).also { secureRandom.nextBytes(it) }
            val requestId = b64uEncode(requestIdBytes)
            val timestamp = ((System.currentTimeMillis() + session.serverTimeOffsetMs) / 1000L).toString()
            val signPayload = buildSignPayload(entries, session.kid, requestId, timestamp)
            val signature = b64uEncode(hmacSha256(session.signKey, signPayload))

            val req = Request.Builder()
                .url(playUrl)
                .header("Cookie", "token=")
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .header("x-client-info", "{\"timezone\":\"Asia/Colombo\"}")
                .header("x-source", "")
                .header("X-Request-Lang", "en")
                .header("Referer", referer)
                .header("Origin", OFFICIAL_BASE)
                .header("X-Play-Fingerprint", buildPlayFingerprint(referer))
                .header("X-Play-Key-Id", session.kid)
                .header("X-Play-Request-Id", requestId)
                .header("X-Play-Sign-Version", SIGN_VERSION)
                .header("X-Play-Timestamp", timestamp)
                .header("X-Play-Signature", signature)
                .get()
                .build()

            try {
                client.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string() ?: return null
                    val body = JSONObject(bodyStr)
                    val reason = body.optString("reason").ifEmpty { body.optString("message") }
                    if (attempt == 0 && reason in setOf("KEY_MISSING", "KEY_EXPIRED_OR_NOT_FOUND", "IP_MISMATCH")) {
                        synchronized(sessionLock) { cachedSession = null }
                        continue
                    }
                    if (!resp.isSuccessful || body.optInt("code", -1) != 0) {
                        return body
                    }
                    val encObj = body.optJSONObject("data")
                    if (encObj != null && encObj.has("iv") && encObj.has("ciphertext")) {
                        val iv = b64uDecode(encObj.getString("iv"))
                        val ct = b64uDecode(encObj.getString("ciphertext"))
                        val aad = buildAad(session.kid, session.site, requestId)
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(session.aesKey, "AES"), GCMParameterSpec(128, iv))
                        cipher.updateAAD(aad)
                        val plain = String(cipher.doFinal(ct), Charsets.UTF_8)
                        return JSONObject().put("code", 0).put("data", JSONObject(plain))
                    }
                    return body
                }
            } catch (e: Exception) {
                Log.w(TAG, "play/v2 request failed (attempt $attempt): ${e.message}")
                if (attempt == 1) return null
            }
        }
        return null
    }

    private fun getOrNegotiateSession(client: OkHttpClient, referer: String, forceNew: Boolean): PlaySession? {
        synchronized(sessionLock) {
            val cur = cachedSession
            if (!forceNew && cur != null && cur.expiresAtSec * 1000L > System.currentTimeMillis() + cur.serverTimeOffsetMs + 10_000L) {
                return cur
            }
        }
        val fresh = negotiateSession(client, referer) ?: return null
        synchronized(sessionLock) { cachedSession = fresh }
        return fresh
    }

    private fun negotiateSession(client: OkHttpClient, referer: String): PlaySession? {
        return try {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
            val kp = kpg.generateKeyPair()
            val ecPub = kp.public as ECPublicKey
            val rawClientPub = ByteArray(65)
            rawClientPub[0] = 0x04
            val x = toFixed32(ecPub.w.affineX)
            val y = toFixed32(ecPub.w.affineY)
            System.arraycopy(x, 0, rawClientPub, 1, 32)
            System.arraycopy(y, 0, rawClientPub, 33, 32)

            val payload = JSONObject()
                .put("v", PLAY_V2_VERSION)
                .put("client_public_key", b64uEncode(rawClientPub))
                .toString()

            val req = Request.Builder()
                .url("$OFFICIAL_BASE$SESSION_PATH")
                .header("Cookie", "token=")
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .header("User-Agent", USER_AGENT)
                .header("x-client-info", "{\"timezone\":\"Asia/Colombo\"}")
                .header("x-source", "")
                .header("Referer", referer)
                .header("Origin", OFFICIAL_BASE)
                .post(payload.toRequestBody("application/json;charset=UTF-8".toMediaTypeOrNull()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val data = JSONObject(resp.body?.string() ?: return null)
                if (data.optInt("code", -1) != 0) return null
                val crypto = data.optJSONObject("crypto") ?: return null
                if (crypto.optString("status") != "ok") return null

                val kid = crypto.getString("kid")
                val site = crypto.getString("site")
                val salt = b64uDecode(crypto.getString("salt"))
                val serverPubRaw = b64uDecode(crypto.getString("server_public_key"))
                if (serverPubRaw.size != 65 || serverPubRaw[0] != 0x04.toByte()) return null

                val serverPoint = ECPoint(
                    BigInteger(1, serverPubRaw.copyOfRange(1, 33)),
                    BigInteger(1, serverPubRaw.copyOfRange(33, 65))
                )
                val serverPub = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(serverPoint, ecPub.params))
                val ka = KeyAgreement.getInstance("ECDH")
                ka.init(kp.private)
                ka.doPhase(serverPub, true)
                val sharedSecret = ka.generateSecret()

                val aesInfo = buildInfo("wefeed-play", kid, site)
                val signInfo = buildInfo("wefeed-play-sign", kid, site)
                val serverTime = crypto.optLong("server_time", data.optLong("server_time", System.currentTimeMillis() / 1000L))
                val expiresAt = crypto.getLong("expires_at")
                val offsetMs = serverTime * 1000L - System.currentTimeMillis()

                PlaySession(
                    kid = kid,
                    site = site,
                    expiresAtSec = expiresAt,
                    serverTimeOffsetMs = offsetMs,
                    aesKey = hkdfSha256(sharedSecret, salt, aesInfo),
                    signKey = hkdfSha256(sharedSecret, salt, signInfo),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "play/v2 session negotiation failed: ${e.message}")
            null
        }
    }

    private fun buildWatchReferer(subjectId: String, detailPath: String, isMovie: Boolean, season: Int, episode: Int): String {
        val se = if (isMovie) "" else season.coerceAtLeast(1).toString()
        val ep = if (isMovie) "" else episode.coerceAtLeast(1).toString()
        return "$OFFICIAL_BASE/movies/$detailPath?id=${enc(subjectId)}&type=/movie/detail&detailSe=$se&detailEp=$ep&lang=en"
    }

    private fun buildPlayFingerprint(pageUrl: String): String {
        val errors = JSONObject()
            .put("c", "u")
            .put("g", "u")
            .put("h", "u")
            .put("m", "u")
            .put("s", "u")
            .put("t", "u")
            .put("l", "u")
            .put("a", "u")
            .put("p", "u")
            .put("w", "u")
        val payload = JSONObject()
            .put("v", 1)
            .put("d", JSONObject())
            .put("e", errors)
            .put("url", pageUrl)
            .put("pId", FINGERPRINT_PAGE_ID)
            .toString()
        return b64uEncode(payload.toByteArray(Charsets.UTF_8))
    }

    private fun buildAad(kid: String, site: String, requestId: String): ByteArray =
        "[$PLAY_V2_VERSION,${JSONObject.quote(kid)},${JSONObject.quote(site)},${JSONObject.quote(requestId)}]"
            .toByteArray(Charsets.UTF_8)

    private fun buildInfo(label: String, kid: String, site: String): ByteArray =
        "[${JSONObject.quote(label)},$PLAY_V2_VERSION,${JSONObject.quote(kid)},${JSONObject.quote(site)}]"
            .toByteArray(Charsets.UTF_8)

    private fun buildSignPayload(
        entries: List<Pair<String, String>>,
        kid: String,
        requestId: String,
        timestamp: String,
    ): ByteArray {
        val sorted = entries.sortedWith(compareBy({ it.first }, { it.second }))
        val out = ByteArrayOutputStream()
        out.write("wefeed-play-sign-v1".toByteArray(Charsets.UTF_8))
        out.write(u32be(sorted.size))
        for ((k, v) in sorted) {
            out.write(lenPrefixed(k))
            out.write(lenPrefixed(v))
        }
        out.write(lenPrefixed(kid))
        out.write(lenPrefixed(requestId))
        out.write(lenPrefixed(SIGN_VERSION))
        out.write(lenPrefixed(timestamp))
        return out.toByteArray()
    }

    private fun lenPrefixed(s: String): ByteArray {
        val bytes = s.toByteArray(Charsets.UTF_8)
        return u32be(bytes.size) + bytes
    }

    private fun u32be(n: Int): ByteArray = ByteBuffer.allocate(4).putInt(n).array()

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        return hmacSha256(prk, info + byteArrayOf(1))
    }

    private fun toFixed32(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        return when {
            raw.size == 32 -> raw
            raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
            else -> ByteArray(32 - raw.size) + raw
        }
    }

    private fun b64uEncode(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun b64uDecode(str: String): ByteArray =
        Base64.decode(str, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
