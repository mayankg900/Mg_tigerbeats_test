package com.example.cinema

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class NetworkBoostMode(
    val id: String,
    val label: String,
    val shortBadge: String,
    val description: String
) {
    TURBO_FAST(
        id = "turbo_fast",
        label = "Turbo Start",
        shortBadge = "TURBO",
        description = "Fastest 600 ms video start with HTTP/2 pooling & DNS cache"
    ),
    AUTO_ADAPTIVE(
        id = "auto_adaptive",
        label = "Auto Smart",
        shortBadge = "AUTO",
        description = "Adapts buffering automatically between Wi-Fi and mobile data"
    ),
    ANTI_BUFFER_DATA(
        id = "anti_buffer_data",
        label = "Smooth Data",
        shortBadge = "SMOOTH",
        description = "Deeper 30–90 s cushion + 720p cap for spotty mobile data"
    );

    companion object {
        fun fromId(id: String?): NetworkBoostMode =
            entries.firstOrNull { it.id == id } ?: AUTO_ADAPTIVE
    }
}

data class NetworkBoostSnapshot(
    val mode: NetworkBoostMode = NetworkBoostMode.AUTO_ADAPTIVE,
    val linkLabel: String = "Checking…",
    val isMetered: Boolean = false,
    val isConnected: Boolean = true,
    val estimatedDownstreamMbps: Int = 0,
    val lastLatencyMs: Int? = null,
    val isTestingLatency: Boolean = false,
    val cachedDnsHosts: Int = 0
)

/**
 * Software-level streaming network optimizer for Liquid Cinema & Studio downloads.
 *
 * Optimizations applied honestly within Android OS boundaries:
 * - In-memory TTL DNS cache (5 min) with IPv4-first ordering and stale fallback
 *   to cut 50–250 ms of repeated lookup lag during HLS/DASH segment switching.
 * - Shared HTTP/2 + HTTP/1.1 connection pool (12 keep-alive sockets, 5-min TTL).
 * - Automatic connection retry & mobile-data-safe timeouts.
 * - Tuned Media3 DefaultLoadControl buffer profiles for fast start vs. weak mobile data.
 *
 * Note: Apps cannot physically boost carrier cellular tower signal or RF coverage.
 */
@OptIn(UnstableApi::class)
object CinemaNetworkBooster {
    private const val PREFS_NAME = "tigerbeats_network_prefs"
    private const val KEY_BOOST_MODE = "network_boost_mode"
    private const val DNS_TTL_MS = 5 * 60_000L

    private data class DnsEntry(val addresses: List<InetAddress>, val savedAtMs: Long)

    private val dnsCache = ConcurrentHashMap<String, DnsEntry>()

    private val smartDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val key = hostname.lowercase()
            val now = SystemClock.elapsedRealtime()
            val cached = dnsCache[key]
            if (cached != null && now - cached.savedAtMs < DNS_TTL_MS && cached.addresses.isNotEmpty()) {
                return cached.addresses
            }
            return try {
                val resolved = Dns.SYSTEM.lookup(hostname)
                // Prefer IPv4 first on networks where IPv6 routes stall intermittently
                val sorted = resolved.sortedBy { if (it is Inet4Address) 0 else 1 }
                if (sorted.isNotEmpty()) {
                    dnsCache[key] = DnsEntry(sorted, now)
                    _snapshot.update { it.copy(cachedDnsHosts = dnsCache.size) }
                }
                sorted
            } catch (e: Exception) {
                if (cached != null && cached.addresses.isNotEmpty()) {
                    cached.addresses
                } else {
                    throw e
                }
            }
        }
    }

    /** High-throughput shared OkHttpClient for ExoPlayer streaming and web video extraction. */
    val streamingClient: OkHttpClient = OkHttpClient.Builder()
        .dns(smartDns)
        .connectionPool(ConnectionPool(12, 5, TimeUnit.MINUTES))
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 48
                maxRequestsPerHost = 12
            }
        )
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val _snapshot = MutableStateFlow(NetworkBoostSnapshot())
    val snapshot: StateFlow<NetworkBoostSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context): NetworkBoostMode {
        val app = context.applicationContext
        if (!loaded) {
            val savedId = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_BOOST_MODE, NetworkBoostMode.AUTO_ADAPTIVE.id)
            val mode = NetworkBoostMode.fromId(savedId)
            _snapshot.update { it.copy(mode = mode) }
            loaded = true
        }
        refreshLinkStatus(app)
        return _snapshot.value.mode
    }

    fun setMode(context: Context, mode: NetworkBoostMode) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_BOOST_MODE, mode.id)
            .apply()
        loaded = true
        _snapshot.update { it.copy(mode = mode) }
        refreshLinkStatus(app)
    }

    fun refreshLinkStatus(context: Context) {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            _snapshot.update { it.copy(linkLabel = "Unknown", isConnected = false) }
            return
        }
        val active = cm.activeNetwork
        val caps = active?.let { cm.getNetworkCapabilities(it) }
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            _snapshot.update {
                it.copy(
                    linkLabel = "Offline",
                    isConnected = false,
                    isMetered = false,
                    estimatedDownstreamMbps = 0
                )
            }
            return
        }
        val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val isCell = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        val isEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val downMbps = (caps.linkDownstreamBandwidthKbps / 1000).coerceAtLeast(0)
        val metered = cm.isActiveNetworkMetered || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val label = when {
            isWifi -> "Wi-Fi"
            isEth -> "Ethernet"
            isCell && downMbps >= 20 -> "5G/4G+"
            isCell -> "Mobile Data"
            else -> "Online"
        }
        _snapshot.update {
            it.copy(
                linkLabel = label,
                isConnected = true,
                isMetered = metered,
                estimatedDownstreamMbps = downMbps,
                cachedDnsHosts = dnsCache.size
            )
        }
    }

    /** Builds a Media3 DefaultLoadControl tuned to the active boost mode and live connection type. */
    fun buildLoadControl(context: Context): DefaultLoadControl {
        val mode = ensureLoaded(context)
        val snap = _snapshot.value
        val useSmoothMobile = when (mode) {
            NetworkBoostMode.ANTI_BUFFER_DATA -> true
            NetworkBoostMode.TURBO_FAST -> false
            NetworkBoostMode.AUTO_ADAPTIVE -> snap.isMetered || (snap.estimatedDownstreamMbps in 1..8)
        }

        val (minBuf, maxBuf, startBuf, rebufferBuf) = when {
            mode == NetworkBoostMode.TURBO_FAST -> listOf(15_000, 60_000, 600, 1_500)
            useSmoothMobile -> listOf(30_000, 90_000, 1_500, 3_500)
            else -> listOf(20_000, 50_000, 900, 2_000)
        }

        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(minBuf, maxBuf, startBuf, rebufferBuf)
            .setBackBuffer(10_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
    }

    /** Returns true when adaptive 720p cap should apply to save data and stop stalling. */
    fun shouldCapMobileResolution(context: Context): Boolean {
        val mode = ensureLoaded(context)
        val snap = _snapshot.value
        return mode == NetworkBoostMode.ANTI_BUFFER_DATA && snap.isMetered
    }

    /** Clears DNS cache if the user switches networks or requests a fresh connection probe. */
    fun clearDnsCache() {
        dnsCache.clear()
        _snapshot.update { it.copy(cachedDnsHosts = 0) }
    }

    /** Measures actual HTTP/TLS round-trip latency in milliseconds against a lightweight 204 probe. */
    suspend fun measureLatencyMs(context: Context): Int? = withContext(Dispatchers.IO) {
        refreshLinkStatus(context)
        _snapshot.update { it.copy(isTestingLatency = true) }
        val rtt = try {
            val req = Request.Builder()
                .url("https://www.google.com/generate_204")
                .head()
                .header("Cache-Control", "no-cache")
                .build()
            val start = SystemClock.elapsedRealtime()
            streamingClient.newCall(req).execute().use { resp ->
                if (resp.code in 200..399) {
                    (SystemClock.elapsedRealtime() - start).toInt().coerceAtLeast(1)
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
        _snapshot.update {
            it.copy(
                lastLatencyMs = rtt,
                isTestingLatency = false,
                cachedDnsHosts = dnsCache.size
            )
        }
        rtt
    }
}
