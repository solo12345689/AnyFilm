package com.example.worker

import android.content.Context
import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.local.HistoryEntity
import com.example.data.local.MovieDatabase
import com.example.data.model.MovieSubject
import com.example.data.network.AniFamRetrofitClient
import com.example.data.network.AppDohDns
import com.example.data.network.CastleNetworkClient
import com.example.data.network.MovieBoxDirectSearchClient
import com.example.data.network.MxPlayerNetworkClient
import com.example.data.network.TmdbOttService
import com.example.data.preferences.PreferencesManager
import com.example.util.AppNotificationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class RecommendationAndUpdateWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "RecUpdateWorker"
        private const val LEGACY_UNIQUE_WORK_NAME = "anyfilm_periodic_notif_check"
        private const val UNIQUE_WORK_NAME = "anyfilm_periodic_notif_check_v3"
        private const val IMMEDIATE_WORK_NAME = "anyfilm_immediate_notif_check"
        private const val REC_COOLDOWN_MS = 2L * 60 * 60 * 1000 // every 2 hours (like MovieBox pushGap)
        private const val REC_JITTER_GRACE_MS = 10L * 60 * 1000 // tolerate WorkManager early execution

        fun schedule(context: Context, @Suppress("UNUSED_PARAMETER") history: List<HistoryEntity> = emptyList()) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(LEGACY_UNIQUE_WORK_NAME)
            wm.cancelUniqueWork("anyfilm_periodic_notif_check_v2")

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val intervalMinutes = Random.nextLong(15L, 31L)
            val request = PeriodicWorkRequestBuilder<RecommendationAndUpdateWorker>(intervalMinutes, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            wm.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )

            // Also arm AlarmManager fallback so 2-hour checks still fire when the app is closed / Doze-throttled
            val prefs = PreferencesManager(context)
            val now = System.currentTimeMillis()
            val lastSent = prefs.lastRecommendationNotificationTime
            val nextAlarmDelayMs = if (lastSent <= 0L) {
                REC_COOLDOWN_MS
            } else {
                val elapsed = (now - lastSent).coerceAtLeast(0L)
                (REC_COOLDOWN_MS - elapsed).coerceAtLeast(15L * 60 * 1000L)
            }
            NotificationAlarmReceiver.registerScreenReceiver(context)
            NotificationAlarmReceiver.scheduleNextAlarm(context, nextAlarmDelayMs)
        }

        fun enqueueImmediateCheck(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<RecommendationAndUpdateWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!AppNotificationHelper.hasNotificationPermission(applicationContext)) {
            return@withContext Result.success()
        }

        // Ensure DoH DNS and network clients are initialized when woken up in a cold background process
        try {
            AppDohDns.init(applicationContext)
            MxPlayerNetworkClient.init(applicationContext)
        } catch (_: Exception) {}

        val prefs = PreferencesManager(applicationContext)

        if (prefs.notificationsUpdateEnabled) {
            checkAndNotifyAppUpdate(prefs)
        }

        if (prefs.notificationsRecommendationsEnabled) {
            val now = System.currentTimeMillis()
            if (now - prefs.lastRecommendationNotificationTime >= (REC_COOLDOWN_MS - REC_JITTER_GRACE_MS)) {
                checkAndNotifyNewRelease(prefs)
            }
        }

        NotificationAlarmReceiver.scheduleNextAlarm(applicationContext)
        Result.success()
    }

    private fun checkAndNotifyAppUpdate(prefs: PreferencesManager) {
        try {
            val request = Request.Builder()
                .url("https://api.github.com/repos/maxido254/moviehouse-android/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "MovieHouse-Android")
                .build()
            val client = OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .build()
            val response = client.newCall(request).execute()
            val body = response.use { if (it.isSuccessful) it.body?.string() else null } ?: return
            val release = JSONObject(body)
            val versionName = release.optString("tag_name", "").removePrefix("v").trim()
            val changelog = release.optString("body", "").trim()
            val remoteVersionCode = Regex("""versionCode\\s*[:=]\\s*(\\d+)""")
                .find(changelog)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val assets = release.optJSONArray("assets") ?: return
            var downloadUrl = ""
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optString("name", "").endsWith(".apk", ignoreCase = true)) {
                    downloadUrl = asset.optString("browser_download_url", "").trim()
                    if (downloadUrl.isNotEmpty()) break
                }
            }
            if (versionName.isBlank() || downloadUrl.isBlank()) return

            val packageInfo = applicationContext.packageManager
                .getPackageInfo(applicationContext.packageName, 0)
            val currentVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode
            }
            val currentVersionName = packageInfo.versionName ?: "Unknown"
            val isNewer = remoteVersionCode > currentVersionCode ||
                isVersionGreater(versionName, currentVersionName)
            if (isNewer && remoteVersionCode > prefs.lastNotifiedUpdateVersionCode) {
                AppNotificationHelper.showAppUpdateNotification(
                    context = applicationContext,
                    versionName = versionName,
                    changelog = changelog.ifBlank { "A new MovieHouse release is available." }
                )
                prefs.lastNotifiedUpdateVersionCode = remoteVersionCode
            }
        } catch (e: Exception) {
            Log.w(TAG, "MovieHouse GitHub release check failed: ${e.message}")
        }
    }

    private fun isVersionGreater(remote: String, local: String): Boolean {
        if (remote.isEmpty() || local.isEmpty()) return false
        val rParts = remote.split(".").mapNotNull { it.filter { char -> char.isDigit() }.toIntOrNull() }
        val lParts = local.split(".").mapNotNull { it.filter { char -> char.isDigit() }.toIntOrNull() }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val rVal = rParts.getOrElse(i) { 0 }
            val lVal = lParts.getOrElse(i) { 0 }
            if (rVal > lVal) return true
            if (rVal < lVal) return false
        }
        return false
    }

    private suspend fun checkAndNotifyNewRelease(prefs: PreferencesManager) {
        try {
            val dao = MovieDatabase.getDatabase(applicationContext).movieDao()
            val history = dao.getAllHistoryDirect()
            val now = System.currentTimeMillis()
            val alreadyNotified = prefs.getNotifiedRecommendationIds()
            val watchedSubjectIds = history.map { it.subjectId.removePrefix("moviebox_") }.toSet()

            // 1. Primary (fast, works reliably in closed-app background): MovieBox push & notify-bar endpoints
            val pushItems = MovieBoxDirectSearchClient.fetchPushNotifications(applicationContext)
            for (push in pushItems) {
                if (push.messageId in alreadyNotified ||
                    push.subjectId in alreadyNotified ||
                    push.subjectId in watchedSubjectIds
                ) {
                    continue
                }
                AppNotificationHelper.showNewReleaseNotification(
                    context = applicationContext,
                    subjectId = push.subjectId,
                    title = push.title,
                    subtitle = push.desc.ifBlank { "Now streaming on MovieBox" },
                    posterUrl = push.posterUrl,
                    isTvShow = false,
                    provider = PreferencesManager.PROVIDER_MOVIEBOX
                )
                prefs.addNotifiedRecommendationId(push.messageId)
                prefs.addNotifiedRecommendationId(push.subjectId)
                prefs.lastRecommendationNotificationTime = now
                return
            }

            // 2. Fallback: TMDB + provider discovery
            val fourteenDaysMs = 14L * 24 * 60 * 60 * 1000
            val meaningfulHistory = history.filter { item ->
                item.totalTime <= 0L || (item.seeTime.toFloat() / item.totalTime.toFloat()) >= 0.10f
            }

            var animeScore = 0.0
            var tvScore = 0.0
            var movieScore = 0.0

            for (item in meaningfulHistory) {
                val completion = if (item.totalTime > 0L) (item.seeTime.toFloat() / item.totalTime.toFloat()) else 0.5f
                val completionWeight = if (completion >= 0.70f) 2.0 else 1.0
                val recencyWeight = if (now - item.timestamp <= fourteenDaysMs) 1.5 else 1.0
                val weight = completionWeight * recencyWeight

                when {
                    item.subjectId.startsWith("anifam_") -> animeScore += weight
                    item.isTvShow -> tvScore += weight
                    else -> movieScore += weight
                }
            }

            val preferAnime = animeScore > tvScore && animeScore > movieScore
            val preferTv = preferAnime || (tvScore > movieScore)

            // Extract top genres & language from up to 3 recent meaningful titles
            val genreCounts = mutableMapOf<Int, Int>()
            val langCounts = mutableMapOf<String, Int>()
            val distinctTitles = meaningfulHistory.distinctBy { it.subjectId }.take(3)
            for (item in distinctTitles) {
                val (genres, lang) = TmdbOttService.fetchTitleMetadata(item.name, item.isTvShow)
                for (g in genres) {
                    genreCounts[g] = (genreCounts[g] ?: 0) + 1
                }
                if (!lang.isNullOrBlank() && lang != "en") {
                    langCounts[lang] = (langCounts[lang] ?: 0) + 1
                }
            }

            val topGenres = genreCounts.entries.sortedByDescending { it.value }.map { it.key }.take(2)
            val topLang = langCounts.entries.maxByOrNull { it.value }?.key

            val candidates = TmdbOttService.discoverRecentReleases(
                isTv = preferTv,
                genreIds = topGenres,
                language = topLang,
                isAnime = preferAnime
            )
            if (candidates.isEmpty()) return

            val watchedNames = history.map { normalizeTitle(it.name) }.toSet()

            // Check top 12 TMDB candidates for actual streamable availability across providers
            for (candidate in candidates.take(12)) {
                val norm = normalizeTitle(candidate.name)
                if (norm.isBlank() || norm in watchedNames || candidate.id in alreadyNotified || norm in alreadyNotified) {
                    continue
                }

                val match = findAvailableProviderMatch(prefs, candidate, preferAnime)
                if (match != null) {
                    val (provider, matchedSubject) = match
                    val subtitle = buildString {
                        if (!candidate.rating.isNullOrBlank()) append("★ ${candidate.rating} • ")
                        append(
                            when (provider) {
                                PreferencesManager.PROVIDER_ANIFAM -> "New Anime on AniFam"
                                PreferencesManager.PROVIDER_CASTLE -> "Now streaming on Castle"
                                PreferencesManager.PROVIDER_MXPLAYER -> "Now streaming on MX Player"
                                else -> "Now streaming on MovieBox"
                            }
                        )
                    }
                    AppNotificationHelper.showNewReleaseNotification(
                        context = applicationContext,
                        subjectId = matchedSubject.id,
                        title = candidate.name,
                        subtitle = subtitle,
                        posterUrl = candidate.poster.ifBlank { matchedSubject.poster },
                        isTvShow = candidate.isTvShow,
                        provider = provider
                    )
                    prefs.addNotifiedRecommendationId(candidate.id)
                    prefs.addNotifiedRecommendationId(norm)
                    prefs.lastRecommendationNotificationTime = now
                    break
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Background recommendation check failed: ${e.message}")
        }
    }

    private suspend fun findAvailableProviderMatch(
        prefs: PreferencesManager,
        candidate: MovieSubject,
        preferAnime: Boolean
    ): Pair<String, MovieSubject>? {
        val isIndia = try {
            com.example.util.GeoLocationDetector.detectCountryIso(applicationContext).equals("IN", ignoreCase = true)
        } catch (_: Exception) {
            true
        }
        val baseOrder = if (preferAnime) {
            listOf(PreferencesManager.PROVIDER_ANIFAM, PreferencesManager.PROVIDER_MOVIEBOX, PreferencesManager.PROVIDER_CASTLE, PreferencesManager.PROVIDER_MXPLAYER)
        } else {
            listOf(PreferencesManager.PROVIDER_MOVIEBOX, PreferencesManager.PROVIDER_CASTLE, PreferencesManager.PROVIDER_MXPLAYER, PreferencesManager.PROVIDER_ANIFAM)
        }
        val providerOrder = if (isIndia) baseOrder else baseOrder.filter { it != PreferencesManager.PROVIDER_MXPLAYER }

        val normTarget = normalizeTitle(candidate.name)

        for (provider in providerOrder) {
            try {
                when (provider) {
                    PreferencesManager.PROVIDER_MOVIEBOX -> {
                        val mbMatch = MovieBoxDirectSearchClient.searchFirstMatch(
                            context = applicationContext,
                            query = candidate.name,
                            isTvShow = candidate.isTvShow
                        )
                        if (mbMatch != null) return Pair(PreferencesManager.PROVIDER_MOVIEBOX, mbMatch)
                    }
                    PreferencesManager.PROVIDER_CASTLE -> {
                        val castleResults = CastleNetworkClient.search(candidate.name, 1)
                        val matched = castleResults.firstOrNull {
                            val n = normalizeTitle(it.name)
                            n == normTarget || n.contains(normTarget) || normTarget.contains(n)
                        }
                        if (matched != null) return Pair(PreferencesManager.PROVIDER_CASTLE, matched)
                    }
                    PreferencesManager.PROVIDER_MXPLAYER -> {
                        val mxResults = MxPlayerNetworkClient.search(candidate.name)
                        val matched = mxResults.firstOrNull {
                            val n = normalizeTitle(it.name)
                            n == normTarget || n.contains(normTarget) || normTarget.contains(n)
                        }
                        if (matched != null) return Pair(PreferencesManager.PROVIDER_MXPLAYER, matched)
                    }
                    PreferencesManager.PROVIDER_ANIFAM -> {
                        if (!preferAnime && !candidate.isTvShow) continue
                        val resp = AniFamRetrofitClient.getApi(prefs).search(candidate.name, 1)
                        val matchedItem = resp.data.firstOrNull { item ->
                            val itemTitle = item.title ?: item.name ?: ""
                            val n = normalizeTitle(itemTitle)
                            n.isNotEmpty() && (n == normTarget || n.contains(normTarget) || normTarget.contains(n))
                        }
                        if (matchedItem != null) {
                            return Pair(
                                PreferencesManager.PROVIDER_ANIFAM,
                                MovieSubject(
                                    id = "anifam_${matchedItem.id}",
                                    name = matchedItem.title ?: matchedItem.name ?: candidate.name,
                                    poster = matchedItem.poster ?: "",
                                    isTvShow = true
                                )
                            )
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun normalizeTitle(title: String): String {
        return title.lowercase().replace(Regex("[^a-z0-9]"), "")
    }
}
