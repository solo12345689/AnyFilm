package com.example.data.network

import android.content.Context
import android.util.Log
import com.example.data.preferences.PreferencesManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.File
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

enum class DohProviderOption(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val url: String,
    val bootstrapIps: List<String>
) {
    OFF(
        id = PreferencesManager.DOH_OFF,
        displayName = "Off (System DNS)",
        subtitle = "Use device/ISP default DNS",
        url = "",
        bootstrapIps = emptyList()
    ),
    CLOUDFLARE(
        id = PreferencesManager.DOH_CLOUDFLARE,
        displayName = "Cloudflare (1.1.1.1)",
        subtitle = "Fast & privacy-focused",
        url = "https://1.1.1.1/dns-query",
        bootstrapIps = listOf("1.1.1.1", "1.0.0.1")
    ),
    GOOGLE(
        id = PreferencesManager.DOH_GOOGLE,
        displayName = "Google (8.8.8.8)",
        subtitle = "Reliable global public DNS",
        url = "https://dns.google/dns-query",
        bootstrapIps = listOf("8.8.8.8", "8.8.4.4")
    ),
    ADGUARD(
        id = PreferencesManager.DOH_ADGUARD,
        displayName = "AdGuard DNS",
        subtitle = "Encrypted DNS with ad blocking",
        url = "https://dns.adguard-dns.com/dns-query",
        bootstrapIps = listOf("94.140.14.14", "94.140.15.15")
    ),
    QUAD9(
        id = PreferencesManager.DOH_QUAD9,
        displayName = "Quad9 (9.9.9.9)",
        subtitle = "Security & malware blocking",
        url = "https://dns.quad9.net/dns-query",
        bootstrapIps = listOf("9.9.9.9", "149.112.112.112")
    ),
    CUSTOM(
        id = PreferencesManager.DOH_CUSTOM,
        displayName = "Custom DoH",
        subtitle = "Enter your own DNS-over-HTTPS URL",
        url = "",
        bootstrapIps = emptyList()
    );

    companion object {
        fun fromId(id: String?): DohProviderOption {
            return entries.firstOrNull { it.id == id } ?: OFF
        }
    }
}

/**
 * Shared OkHttp Dns implementation supporting DNS-over-HTTPS (DoH) with
 * bootstrap IPs, disk cache, connection-pool eviction on switch, and
 * automatic System DNS fallback for local/private hosts or transient errors.
 */
object AppDohDns : Dns {
    private const val TAG = "AppDohDns"

    @Volatile
    private var cacheDir: File? = null

    @Volatile
    private var activeProvider: DohProviderOption = DohProviderOption.CLOUDFLARE

    @Volatile
    private var customUrl: String = ""

    @Volatile
    private var cachedDoh: DnsOverHttps? = null

    @Volatile
    private var lastConfigKey: String = ""

    private val registeredPools = CopyOnWriteArrayList<ConnectionPool>()

    fun init(context: Context) {
        if (cacheDir == null) {
            cacheDir = File(context.applicationContext.cacheDir, "dns_cache")
        }
        reload(PreferencesManager(context.applicationContext))
    }

    fun reload(prefs: PreferencesManager) {
        val nextProvider = DohProviderOption.fromId(prefs.dohProvider)
        val nextCustom = prefs.dohCustomUrl.trim()
        val changed = nextProvider != activeProvider || nextCustom != customUrl
        activeProvider = nextProvider
        customUrl = nextCustom
        if (changed) {
            synchronized(this) {
                cachedDoh = null
                lastConfigKey = ""
            }
            registeredPools.forEach { pool ->
                try {
                    pool.evictAll()
                } catch (_: Exception) {}
            }
            Log.i(TAG, "DoH updated: ${nextProvider.displayName}")
        }
    }

    fun registerConnectionPool(pool: ConnectionPool): ConnectionPool {
        registeredPools.addIfAbsent(pool)
        return pool
    }

    @Synchronized
    private fun getActiveDoh(): DnsOverHttps? {
        val provider = activeProvider
        if (provider == DohProviderOption.OFF) return null

        val targetUrl = if (provider == DohProviderOption.CUSTOM) {
            customUrl.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return null
        } else {
            provider.url
        }

        val configKey = "${provider.id}_$targetUrl"
        cachedDoh?.let { existing ->
            if (lastConfigKey == configKey) return existing
        }

        return try {
            val dir = cacheDir ?: return null
            if (!dir.exists()) dir.mkdirs()
            val dnsCache = Cache(dir, 5L * 1024 * 1024)
            val bootstrapClient = OkHttpClient.Builder()
                .cache(dnsCache)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()

            val builder = DnsOverHttps.Builder()
                .client(bootstrapClient)
                .url(targetUrl.toHttpUrl())

            if (provider != DohProviderOption.CUSTOM && provider.bootstrapIps.isNotEmpty()) {
                builder.bootstrapDnsHosts(provider.bootstrapIps.map { InetAddress.getByName(it) })
            }

            val doh = builder.build()
            cachedDoh = doh
            lastConfigKey = configKey
            doh
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize DoH ($targetUrl): ${e.message}")
            null
        }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val trimmed = hostname.trim()
        if (isIpOrLocalHost(trimmed)) {
            return Dns.SYSTEM.lookup(hostname)
        }

        val doh = getActiveDoh() ?: return Dns.SYSTEM.lookup(hostname)

        return try {
            doh.lookup(hostname)
        } catch (e: Exception) {
            // A second identical DoH lookup only repeats the same network delay.
            // Preserve authoritative NXDOMAIN responses, but immediately fall
            // back to Android's configured DNS for transient DoH/network failures.
            if (e is UnknownHostException && e.message?.contains("NXDOMAIN", ignoreCase = true) == true) {
                throw e
            }
            Log.w(TAG, "DoH lookup failed for $trimmed; falling back to system DNS", e)
            Dns.SYSTEM.lookup(hostname)
        }
    }

    private fun isIpOrLocalHost(host: String): Boolean {
        if (host.isEmpty()) return true
        val lower = host.lowercase()
        if (lower == "localhost" || lower.endsWith(".local") || !lower.contains('.')) return true
        if (lower.contains(':') || lower.all { it.isDigit() || it == '.' }) return true
        return false
    }

    /**
     * Benchmarks System DNS and all DoH providers concurrently from the user's network.
     * Returns a map of providerId -> latency in ms (null if unreachable/failed).
     */
    suspend fun benchmarkProviders(customUrlInput: String = ""): Map<String, Long?> = withContext(Dispatchers.IO) {
        val testHost = "image.tmdb.org"
        val results = DohProviderOption.entries.map { option ->
            async {
                val latency: Long? = try {
                    when (option) {
                        DohProviderOption.OFF -> {
                            val start = System.nanoTime()
                            val res = Dns.SYSTEM.lookup(testHost)
                            if (res.isEmpty()) null else ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
                        }
                        DohProviderOption.CUSTOM -> {
                            val trimmed = customUrlInput.trim()
                            if (!trimmed.startsWith("https://", ignoreCase = true)) {
                                null
                            } else {
                                benchmarkSingleDoh(trimmed, emptyList(), testHost)
                            }
                        }
                        else -> benchmarkSingleDoh(option.url, option.bootstrapIps, testHost)
                    }
                } catch (_: Exception) {
                    null
                }
                option.id to latency
            }
        }.awaitAll()
        results.toMap()
    }

    private fun benchmarkSingleDoh(url: String, bootstrapIps: List<String>, host: String): Long? {
        val testClient = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
        val builder = DnsOverHttps.Builder()
            .client(testClient)
            .url(url.toHttpUrl())
        if (bootstrapIps.isNotEmpty()) {
            builder.bootstrapDnsHosts(bootstrapIps.map { InetAddress.getByName(it) })
        }
        val doh = builder.build()
        // Warm up TLS/HTTP2 connection, then time actual DNS query
        doh.lookup("example.com")
        val start = System.nanoTime()
        val res = doh.lookup(host)
        if (res.isEmpty()) return null
        return ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
    }
}
