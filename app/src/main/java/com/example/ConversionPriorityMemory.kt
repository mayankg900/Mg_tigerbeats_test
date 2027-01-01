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
    private const val KEY_STATS_PREFIX = "stats_"
    private const val MAX_REMEMBERED_PER_BUCKET = 12
    private const val RECENCY_BOOST = 0.08
    private const val MAX_LATENCY_BONUS = 0.06
    private const val SINGLE_FAIL_PENALTY = 0.12
    private const val HARD_DEMOTE_STREAK = 2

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

    // Top-level Quadra online engine route buckets
    const val BUCKET_ONLINE_ENGINE_YT_AUDIO = "online_engine_yt_audio"
    const val BUCKET_ONLINE_ENGINE_YT_VIDEO = "online_engine_yt_video"
    const val BUCKET_ONLINE_ENGINE_OTHER = "online_engine_other"

    // Canonical Quadra-Engine IDs shared across ConversionService, NewPipeExtractorEngine, and SealYtDlpEngine
    const val ENGINE_NEWPIPE = "newpipe_extractor"
    const val ENGINE_YTDLNIS_TURBO = "ytdlnis_turbo"
    const val ENGINE_SEAL_YTDLP = "seal_ytdlp"
    const val ENGINE_FAST_GATEWAY = "fast_gateway"

    const val MUX_FFMPEG_COPY = "ffmpeg_mux_copy"
    const val MUX_FFMPEG_VCOPY_AAC = "ffmpeg_mux_vcopy_aac"
    const val MUX_NATIVE_MEDIAMUXER = "native_mediamuxer"

    const val ROUTE_FFMPEG = "ffmpeg"
    const val ROUTE_NATIVE_EXTRACTOR = "native_extractor"

    data class StrategyStats(
        val successCount: Int = 0,
        val failCount: Int = 0,
        val lastSuccessMs: Long = 0L,
        val failStreak: Int = 0,
        val avgLatencyMs: Long = 0L
    )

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

    fun platformEngineBucket(platform: MediaLink.Platform, wantVideo: Boolean): String = when {
        platform == MediaLink.Platform.YOUTUBE && wantVideo -> BUCKET_ONLINE_ENGINE_YT_VIDEO
        platform == MediaLink.Platform.YOUTUBE -> BUCKET_ONLINE_ENGINE_YT_AUDIO
        wantVideo -> "online_engine_${platform.bucketKey}_video"
        else -> "online_engine_${platform.bucketKey}_audio"
    }

    // In-memory cache synced with SharedPreferences for O(1) lookups & context-free unit fallback.
    private val orderCache = HashMap<String, MutableList<String>>()
    private val failStreakCache = HashMap<String, MutableMap<String, Int>>()
    private val statsCache = HashMap<String, MutableMap<String, StrategyStats>>()

    private fun prefs(context: Context?): SharedPreferences? {
        return try {
            context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Computes weighted success-history score:
     * - Smoothed win rate: (successCount + 1.0) / (successCount + failCount + 2.0)
     * - Recency boost for the most recent healthy winner
     * - Latency tie-breaker (faster avgLatencyMs yields a higher bonus)
     * - Single-failure penalty (reduces score slightly without erasing a proven winner)
     */
    internal fun computeWeightedScore(
        stats: StrategyStats,
        isMostRecentWinner: Boolean
    ): Double {
        val winRate = (stats.successCount + 1.0) / (stats.successCount + stats.failCount + 2.0)
        val recencyBonus = if (isMostRecentWinner && stats.failStreak == 0 && stats.successCount > 0) {
            RECENCY_BOOST
        } else {
            0.0
        }
        val latencyBonus = if (stats.avgLatencyMs > 0L) {
            (1.0 / (1.0 + stats.avgLatencyMs / 2000.0)) * MAX_LATENCY_BONUS
        } else {
            0.0
        }
        val streakPenalty = if (stats.failStreak == 1) SINGLE_FAIL_PENALTY else 0.0
        return winRate + recencyBonus + latencyBonus - streakPenalty
    }

    /**
     * Reorders [defaults] using weighted success-history scoring:
     * - Healthy and single-failure strategies (failStreak < 2) are ranked by score
     *   (smoothed win rate + recency boost + faster latency tie-breaker - 1-fail penalty),
     *   preserving natural default order on exact ties.
     * - Strategies with 2+ consecutive failures (failStreak >= 2) are demoted behind all healthy
     *   candidates, ordered by fewest consecutive failures then highest score.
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
        val statsMap = loadStatsLocked(context, bucket)
        if (rememberedOrder.isEmpty() && failStreaks.isEmpty() && statsMap.isEmpty()) return defaults

        val latestWinnerId = statsMap.entries
            .filter { it.value.successCount > 0 && it.value.failStreak == 0 }
            .maxByOrNull { it.value.lastSuccessMs }
            ?.key
            ?: rememberedOrder.firstOrNull { (failStreaks[it] ?: 0) == 0 }

        data class RankedCandidate<E>(
            val item: E,
            val originalIndex: Int,
            val tier: Int,
            val failStreak: Int,
            val score: Double
        )

        val ranked = defaults.mapIndexed { idx, item ->
            val id = idOf(item)
            val baseStats = statsMap[id] ?: StrategyStats(
                successCount = if (rememberedOrder.contains(id) && (failStreaks[id] ?: 0) == 0) 1 else 0,
                failStreak = failStreaks[id] ?: 0,
                failCount = failStreaks[id] ?: 0
            )
            val effectiveStreak = maxOf(baseStats.failStreak, failStreaks[id] ?: 0)
            val effectiveStats = baseStats.copy(failStreak = effectiveStreak)
            val tier = if (effectiveStreak >= HARD_DEMOTE_STREAK) 1 else 0
            val score = computeWeightedScore(
                stats = effectiveStats,
                isMostRecentWinner = (id == latestWinnerId)
            )
            RankedCandidate(
                item = item,
                originalIndex = idx,
                tier = tier,
                failStreak = effectiveStreak,
                score = score
            )
        }

        return ranked.sortedWith { a, b ->
            when {
                a.tier != b.tier -> a.tier.compareTo(b.tier)
                a.tier == 1 && a.failStreak != b.failStreak -> a.failStreak.compareTo(b.failStreak)
                kotlin.math.abs(b.score - a.score) > 1e-9 -> b.score.compareTo(a.score)
                else -> a.originalIndex.compareTo(b.originalIndex)
            }
        }.map { it.item }
    }

    /**
     * Records that [strategyId] succeeded for [bucket]. Updates persisted stats, clears any active
     * failure streak, and promotes [strategyId] to the head of the MRU order list.
     */
    @Synchronized
    @JvmOverloads
    fun recordSuccess(
        context: Context?,
        bucket: String,
        strategyId: String,
        latencyMs: Long = -1L
    ) {
        if (strategyId.isBlank()) return
        val nowMs = System.currentTimeMillis()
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

        val statsMap = loadStatsLocked(context, bucket).toMutableMap()
        val prev = statsMap[strategyId] ?: StrategyStats()
        val newAvgLatency = when {
            latencyMs <= 0L -> prev.avgLatencyMs
            prev.avgLatencyMs <= 0L -> latencyMs
            else -> ((prev.avgLatencyMs * 7L) + (latencyMs * 3L)) / 10L
        }
        statsMap[strategyId] = prev.copy(
            successCount = prev.successCount + 1,
            lastSuccessMs = nowMs,
            failStreak = 0,
            avgLatencyMs = newAvgLatency
        )
        statsCache[bucket] = statsMap

        saveBucketLocked(context, bucket, order, fails, statsMap)
        if (previousTop != strategyId) {
            Log.i(TAG, "Auto-priority updated [$bucket]: #1 = $strategyId (prev=$previousTop)")
        }
    }

    /**
     * Records a non-cancelled failure for [strategyId] in [bucket]. Increments its failure count
     * and consecutive failStreak, demoting it in the order list.
     */
    @Synchronized
    fun recordFailure(context: Context?, bucket: String, strategyId: String) {
        if (strategyId.isBlank()) return
        val order = loadOrderLocked(context, bucket).toMutableList()
        val fails = loadFailStreaksLocked(context, bucket).toMutableMap()
        val nextFails = ((fails[strategyId] ?: 0) + 1).coerceAtMost(10)
        fails[strategyId] = nextFails

        if (order.remove(strategyId)) {
            order.add(strategyId)
        }

        val statsMap = loadStatsLocked(context, bucket).toMutableMap()
        val prev = statsMap[strategyId] ?: StrategyStats()
        statsMap[strategyId] = prev.copy(
            failCount = prev.failCount + 1,
            failStreak = nextFails
        )

        orderCache[bucket] = order
        failStreakCache[bucket] = fails
        statsCache[bucket] = statsMap
        saveBucketLocked(context, bucket, order, fails, statsMap)
    }

    /**
     * Returns the current #1 healthy remembered strategy ID for [bucket], or null if none yet.
     */
    @Synchronized
    fun preferredId(context: Context?, bucket: String): String? {
        val order = loadOrderLocked(context, bucket)
        val statsMap = loadStatsLocked(context, bucket)
        val candidates = LinkedHashSet<String>()
        candidates.addAll(order)
        candidates.addAll(statsMap.keys)
        if (candidates.isEmpty()) return null
        val prioritized = prioritize(context, bucket, candidates.toList()) { it }
        val fails = loadFailStreaksLocked(context, bucket)
        return prioritized.firstOrNull { (fails[it] ?: 0) == 0 } ?: prioritized.firstOrNull()
    }

    @Synchronized
    internal fun getStats(context: Context?, bucket: String, strategyId: String): StrategyStats {
        return loadStatsLocked(context, bucket)[strategyId] ?: StrategyStats()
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
        statsCache.clear()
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
        statsCache.clear()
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

    private fun loadStatsLocked(context: Context?, bucket: String): Map<String, StrategyStats> {
        statsCache[bucket]?.let { return it }
        val p = prefs(context) ?: return emptyMap()
        val raw = p.getString(KEY_STATS_PREFIX + bucket, null) ?: return emptyMap()
        val parsed = HashMap<String, StrategyStats>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val entry = obj.optJSONObject(k) ?: continue
                if (k.isNotBlank()) {
                    parsed[k] = StrategyStats(
                        successCount = entry.optInt("successCount", 0).coerceAtLeast(0),
                        failCount = entry.optInt("failCount", 0).coerceAtLeast(0),
                        lastSuccessMs = entry.optLong("lastSuccessMs", 0L).coerceAtLeast(0L),
                        failStreak = entry.optInt("failStreak", 0).coerceAtLeast(0),
                        avgLatencyMs = entry.optLong("avgLatencyMs", 0L).coerceAtLeast(0L)
                    )
                }
            }
        } catch (_: Throwable) {
        }
        statsCache[bucket] = parsed
        return parsed
    }

    private fun saveBucketLocked(
        context: Context?,
        bucket: String,
        order: List<String>,
        fails: Map<String, Int>,
        stats: Map<String, StrategyStats>
    ) {
        val p = prefs(context) ?: return
        val orderArr = JSONArray()
        order.forEach { orderArr.put(it) }
        val failsObj = JSONObject()
        fails.forEach { (k, v) -> if (v > 0) failsObj.put(k, v) }
        val statsObj = JSONObject()
        stats.forEach { (k, st) ->
            statsObj.put(
                k,
                JSONObject()
                    .put("successCount", st.successCount)
                    .put("failCount", st.failCount)
                    .put("lastSuccessMs", st.lastSuccessMs)
                    .put("failStreak", st.failStreak)
                    .put("avgLatencyMs", st.avgLatencyMs)
            )
        }
        p.edit()
            .putString(KEY_ORDER_PREFIX + bucket, orderArr.toString())
            .putString(KEY_FAILS_PREFIX + bucket, failsObj.toString())
            .putString(KEY_STATS_PREFIX + bucket, statsObj.toString())
            .apply()
    }
}
