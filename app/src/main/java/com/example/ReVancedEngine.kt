package com.example

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * ReVanced / Vanced / OuterTune Enhancement Engine:
 * 1) Real SponsorBlock API (`sponsor.ajay.app`) for automatic skipping of sponsors, self-promos,
 *    intros/outros, and non-music video sections in BOTH YouTubeActivity AND ArmacoPlaybackService.
 * 2) Real Return YouTube Dislike API (`returnyoutubedislikeapi.com`) for live dislike counts.
 * 3) Persisted ReVanced & Pro-Player settings (SponsorBlock, RYD, Hide Shorts, Vanced Swipe Gestures,
 *    Background Play, Skip Silence, Force Seal yt-dlp Engine, Hardware Loudness Boost).
 */
object ReVancedEngine {
    private const val PREFS = "tigerbeats_revanced_prefs"
    private const val KEY_SPONSORBLOCK = "sponsorblock_enabled"
    private const val KEY_SKIP_NON_MUSIC = "skip_non_music_audio"
    private const val KEY_RETURN_DISLIKE = "return_dislike_enabled"
    private const val KEY_HIDE_SHORTS = "hide_shorts_enabled"
    private const val KEY_GESTURES = "vanced_gestures_enabled"
    private const val KEY_BG_PLAY = "bg_play_enabled"
    private const val KEY_SKIP_SILENCE = "skip_silence_enabled"
    private const val KEY_PREFER_YTDLP = "prefer_ytdlp_engine"
    private const val KEY_ENGINE_MODE = "download_engine_mode"
    private const val KEY_LOUDNESS_DB = "loudness_boost_db"

    const val ENGINE_SEAL_PERMANENT = "seal_permanent"
    const val ENGINE_AUTO_HYBRID = "auto_hybrid"
    const val ENGINE_GATEWAY_FAST = "gateway_fast"

    fun normalizeEngineMode(mode: String?): String = when (mode?.trim()?.lowercase(Locale.ROOT)) {
        ENGINE_GATEWAY_FAST -> ENGINE_GATEWAY_FAST
        ENGINE_AUTO_HYBRID -> ENGINE_AUTO_HYBRID
        else -> ENGINE_SEAL_PERMANENT
    }

    data class SponsorSegment(
        val startSec: Double,
        val endSec: Double,
        val category: String
    ) {
        val durationSec: Double get() = (endSec - startSec).coerceAtLeast(0.0)
        fun displayLabel(): String = when (category) {
            "sponsor" -> "Sponsor"
            "selfpromo" -> "Self-Promo"
            "interaction" -> "Subscribe Reminder"
            "intro" -> "Intro"
            "outro" -> "Outro"
            "music_offtopic" -> "Non-Music Section"
            else -> category
        }
    }

    data class VideoVotes(
        val likes: Long,
        val dislikes: Long,
        val formattedDislikes: String
    )

    data class Settings(
        val sponsorBlockEnabled: Boolean = true,
        val skipNonMusicAudio: Boolean = true,
        val returnDislikeEnabled: Boolean = true,
        val hideShortsEnabled: Boolean = false,
        val gesturesEnabled: Boolean = true,
        val backgroundPlayEnabled: Boolean = true,
        val skipSilenceEnabled: Boolean = false,
        val preferYtDlpEngine: Boolean = true,
        val downloadEngineMode: String = ENGINE_SEAL_PERMANENT,
        val loudnessBoostDb: Int = 0
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("sponsorBlockEnabled", sponsorBlockEnabled)
            .put("skipNonMusicAudio", skipNonMusicAudio)
            .put("returnDislikeEnabled", returnDislikeEnabled)
            .put("hideShortsEnabled", hideShortsEnabled)
            .put("gesturesEnabled", gesturesEnabled)
            .put("backgroundPlayEnabled", backgroundPlayEnabled)
            .put("skipSilenceEnabled", skipSilenceEnabled)
            .put("preferYtDlpEngine", preferYtDlpEngine)
            .put("downloadEngineMode", downloadEngineMode)
            .put("loudnessBoostDb", loudnessBoostDb)
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val sponsorCache = ConcurrentHashMap<String, List<SponsorSegment>>()
    private val dislikeCache = ConcurrentHashMap<String, VideoVotes>()

    fun getSettings(context: Context): Settings {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedMode = p.getString(KEY_ENGINE_MODE, null)
        val preferYtDlp = if (savedMode != null) {
            normalizeEngineMode(savedMode) == ENGINE_SEAL_PERMANENT
        } else {
            p.getBoolean(KEY_PREFER_YTDLP, true)
        }
        val engineMode = if (savedMode != null) {
            normalizeEngineMode(savedMode)
        } else if (preferYtDlp) {
            ENGINE_SEAL_PERMANENT
        } else {
            ENGINE_AUTO_HYBRID
        }
        return Settings(
            sponsorBlockEnabled = p.getBoolean(KEY_SPONSORBLOCK, true),
            skipNonMusicAudio = p.getBoolean(KEY_SKIP_NON_MUSIC, true),
            returnDislikeEnabled = p.getBoolean(KEY_RETURN_DISLIKE, true),
            hideShortsEnabled = p.getBoolean(KEY_HIDE_SHORTS, false),
            gesturesEnabled = p.getBoolean(KEY_GESTURES, true),
            backgroundPlayEnabled = p.getBoolean(KEY_BG_PLAY, true),
            skipSilenceEnabled = p.getBoolean(KEY_SKIP_SILENCE, false),
            preferYtDlpEngine = preferYtDlp,
            downloadEngineMode = engineMode,
            loudnessBoostDb = p.getInt(KEY_LOUDNESS_DB, 0).coerceIn(0, 9)
        )
    }

    fun updateSettings(context: Context, transform: (Settings) -> Settings): Settings {
        val current = getSettings(context)
        val raw = transform(current)
        val normalizedMode = when {
            raw.downloadEngineMode != current.downloadEngineMode -> normalizeEngineMode(raw.downloadEngineMode)
            raw.preferYtDlpEngine != current.preferYtDlpEngine ->
                if (raw.preferYtDlpEngine) ENGINE_SEAL_PERMANENT else ENGINE_AUTO_HYBRID
            else -> normalizeEngineMode(raw.downloadEngineMode)
        }
        val updated = raw.copy(
            downloadEngineMode = normalizedMode,
            preferYtDlpEngine = normalizedMode == ENGINE_SEAL_PERMANENT
        )
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SPONSORBLOCK, updated.sponsorBlockEnabled)
            .putBoolean(KEY_SKIP_NON_MUSIC, updated.skipNonMusicAudio)
            .putBoolean(KEY_RETURN_DISLIKE, updated.returnDislikeEnabled)
            .putBoolean(KEY_HIDE_SHORTS, updated.hideShortsEnabled)
            .putBoolean(KEY_GESTURES, updated.gesturesEnabled)
            .putBoolean(KEY_BG_PLAY, updated.backgroundPlayEnabled)
            .putBoolean(KEY_SKIP_SILENCE, updated.skipSilenceEnabled)
            .putBoolean(KEY_PREFER_YTDLP, updated.preferYtDlpEngine)
            .putString(KEY_ENGINE_MODE, updated.downloadEngineMode)
            .putInt(KEY_LOUDNESS_DB, updated.loudnessBoostDb.coerceIn(0, 9))
            .apply()
        return updated
    }

    /** Fetches (and caches) SponsorBlock skip segments for a 11-char YouTube video ID. */
    fun fetchSponsorSegments(videoId: String): List<SponsorSegment> {
        if (videoId.length != 11) return emptyList()
        sponsorCache[videoId]?.let { return it }

        val categories = "[\"sponsor\",\"selfpromo\",\"interaction\",\"intro\",\"outro\",\"music_offtopic\"]"
        val url = "https://sponsor.ajay.app/api/skipSegments?videoID=$videoId&categories=$categories"
        val parsed = try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "TigerBeatsStudio-ReVanced/10.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 404) emptyList()
                else if (!resp.isSuccessful) emptyList()
                else parseSponsorBlockJson(resp.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            emptyList()
        }
        if (sponsorCache.size > 120) sponsorCache.clear()
        sponsorCache[videoId] = parsed
        return parsed
    }

    fun getCachedSegments(videoId: String?): List<SponsorSegment> =
        if (videoId != null) sponsorCache[videoId].orEmpty() else emptyList()

    /** Pure unit-testable parser for SponsorBlock JSON arrays. */
    fun parseSponsorBlockJson(jsonText: String): List<SponsorSegment> {
        if (jsonText.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(jsonText)
            val list = ArrayList<SponsorSegment>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val seg = obj.optJSONArray("segment") ?: continue
                if (seg.length() < 2) continue
                val start = seg.optDouble(0, -1.0)
                val end = seg.optDouble(1, -1.0)
                val category = obj.optString("category").ifBlank { "sponsor" }
                if (start >= 0.0 && end > start + 0.5) {
                    list.add(SponsorSegment(start, end, category))
                }
            }
            list.sortedBy { it.startSec }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Returns the active SponsorBlock segment containing [positionSec], if any. */
    fun findSegmentToSkip(
        segments: List<SponsorSegment>,
        positionSec: Double,
        audioOnly: Boolean
    ): SponsorSegment? {
        for (seg in segments) {
            if (audioOnly && seg.category !in AUDIO_SKIP_CATEGORIES) continue
            if (positionSec >= seg.startSec && positionSec < seg.endSec - 0.35) {
                return seg
            }
        }
        return null
    }

    /** Fetches real Return YouTube Dislike counts for a video ID. */
    fun fetchDislikeVotes(videoId: String): VideoVotes? {
        if (videoId.length != 11) return null
        dislikeCache[videoId]?.let { return it }
        val result = try {
            val req = Request.Builder()
                .url("https://returnyoutubedislikeapi.com/votes?videoId=$videoId")
                .header("User-Agent", "TigerBeatsStudio-ReVanced/10.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                parseReturnDislikeJson(resp.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            null
        }
        if (result != null) {
            if (dislikeCache.size > 120) dislikeCache.clear()
            dislikeCache[videoId] = result
        }
        return result
    }

    /** Pure unit-testable parser for Return YouTube Dislike JSON. */
    fun parseReturnDislikeJson(jsonText: String): VideoVotes? {
        if (jsonText.isBlank()) return null
        return try {
            val obj = JSONObject(jsonText)
            val dislikes = obj.optLong("dislikes", -1L)
            if (dislikes < 0L) return null
            val likes = obj.optLong("likes", 0L).coerceAtLeast(0L)
            VideoVotes(likes, dislikes, formatCompactCount(dislikes))
        } catch (_: Exception) {
            null
        }
    }

    fun formatCompactCount(count: Long): String {
        if (count < 0L) return "0"
        return when {
            count >= 1_000_000_000L -> String.format(Locale.US, "%.1fB", count / 1_000_000_000.0)
            count >= 1_000_000L -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
            count >= 1_000L -> String.format(Locale.US, "%.1fK", count / 1_000.0)
            else -> count.toString()
        }
    }

    fun segmentsToJsonArray(segments: List<SponsorSegment>): JSONArray {
        val arr = JSONArray()
        for (s in segments) {
            arr.put(
                JSONObject()
                    .put("start", s.startSec)
                    .put("end", s.endSec)
                    .put("category", s.category)
                    .put("label", s.displayLabel())
            )
        }
        return arr
    }

    private val AUDIO_SKIP_CATEGORIES = setOf("sponsor", "selfpromo", "interaction", "intro", "outro", "music_offtopic")
}
