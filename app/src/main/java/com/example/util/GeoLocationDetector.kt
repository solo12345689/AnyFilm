package com.example.util

import android.content.Context
import android.telephony.TelephonyManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

object GeoLocationDetector {
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    suspend fun detectCountryIso(context: Context): String = withContext(Dispatchers.IO) {
        // 1. Try Cloudflare cdn-cgi/trace (Ultra-fast worldwide edge response)
        try {
            val req = Request.Builder()
                .url("https://cloudflare.com/cdn-cgi/trace")
                .header("User-Agent", "Mozilla/5.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val locLine = body.lineSequence().firstOrNull { it.startsWith("loc=") }
                    val iso = locLine?.substringAfter("loc=")?.trim()?.uppercase()
                    if (!iso.isNullOrEmpty() && iso.length == 2 && iso != "XX") {
                        return@withContext iso
                    }
                }
            }
        } catch (_: Exception) {}

        // 2. Try Country.is API fallback
        try {
            val req = Request.Builder()
                .url("https://api.country.is")
                .header("User-Agent", "Mozilla/5.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val iso = Regex("\"country\"\\s*:\\s*\"([A-Za-z]{2})\"").find(body)?.groupValues?.get(1)
                    if (!iso.isNullOrEmpty()) {
                        return@withContext iso.uppercase()
                    }
                }
            }
        } catch (_: Exception) {}

        // 3. Fallback to SIM / TelephonyManager
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            val simIso = tm?.networkCountryIso?.takeIf { it.isNotEmpty() }
                ?: tm?.simCountryIso?.takeIf { it.isNotEmpty() }
            if (!simIso.isNullOrEmpty() && simIso.length == 2) {
                return@withContext simIso.uppercase()
            }
        } catch (_: Exception) {}

        // 4. Default fallback to device Locale
        try {
            val loc = Locale.getDefault().country
            if (!loc.isNullOrEmpty() && loc.length == 2) {
                return@withContext loc.uppercase()
            }
        } catch (_: Exception) {}

        "IN"
    }
}
