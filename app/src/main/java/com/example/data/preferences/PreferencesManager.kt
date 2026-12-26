package com.example.data.preferences

import android.content.Context
import android.content.SharedPreferences

class PreferencesManager(context: Context) {
    val context: Context = context.applicationContext
    private val prefs: SharedPreferences = context.getSharedPreferences("moviebox_prefs", Context.MODE_PRIVATE)

    companion object {
        const val PROVIDER_MOVIEBOX = "moviebox"
        const val PROVIDER_ANIFAM = "anifam"
        const val PROVIDER_CASTLE = "castle"
        const val PROVIDER_MXPLAYER = "mxplayer"
        const val PROVIDER_MUSIC = "music"
        const val KEY_ACTIVE_PROVIDER = "active_provider"
        const val KEY_SP_CODE = "sp_code"
        const val KEY_LOCAL_ISO = "custom_local_iso"
        const val KEY_LOCAL_COUNTRY = "custom_local_country"
        const val KEY_COUNTRY_CODE = "custom_country_code"
        const val KEY_IS_DEVELOPER = "is_developer"
        const val KEY_MOCK_HOST = "mock_host_key"
        const val KEY_SESSION_ID_COOKIE = "session_id_cookie"
        const val KEY_USER_MANUALLY_SET_LOCATION = "user_manually_set_location"
        const val KEY_ANIFAM_AUTH_TOKEN = "anifam_auth_token"
        const val KEY_ANIFAM_USER_INFO = "anifam_user_info"
        const val KEY_CASTLE_AUTH_TOKEN = "castle_auth_token"
        const val KEY_CASTLE_USER_ID = "castle_user_id"
        const val KEY_CASTLE_USER_INFO = "castle_user_info"
        const val KEY_NOTIF_UPDATES_ENABLED = "notif_updates_enabled"
        const val KEY_NOTIF_RECS_ENABLED = "notif_recs_enabled"
        const val KEY_LAST_NOTIFIED_UPDATE_CODE = "last_notified_update_code"
        const val KEY_LAST_REC_NOTIF_TIME = "last_rec_notif_time"
        const val KEY_NOTIFIED_REC_IDS = "notified_rec_ids"
        const val KEY_WELCOME_NOTIF_SENT = "welcome_notif_sent"
        const val KEY_MX_GEO_WARNING_SHOWN = "mx_geo_warning_shown"
        const val KEY_DOH_PROVIDER = "doh_provider"
        const val KEY_DOH_CUSTOM_URL = "doh_custom_url"
        const val DOH_OFF = "off"
        const val DOH_CLOUDFLARE = "cloudflare"
        const val DOH_GOOGLE = "google"
        const val DOH_ADGUARD = "adguard"
        const val DOH_QUAD9 = "quad9"
        const val DOH_CUSTOM = "custom"
    }

    var dohProvider: String
        get() = prefs.getString(KEY_DOH_PROVIDER, DOH_CLOUDFLARE) ?: DOH_CLOUDFLARE
        set(value) = prefs.edit().putString(KEY_DOH_PROVIDER, value).apply()

    var dohCustomUrl: String
        get() = prefs.getString(KEY_DOH_CUSTOM_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DOH_CUSTOM_URL, value.trim()).apply()

    var mxGeoWarningShown: Boolean
        get() = prefs.getBoolean(KEY_MX_GEO_WARNING_SHOWN, false)
        set(value) = prefs.edit().putBoolean(KEY_MX_GEO_WARNING_SHOWN, value).apply()

    var welcomeNotificationSent: Boolean
        get() = prefs.getBoolean(KEY_WELCOME_NOTIF_SENT, false)
        set(value) = prefs.edit().putBoolean(KEY_WELCOME_NOTIF_SENT, value).apply()

    var notificationsUpdateEnabled: Boolean
        get() = prefs.getBoolean(KEY_NOTIF_UPDATES_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIF_UPDATES_ENABLED, value).apply()

    var notificationsRecommendationsEnabled: Boolean
        get() = prefs.getBoolean(KEY_NOTIF_RECS_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIF_RECS_ENABLED, value).apply()

    var lastNotifiedUpdateVersionCode: Int
        get() = prefs.getInt(KEY_LAST_NOTIFIED_UPDATE_CODE, 0)
        set(value) = prefs.edit().putInt(KEY_LAST_NOTIFIED_UPDATE_CODE, value).apply()

    var lastRecommendationNotificationTime: Long
        get() = prefs.getLong(KEY_LAST_REC_NOTIF_TIME, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_REC_NOTIF_TIME, value).apply()

    fun getNotifiedRecommendationIds(): Set<String> {
        return prefs.getStringSet(KEY_NOTIFIED_REC_IDS, emptySet()) ?: emptySet()
    }

    fun addNotifiedRecommendationId(id: String) {
        val updated = getNotifiedRecommendationIds().toMutableSet()
        updated.add(id)
        if (updated.size > 200) {
            val trimmed = updated.drop(updated.size - 200).toSet()
            prefs.edit().putStringSet(KEY_NOTIFIED_REC_IDS, trimmed).apply()
        } else {
            prefs.edit().putStringSet(KEY_NOTIFIED_REC_IDS, updated).apply()
        }
    }

    // MovieHouse now has one catalogue source. Force old saved selections to MovieBox.
    var activeProvider: String
        get() {
            val saved = prefs.getString(KEY_ACTIVE_PROVIDER, PROVIDER_MOVIEBOX)
            if (saved != PROVIDER_MOVIEBOX) {
                prefs.edit().putString(KEY_ACTIVE_PROVIDER, PROVIDER_MOVIEBOX).apply()
            }
            return PROVIDER_MOVIEBOX
        }
        set(value) {
            prefs.edit().putString(KEY_ACTIVE_PROVIDER, PROVIDER_MOVIEBOX).apply()
        }

    val isAniFam: Boolean
        get() = activeProvider == PROVIDER_ANIFAM

    val isCastle: Boolean
        get() = activeProvider == PROVIDER_CASTLE

    val isMxPlayer: Boolean
        get() = activeProvider == PROVIDER_MXPLAYER

    val isMusic: Boolean
        get() = activeProvider == PROVIDER_MUSIC

    fun getActiveCategories(provider: String = activeProvider): String? {
        val key = "active_categories_$provider"
        return prefs.getString(key, null) ?: if (provider == PROVIDER_MOVIEBOX) prefs.getString("active_categories", null) else null
    }

    fun setActiveCategories(categories: String?, provider: String = activeProvider) {
        val key = "active_categories_$provider"
        prefs.edit().putString(key, categories).apply()
        if (provider == PROVIDER_MOVIEBOX) {
            prefs.edit().putString("active_categories", categories).apply()
        }
    }

    var anifamAuthToken: String?
        get() = prefs.getString(KEY_ANIFAM_AUTH_TOKEN, null)
        set(value) = prefs.edit().putString(KEY_ANIFAM_AUTH_TOKEN, value).apply()

    var anifamUserInfoJson: String?
        get() = prefs.getString(KEY_ANIFAM_USER_INFO, null)
        set(value) = prefs.edit().putString(KEY_ANIFAM_USER_INFO, value).apply()

    var castleAuthToken: String?
        get() = prefs.getString(KEY_CASTLE_AUTH_TOKEN, null)
        set(value) = prefs.edit().putString(KEY_CASTLE_AUTH_TOKEN, value).apply()

    var castleUserId: String?
        get() = prefs.getString(KEY_CASTLE_USER_ID, null)
        set(value) = prefs.edit().putString(KEY_CASTLE_USER_ID, value).apply()

    var castleUserInfoJson: String?
        get() = prefs.getString(KEY_CASTLE_USER_INFO, null)
        set(value) = prefs.edit().putString(KEY_CASTLE_USER_INFO, value).apply()

    var spCode: String
        get() = prefs.getString(KEY_SP_CODE, "40401") ?: "40401"
        set(value) = prefs.edit().putString(KEY_SP_CODE, value).apply()

    var localIso: String
        get() = prefs.getString(KEY_LOCAL_ISO, "in") ?: "in"
        set(value) = prefs.edit().putString(KEY_LOCAL_ISO, value).apply()

    var localCountry: String
        get() = prefs.getString(KEY_LOCAL_COUNTRY, "India") ?: "India"
        set(value) = prefs.edit().putString(KEY_LOCAL_COUNTRY, value).apply()
        
    var activeCategories: String?
        get() = getActiveCategories()
        set(value) = setActiveCategories(value)

    var countryCode: String
        get() = prefs.getString(KEY_COUNTRY_CODE, "91") ?: "91"
        set(value) = prefs.edit().putString(KEY_COUNTRY_CODE, value).apply()

    var isDeveloper: Boolean
        get() = prefs.getBoolean(KEY_IS_DEVELOPER, true)
        set(value) = prefs.edit().putBoolean(KEY_IS_DEVELOPER, value).apply()

    var hasUserManuallySetLocation: Boolean
        get() = prefs.getBoolean(KEY_USER_MANUALLY_SET_LOCATION, false)
        set(value) = prefs.edit().putBoolean(KEY_USER_MANUALLY_SET_LOCATION, value).apply()

    var mockHost: String
        get() {
            val saved = prefs.getString(KEY_MOCK_HOST, "http://127.0.0.1:3000") ?: "http://127.0.0.1:3000"
            return if (saved.contains("asia-southeast1.run.app") || saved.contains("ais-dev-") || saved.isEmpty()) {
                "http://127.0.0.1:3000"
            } else {
                saved
            }
        }
        set(value) = prefs.edit().putString(KEY_MOCK_HOST, value).apply()

    var sessionIdCookie: String
        get() = prefs.getString(KEY_SESSION_ID_COOKIE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SESSION_ID_COOKIE, value).apply()

    var defaultStreamQuality: String
        get() = prefs.getString("default_stream_quality", "1080p") ?: "1080p"
        set(value) = prefs.edit().putString("default_stream_quality", value).apply()

    var defaultDownloadQuality: String
        get() = prefs.getString("default_download_quality", "Highest") ?: "Highest"
        set(value) = prefs.edit().putString("default_download_quality", value).apply()

    var maxParallelDownloads: Int
        get() = prefs.getInt("max_parallel_downloads", 3)
        set(value) = prefs.edit().putInt("max_parallel_downloads", value).apply()

    var maxConcurrentConnections: Int
        get() = prefs.getInt("max_concurrent_connections", 10)
        set(value) = prefs.edit().putInt("max_concurrent_connections", value).apply()

    var downloadStorageMode: String
        get() = prefs.getString("download_storage_mode", "internal") ?: "internal"
        set(value) = prefs.edit().putString("download_storage_mode", value).apply()

    var downloadStorageAccessAsked: Boolean
        get() = prefs.getBoolean("download_storage_access_asked", false)
        set(value) = prefs.edit().putBoolean("download_storage_access_asked", value).apply()

    var skipIntroEnabled: Boolean
        get() = prefs.getBoolean("player_skip_intro_enabled", true)
        set(value) = prefs.edit().putBoolean("player_skip_intro_enabled", value).apply()

    var nextEpisodeTimingMode: String
        get() = prefs.getString("player_next_ep_timing_mode", "ending_5m") ?: "ending_5m"
        set(value) = prefs.edit().putString("player_next_ep_timing_mode", value).apply()

    var nextEpisodeCustomMinutes: Int
        get() = prefs.getInt("player_next_ep_custom_minutes", 5)
        set(value) = prefs.edit().putInt("player_next_ep_custom_minutes", value).apply()

    var premiumUnlockTimestamp: Long
        get() = prefs.getLong("premium_unlock_timestamp", 0L)
        set(value) = prefs.edit().putLong("premium_unlock_timestamp", value).apply()

    fun isPremiumUnlocked(durationHours: Int = 12): Boolean {
        val elapsed = System.currentTimeMillis() - premiumUnlockTimestamp
        return elapsed < (durationHours * 3600 * 1000L)
    }

    fun unlockPremium() {
        premiumUnlockTimestamp = System.currentTimeMillis()
    }

    fun getRemainingUnlockTimeFormatted(durationHours: Int = 12): String {
        val elapsed = System.currentTimeMillis() - premiumUnlockTimestamp
        val totalMs = durationHours * 3600 * 1000L
        val remainingMs = totalMs - elapsed
        if (remainingMs <= 0) return "Expired"
        val hours = remainingMs / (3600 * 1000L)
        val mins = (remainingMs % (3600 * 1000L)) / (60 * 1000L)
        return if (hours > 0) "${hours}h ${mins}m left" else "${mins}m left"
    }

    fun getDeletedAniFamAnimeIds(): MutableSet<String> {
        return prefs.getStringSet("anifam_deleted_history_anime_ids", emptySet())?.toMutableSet() ?: mutableSetOf()
    }

    fun addDeletedAniFamAnimeId(animeId: String) {
        val current = getDeletedAniFamAnimeIds()
        current.add(animeId)
        prefs.edit().putStringSet("anifam_deleted_history_anime_ids", current).apply()
    }

    fun removeDeletedAniFamAnimeId(animeId: String) {
        val current = getDeletedAniFamAnimeIds()
        if (current.remove(animeId)) {
            prefs.edit().putStringSet("anifam_deleted_history_anime_ids", current).apply()
        }
    }

    fun clearDeveloperBypass() {
        prefs.edit()
            .remove(KEY_SP_CODE)
            .remove(KEY_LOCAL_ISO)
            .remove(KEY_LOCAL_COUNTRY)
            .remove(KEY_COUNTRY_CODE)
            .putBoolean(KEY_IS_DEVELOPER, false)
            .apply()
    }

    fun applyDeveloperBypass() {
        val editor = prefs.edit().putBoolean(KEY_IS_DEVELOPER, true)
        if (!prefs.contains(KEY_SP_CODE)) {
            editor.putString(KEY_SP_CODE, "40401")
        }
        if (!prefs.contains(KEY_LOCAL_ISO)) {
            editor.putString(KEY_LOCAL_ISO, "in")
        }
        if (!prefs.contains(KEY_LOCAL_COUNTRY)) {
            editor.putString(KEY_LOCAL_COUNTRY, "India")
        }
        if (!prefs.contains(KEY_COUNTRY_CODE)) {
            editor.putString(KEY_COUNTRY_CODE, "91")
        }
        editor.apply()
    }
}
