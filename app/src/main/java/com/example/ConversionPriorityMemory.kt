package com.example

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Automatic backend-only compatibility memory for on-device media conversion.
 *
 * Whenever a specific FFmpeg command/encoder set, HD mux strategy, yt-dlp client plan,
 * InnerTube client profile, or top-level online engine succeeds on this device, it is
 * automatically persisted and tried FIRST on subsequent conversions — with zero user
 * configuration required.
 *
 * If a previously preferred strategy later fails, it is automatically demoted behind
 * the next compatible candidate so the pipeline never gets stuck on a stale strategy.
 */
object ConversionPriorityMemory {

    private const val TAG = "ConvPriorityMemory"
    private const val PREFS_NAME = "tigerbeats_conversion_priority_v1"
    private const val KEY_ORDER_PREFIX = "order_"
    private const val KEY_FAILS_PREFIX = "fails_"
    private const val MAX_REMEMBERED_PER_BUCKET = 12

    // FFmpeg audio transcode strategy buckets (per output format)
    const val BUCKET_FFMPEG_MP3 = "ffmpeg_mp3"
    const val BUCKET_FFMPEG_M4A = "ffmpeg_m4a"
    const val BUCKET_FFMPEG_WAV = "ffmpeg_wav"
    const val BUCKET_FFMPEG_FLAC = "ffmpeg_flac"
    const val BUCKET_FFMPEG_OPUS = "ffmpeg_opus"

    // FFmpeg video MP4 transcode strategy buckets
    const val BUCKET_FFMPEG_MP4_FULL = "ffmpeg_mp4_full"
    const val BUCKET_FFMPEG_MP4_SCALED = "ffmpeg_mp4_scaled"

    // HD video+audio muxing strategy bucket (FFmpeg copy vs FFmpeg vcopy+aac vs Native MediaMuxer)
    const val BUCKET_HD_MUX = "hd_mux"

    // Local audio extraction route bucket (when format allows native extractor vs FFmpeg)
    const val BUCKET_LOCAL_AUDIO_M4A = "local_audio_m4a"

    // Seal yt-dlp client plan buckets
    const val BUCKET_YTDLP_YT_AUDIO = "ytdlp_yt_audio"
    const val BUCKET_YTDLP_YT_VIDEO = "ytdlp_yt_video"
    const val BUCKET_YTDLP_OTHER = "ytdlp_other"
    const val BUCKET_YTDLP_STREAM_FALLBACK = "ytdlp_stream_fallback"

    // InnerTube client profile buckets
    const val BUCKET_INNERTUBE_AUDIO = "innertube_audio"
    const val BUCKET_INNERTUBE_VIDEO = "innertube_video"

    // Top-level online engine route buckets ("seal_ytdlp" vs "fast_gateway")
    const val BUCKET_ONLINE_ENGINE_YT_AUDIO = "online_engine_yt_audio"
    const val BUCKET_ONLINE_ENGINE_YT_VIDEO = "online_engine_yt_video"
    const val BUCKET_ONLINE_ENGINE_OTHER = "online_engine_other"

    // Canonical strategy IDs shared across ConversionService and SealYtDlpEngine
    const val ENGINE_SEAL_YTDLP = "seal_ytdlp"
    const val ENGINE_FAST_GATEWAY = "fast_gateway"

    const val MUX_FFMPEG_COPY = "ffmpeg_mux_copy"
    const val MUX_FFMPEG_VCOPY_AAC = "ffmpeg_mux_vcopy_aac"
    const val MUX_NATIVE_MEDIAMUXER = "native_mediamuxer"

    const val ROUTE_FFMPEG = "ffmpeg"
    const val ROUTE_NATIVE_EXTRACTOR = "native_extractor"

    private val ALL_BUCKETS = listOf(
        BUCKET_FFMPEG_MP3,
        BUCKET_FFMPEG_M4A,
        BUCKET_FFMPEG_WAV,
        BUCKET_FFMPEG_FLAC,
        BUCKET_FFMPEG_OPUS,
        BUCKET_FFMPEG_MP4_FULL,
        BUCKET_FFMPEG_MP4_SCALED,
        BUCKET_HD_MUX,
        BUCKET_LOCAL_AUDIO_M4A,
        BUCKET_YTDLP_YT_AUDIO,
        BUCKET_YTDLP_YT_VIDEO,
        BUCKET_YTDLP_OTHER,
        BUCKET_YTDLP_STREAM_FALLBACK,
        BUCKET_INNERTUBE_AUDIO,
        BUCKET_INNERTUBE_VIDEO,
        BUCKET_ONLINE_ENGINE_YT_AUDIO,
        BUCKET_ONLINE_ENGINE_YT_VIDEO,
        BUCKET_ONLINE_ENGINE_OTHER
    )

    // In-memory cache synced with SharedPreferences for O(1) lookups & context-free unit fallback.
    private val orderCache = HashMap<String, MutableList<String>>()
    private val failStreakCache = HashMap<String, MutableMap<String, Int>>()

    private fun prefs(context: Context?): SharedPreferences? {
        return try {
            context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Reorders [defaults] so strategies that succeeded most recently on this device are tried
     * FIRST, followed by any remaining candidates in their original default fallback order.
     * Strategies that are currently on a failure streak without a recent win are pushed later.
     */
    @Synchronized
    fun <T> prioritize(
        context: Context?,
        bucket: String,
        defaults: List<T>,
        idOf: (T) -> String
    ): List<T> {
        if (defaults.size <= 1) return defaults

        val rememberedOrder = loadOrderLocked(context, bucket)
        val failStreaks = loadFailStreaksLocked(context, bucket)
        if (rememberedOrder.isEmpty() && failStreaks.isEmpty()) return defaults

        val byId = LinkedHashMap<String, T>(defaults.size)
        for (item in defaults) {
            byId.putIfAbsent(idOf(item), item)
        }

        val healthyRemembered = mutableListOf<T>()
        val demoted = mutableListOf<Pair<Int, T>>()
        val placedIds = HashSet<String>()

        // 1. Place remembered winners in MRU order (unless currently penalized by failures).
        for (id in rememberedOrder) {
            val item = byId[id] ?: continue
            val fails = failStreaks[id] ?: 0
            if (fails == 0) {
                healthyRemembered.add(item)
                placedIds.add(id)
            }
        }

        // 2. Place unseen / un-penalized default items in their natural fallback order.
        val healthyDefaults = mutableListOf<T>()
        for (item in defaults) {
            val id = idOf(item)
            if (placedIds.contains(id)) continue
            val fails = failStreaks[id] ?: 0
            if (fails == 0) {
                healthyDefaults.add(item)
                placedIds.add(id)
            } else {
                demoted.add(fails to item)
                placedIds.add(id)
            }
        }

        // 3. Place demoted (recently failed) candidates last, ordered by fewest consecutive failures.
        demoted.sortBy { it.first }

        val result = ArrayList<T>(defaults.size)
        result.addAll(healthyRemembered)
        result.addAll(healthyDefaults)
        for ((_, item) in demoted) {
            result.add(item)
        }
        return result
    }

    /**
     * Records that [strategyId] succeeded for [bucket]. Promotes it to #1 priority
     * immediately and clears any prior failure streak for this strategy.
     */
    @Synchronized
    fun recordSuccess(context: Context?, bucket: String, strategyId: String) {
        if (strategyId.isBlank()) return
        val order = loadOrderLocked(context, bucket).toMutableList()
        val previousTop = order.firstOrNull()
        order.remove(strategyId)
        order.add(0, strategyId)
        while (order.size > MAX_REMEMBERED_PER_BUCKET) {
            order.removeAt(order.lastIndex)
        }
        orderCache[bucket] = order

        val fails = loadFailStreaksLocked(context, bucket).toMutableMap()
        fails.remove(strategyId)
        failStreakCache[bucket] = fails

        saveBucketLocked(context, bucket, order, fails)
        if (previousTop != strategyId) {
            Log.i(TAG, "Auto-priority updated [$bucket]: #1 = $strategyId (prev=$previousTop)")
        }
    }

    /**
     * Records a non-cancelled failure for [strategyId] in [bucket]. Increments its consecutive
     * failure count and moves it behind other remembered strategies so the next compatible set
     * takes priority automatically.
     */
    @Synchronized
    fun recordFailure(context: Context?, bucket: String, strategyId: String) {
        if (strategyId.isBlank()) return
        val order = loadOrderLocked(context, bucket).toMutableList()
        val fails = loadFailStreaksLocked(context, bucket).toMutableMap()
        val nextFails = ((fails[strategyId] ?: 0) + 1).coerceAtMost(10)
        fails[strategyId] = nextFails

        // Demote from the head of the remembered order if present.
        if (order.remove(strategyId)) {
            order.add(strategyId)
        }

        orderCache[bucket] = order
        failStreakCache[bucket] = fails
        saveBucketLocked(context, bucket, order, fails)
    }

    /**
     * Returns the current #1 healthy remembered strategy ID for [bucket], or null if none yet.
     */
    @Synchronized
    fun preferredId(context: Context?, bucket: String): String? {
        val order = loadOrderLocked(context, bucket)
        val fails = loadFailStreaksLocked(context, bucket)
        return order.firstOrNull { (fails[it] ?: 0) == 0 } ?: order.firstOrNull()
    }

    /**
     * Compact backend diagnostic summary of learned per-bucket priorities.
     */
    @Synchronized
    fun summaryJson(context: Context?): JSONObject {
        val out = JSONObject()
        for (bucket in ALL_BUCKETS) {
            val top = preferredId(context, bucket)
            if (top != null) {
                out.put(bucket, top)
            }
        }
        return out
    }

    /**
     * Clears in-memory and persisted adaptive priority state (intended for unit tests).
     */
    @Synchronized
    fun clear(context: Context?) {
        orderCache.clear()
        failStreakCache.clear()
        prefs(context)?.edit()?.clear()?.apply()
    }

    /**
     * Drops only the in-memory cache so subsequent reads rehydrate from SharedPreferences.
     * Useful for testing persistence across app restarts.
     */
    @Synchronized
    internal fun resetInMemoryCacheForTests() {
        orderCache.clear()
        failStreakCache.clear()
    }

    private fun loadOrderLocked(context: Context?, bucket: String): List<String> {
        orderCache[bucket]?.let { return it }
        val p = prefs(context) ?: return emptyList()
        val raw = p.getString(KEY_ORDER_PREFIX + bucket, null) ?: return emptyList()
        val parsed = mutableListOf<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val id = arr.optString(i).trim()
                if (id.isNotEmpty() && !parsed.contains(id)) {
                    parsed.add(id)
                }
            }
        } catch (_: Throwable) {
        }
        orderCache[bucket] = parsed
        return parsed
    }

    private fun loadFailStreaksLocked(context: Context?, bucket: String): Map<String, Int> {
        failStreakCache[bucket]?.let { return it }
        val p = prefs(context) ?: return emptyMap()
        val raw = p.getString(KEY_FAILS_PREFIX + bucket, null) ?: return emptyMap()
        val parsed = HashMap<String, Int>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optInt(k, 0)
                if (k.isNotBlank() && v > 0) {
                    parsed[k] = v
                }
            }
        } catch (_: Throwable) {
        }
        failStreakCache[bucket] = parsed
        return parsed
    }

    private fun saveBucketLocked(
        context: Context?,
        bucket: String,
        order: List<String>,
        fails: Map<String, Int>
    ) {
        val p = prefs(context) ?: return
        val orderArr = JSONArray()
        order.forEach { orderArr.put(it) }
        val failsObj = JSONObject()
        fails.forEach { (k, v) -> if (v > 0) failsObj.put(k, v) }
        p.edit()
            .putString(KEY_ORDER_PREFIX + bucket, orderArr.toString())
            .putString(KEY_FAILS_PREFIX + bucket, failsObj.toString())
            .apply()
    }
}
