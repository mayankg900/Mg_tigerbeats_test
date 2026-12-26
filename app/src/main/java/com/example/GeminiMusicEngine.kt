package com.example

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini AI Music Generation Trial Engine powered by Firebase AI Logic (`Firebase.ai`).
 *
 * Uses `gemini-4-hydrogen` (ThinkingLevel.LOW) with automatic transient failover to
 * `gemini-3.5-flash-lite` (ThinkingLevel.MINIMAL) and strict structured JSON output
 * (`Schema.obj`) streamed via `generateContentStream()` to compose playable multi-track
 * arrangements (chords, lead melody, 808 bassline, 16-step drums, Slowed+Reverb FX tuning)
 * that TigerBeats Studio's Web Audio Synthesizer renders and plays instantaneously.
 */
object GeminiMusicEngine {

    private const val TAG = "GeminiMusicEngine"
    private const val PREFS_TRIAL = "tigerbeats_gemini_music_trial"
    private const val KEY_USED_COUNT = "trial_used_count"
    const val MAX_FREE_TRIALS = 5

    private const val PRIMARY_TIMEOUT_MS = 25_000L
    private const val FALLBACK_TIMEOUT_MS = 35_000L

    private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
    private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
    private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
        "unavailable",
        "overloaded",
        "high demand",
        "resource exhausted",
        "resource_exhausted",
        "quota",
        "rate limit",
        "too many requests",
        "deadline exceeded"
    )

    private val compositionSchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Catchy track title, 2 to 5 words"),
            "genre" to Schema.string(description = "Music genre label, e.g. Slowed Reverb Phonk or Synthwave"),
            "mood" to Schema.string(description = "Atmospheric mood, e.g. Midnight Dreamy or High-Energy Bass"),
            "bpm" to Schema.integer(description = "Tempo in beats per minute between 65 and 160"),
            "musicalKey" to Schema.string(description = "Key signature such as F minor, C minor, or D# minor"),
            "reverbAmount" to Schema.double(description = "Reverb wet mix from 0.15 to 0.75"),
            "slowedRate" to Schema.double(description = "Playback tape rate from 0.80 to 1.15; 1.0 for normal, 0.84 for slowed reverb"),
            "bassPunch" to Schema.double(description = "Sub-bass 808 drive from 0.4 to 1.0"),
            "chordProgression" to Schema.array(
                items = Schema.array(
                    items = Schema.integer(description = "MIDI note number 45..76"),
                    description = "3 or 4 MIDI notes forming one chord"
                ),
                description = "Exactly 4 chords, one per bar"
            ),
            "melodyMidi" to Schema.array(
                items = Schema.integer(description = "MIDI note 55..88, or 0 for rest"),
                description = "Exactly 16 sixteenth-note melody steps"
            ),
            "bassMidi" to Schema.array(
                items = Schema.integer(description = "MIDI note 28..52, or 0 for rest"),
                description = "Exactly 16 sixteenth-note 808 sub-bass steps"
            ),
            "kickSteps" to Schema.array(
                items = Schema.integer(description = "1 for kick hit, 0 for rest"),
                description = "Exactly 16 steps"
            ),
            "snareSteps" to Schema.array(
                items = Schema.integer(description = "1 for snare/clap hit, 0 for rest"),
                description = "Exactly 16 steps"
            ),
            "hihatSteps" to Schema.array(
                items = Schema.integer(description = "1 for closed hat, 2 for open hat, 0 for rest"),
                description = "Exactly 16 steps"
            ),
            "productionNotes" to Schema.string(description = "1-sentence MGarmac-o/TIGERBEATS mastering and slowed-reverb tip for this track")
        )
    )

    private val systemPrompt = content {
        text(
            "You are TigerBeats MGarmac-o's studio hit-maker music composer. " +
                "Compose catchy, harmonically coherent, chart-ready electronic, phonk, lo-fi, synthwave, " +
                "Bollywood midnight, or slowed+reverb instrumentals as structured 16-step MIDI arrangements. " +
                "Ensure every chord, melody note, and 808 bass note stays strictly in key and hits hard."
        )
    }

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = compositionSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private val upgradeAdviceSchema = Schema.obj(
        properties = mapOf(
            "headline" to Schema.string(description = "Punchy 3 to 7 word mastering & hit-upgrade headline"),
            "hitScore" to Schema.integer(description = "Estimated commercial hit readiness score from 45 to 99"),
            "diagnosis" to Schema.string(description = "Concise 1-2 sentence sonic diagnosis of the loaded track's loudness, bass, vocal presence, and dynamics"),
            "upgradeSteps" to Schema.array(
                items = Schema.string(description = "Specific actionable DAW studio step"),
                description = "Exactly 3 concrete DAW upgrade actions to turn this track into a hit"
            ),
            "recommendedPreset" to Schema.string(description = "One of: tiger, clean, festival, lofi, bollywood, drill, cinematic, podcast"),
            "recommendedVibe" to Schema.string(description = "One of: original, slowed_reverb, lofi_chill, bass_boost, nightcore, eight_d"),
            "bassBoostDb" to Schema.double(description = "Recommended sub/low-end adjustment in dB from -4.0 to 7.0"),
            "presenceDb" to Schema.double(description = "Recommended vocal/air presence adjustment in dB from -3.0 to 6.0"),
            "reverbWet" to Schema.double(description = "Recommended studio reverb wet ratio from 0.0 to 0.65"),
            "stereoWidth" to Schema.double(description = "Recommended stereo imager width from 0.9 to 1.6"),
            "composeLayerPrompt" to Schema.string(description = "1-sentence prompt to compose a complementary counter-melody, 808 layer, or hook in this exact key & BPM")
        )
    )

    private val upgradeSystemPrompt = content {
        text(
            "You are TigerBeats MGarmac-o's Grammy-level mixing, mastering, and hit-arrangement co-producer inside the Studio DAW. " +
                "Analyze the user's loaded track telemetry (title, BPM, musical key, LUFS loudness, peak dB, crest factor, active DSP) " +
                "and their producer goal. Return precise, studio-grade, actionable DAW upgrade settings and a matching layer prompt " +
                "that elevates the track to commercial streaming hit quality."
        )
    }

    private fun buildUpgradeConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = upgradeAdviceSchema
        maxOutputTokens = 2048
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val upgradePrimaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildUpgradeConfig(ThinkingLevel.LOW),
            systemInstruction = upgradeSystemPrompt
        )
    }

    private val upgradeFallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildUpgradeConfig(ThinkingLevel.MINIMAL),
            systemInstruction = upgradeSystemPrompt
        )
    }

    data class TrialStatus(
        val used: Int,
        val remaining: Int,
        val maxTrials: Int
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("used", used)
            .put("remaining", remaining)
            .put("maxTrials", maxTrials)
    }

    sealed interface GenerationResult {
        data class Success(val compositionJson: JSONObject, val modelUsed: String, val trialStatus: TrialStatus) : GenerationResult
        data class Error(val message: String, val trialStatus: TrialStatus) : GenerationResult
    }

    sealed interface UpgradeResult {
        data class Success(val adviceJson: JSONObject, val modelUsed: String, val trialStatus: TrialStatus) : UpgradeResult
        data class Error(val message: String, val trialStatus: TrialStatus) : UpgradeResult
    }

    fun getTrialStatus(context: Context): TrialStatus {
        val used = context.applicationContext
            .getSharedPreferences(PREFS_TRIAL, Context.MODE_PRIVATE)
            .getInt(KEY_USED_COUNT, 0)
            .coerceIn(0, MAX_FREE_TRIALS)
        return TrialStatus(used = used, remaining = (MAX_FREE_TRIALS - used).coerceAtLeast(0), maxTrials = MAX_FREE_TRIALS)
    }

    fun resetTrialQuota(context: Context): TrialStatus {
        context.applicationContext
            .getSharedPreferences(PREFS_TRIAL, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_USED_COUNT, 0)
            .apply()
        return getTrialStatus(context)
    }

    private fun consumeOneTrial(context: Context): TrialStatus {
        val current = getTrialStatus(context)
        val nextUsed = (current.used + 1).coerceAtMost(MAX_FREE_TRIALS)
        context.applicationContext
            .getSharedPreferences(PREFS_TRIAL, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_USED_COUNT, nextUsed)
            .apply()
        return TrialStatus(used = nextUsed, remaining = (MAX_FREE_TRIALS - nextUsed).coerceAtLeast(0), maxTrials = MAX_FREE_TRIALS)
    }

    internal fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    /** Sanitizes and validates a parsed Gemini composition JSON so every sequencer array has safe bounds. */
    internal fun sanitizeCompositionJson(rawJson: String): JSONObject {
        val obj = JSONObject(rawJson)
        val bpm = obj.optInt("bpm", 112).coerceIn(65, 160)
        val reverb = obj.optDouble("reverbAmount", 0.35).coerceIn(0.10, 0.80)
        val slowedRate = obj.optDouble("slowedRate", 1.0).coerceIn(0.78, 1.20)
        val bassPunch = obj.optDouble("bassPunch", 0.80).coerceIn(0.30, 1.0)

        obj.put("title", obj.optString("title", "MGarmac-o Gemini Session").ifBlank { "MGarmac-o Gemini Session" })
        obj.put("genre", obj.optString("genre", "Liquid Synth").ifBlank { "Liquid Synth" })
        obj.put("mood", obj.optString("mood", "Atmospheric").ifBlank { "Atmospheric" })
        obj.put("bpm", bpm)
        obj.put("musicalKey", obj.optString("musicalKey", "F minor").ifBlank { "F minor" })
        obj.put("reverbAmount", reverb)
        obj.put("slowedRate", slowedRate)
        obj.put("bassPunch", bassPunch)
        obj.put("melodyMidi", normalizeIntArray(obj.optJSONArray("melodyMidi"), 16, 0, 96))
        obj.put("bassMidi", normalizeIntArray(obj.optJSONArray("bassMidi"), 16, 0, 64))
        obj.put("kickSteps", normalizeIntArray(obj.optJSONArray("kickSteps"), 16, 0, 1))
        obj.put("snareSteps", normalizeIntArray(obj.optJSONArray("snareSteps"), 16, 0, 1))
        obj.put("hihatSteps", normalizeIntArray(obj.optJSONArray("hihatSteps"), 16, 0, 2))

        val chords = obj.optJSONArray("chordProgression")
        val cleanChords = JSONArray()
        val count = chords?.length()?.coerceAtLeast(1)?.coerceAtMost(8) ?: 0
        for (i in 0 until count) {
            val ch = chords?.optJSONArray(i)
            if (ch != null && ch.length() > 0) {
                val arr = JSONArray()
                for (j in 0 until ch.length().coerceAtMost(5)) {
                    arr.put(ch.optInt(j, 60).coerceIn(36, 84))
                }
                cleanChords.put(arr)
            }
        }
        if (cleanChords.length() > 0) {
            obj.put("chordProgression", cleanChords)
        }
        return obj
    }

    private fun normalizeIntArray(src: JSONArray?, length: Int, minVal: Int, maxVal: Int): JSONArray {
        val out = JSONArray()
        for (i in 0 until length) {
            val v = if (src != null && i < src.length()) src.optInt(i, 0) else 0
            out.put(v.coerceIn(minVal, maxVal))
        }
        return out
    }

    suspend fun generateTrackTrial(
        context: Context,
        promptText: String,
        stylePreset: String
    ): GenerationResult {
        val status = getTrialStatus(context)
        val appCtx = context.applicationContext
        if (FirebaseApp.getApps(appCtx).isEmpty() && FirebaseApp.initializeApp(appCtx) == null) {
            return GenerationResult.Error(
                "Firebase AI Logic is not configured in this build (google-services.json missing).",
                status
            )
        }
        if (status.remaining <= 0) {
            return GenerationResult.Error(
                "Free Gemini Music Trial limit reached (${status.maxTrials}/${status.maxTrials}). Tap Reset Trial to keep experimenting.",
                status
            )
        }
        val cleanPrompt = promptText.trim().ifEmpty { "Dreamy slowed reverb midnight synth with heavy 808 sub bass" }
        val cleanStyle = stylePreset.trim().ifEmpty { "Slowed + Reverb" }
        val fullPrompt = "Compose a hit playable 16-step studio arrangement for TigerBeats MGarmac-o.\n" +
            "Style preset: $cleanStyle\n" +
            "User prompt: $cleanPrompt\n" +
            "Return exact structured JSON with catchy melodyMidi, deep bassMidi, punchy kickSteps/snareSteps/hihatSteps, and 4 chordProgression bars."

        return try {
            val (rawJson, usedModel) = runWithFallback { model, name ->
                val buffer = StringBuilder()
                model.generateContentStream(fullPrompt).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString() to name
            }
            if (rawJson.isBlank()) {
                return GenerationResult.Error("Gemini returned an empty composition. Please try again.", status)
            }
            val parsed = sanitizeCompositionJson(rawJson)
            val updatedStatus = consumeOneTrial(context)
            GenerationResult.Success(parsed, usedModel, updatedStatus)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini music generation timed out after fallback attempt", e)
            GenerationResult.Error("Gemini generation timed out. Check your connection and try again.", status)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini music generation failed", e)
            GenerationResult.Error(formatAiError(e, "Gemini music generation failed."), status)
        }
    }

    private fun formatAiError(e: Exception, fallback: String): String {
        val raw = e.localizedMessage ?: e.message.orEmpty()
        val low = raw.lowercase()
        return if ("app check" in low || "firebaseappcheck" in low || ("403" in low && "token" in low)) {
            "App Check token invalid. Run a registered build with Firebase App Check configured."
        } else {
            raw.ifBlank { fallback }
        }
    }

    private val ALLOWED_PRESETS = setOf("tiger", "clean", "festival", "lofi", "bollywood", "drill", "cinematic", "podcast")
    private val ALLOWED_VIBES = setOf("original", "slowed_reverb", "lofi_chill", "bass_boost", "nightcore", "eight_d")

    /** Sanitizes and validates a parsed Gemini DAW Song Upgrade JSON response. */
    internal fun sanitizeUpgradeAdviceJson(rawJson: String): JSONObject {
        val obj = JSONObject(rawJson)
        obj.put("headline", obj.optString("headline", "MGarmac-o Commercial Hit Master").ifBlank { "MGarmac-o Commercial Hit Master" })
        obj.put("hitScore", obj.optInt("hitScore", 82).coerceIn(45, 99))
        obj.put(
            "diagnosis",
            obj.optString("diagnosis", "Balanced stereo foundation ready for tighter sub punch and vocal sheen.")
                .ifBlank { "Balanced stereo foundation ready for tighter sub punch and vocal sheen." }
        )
        val rawSteps = obj.optJSONArray("upgradeSteps")
        val cleanSteps = JSONArray()
        if (rawSteps != null) {
            for (i in 0 until rawSteps.length().coerceAtMost(4)) {
                val s = rawSteps.optString(i, "").trim()
                if (s.isNotEmpty()) cleanSteps.put(s)
            }
        }
        if (cleanSteps.length() == 0) {
            cleanSteps.put("Tighten sub-bass punch below 90 Hz and engage soft limiter headroom at -1.0 dBTP.")
            cleanSteps.put("Lift upper-mid vocal presence around 3.2 kHz for streaming translation.")
            cleanSteps.put("Widen stereo chorus harmonics while keeping kick and bass centered in mono.")
        }
        obj.put("upgradeSteps", cleanSteps)

        val preset = obj.optString("recommendedPreset", "tiger").trim().lowercase()
        obj.put("recommendedPreset", if (preset in ALLOWED_PRESETS) preset else "tiger")

        val vibe = obj.optString("recommendedVibe", "original").trim().lowercase()
        obj.put("recommendedVibe", if (vibe in ALLOWED_VIBES) vibe else "original")

        obj.put("bassBoostDb", obj.optDouble("bassBoostDb", 2.5).coerceIn(-4.0, 7.0))
        obj.put("presenceDb", obj.optDouble("presenceDb", 2.0).coerceIn(-3.0, 6.0))
        obj.put("reverbWet", obj.optDouble("reverbWet", 0.22).coerceIn(0.0, 0.65))
        obj.put("stereoWidth", obj.optDouble("stereoWidth", 1.25).coerceIn(0.9, 1.6))
        obj.put(
            "composeLayerPrompt",
            obj.optString("composeLayerPrompt", "Punchy hook counter-melody and deep 808 sub layer matching the track key")
                .ifBlank { "Punchy hook counter-melody and deep 808 sub layer matching the track key" }
        )
        return obj
    }

    suspend fun adviseSongUpgrade(
        context: Context,
        trackContextJson: String,
        producerGoal: String
    ): UpgradeResult {
        val status = getTrialStatus(context)
        val appCtx = context.applicationContext
        if (FirebaseApp.getApps(appCtx).isEmpty() && FirebaseApp.initializeApp(appCtx) == null) {
            return UpgradeResult.Error(
                "Firebase AI Logic is not configured in this build (google-services.json missing).",
                status
            )
        }
        val cleanGoal = producerGoal.trim().ifEmpty { "Make It Hit: commercial radio loudness, punchy bass, crisp vocals" }
        val cleanCtx = trackContextJson.trim().ifEmpty { "{\"title\":\"Loaded DAW Track\",\"bpm\":120,\"key\":\"C minor\"}" }
        val fullPrompt = "Analyze this Studio DAW track and produce a concrete Make It Hit 3 & Song Upgrade plan comparing the 3 curated mastered takes against the uncut original.\n" +
            "Producer goal: $cleanGoal\n" +
            "Track telemetry JSON: $cleanCtx\n" +
            "Return exact structured JSON with hitScore, diagnosis, 3 upgradeSteps, recommendedPreset, recommendedVibe, " +
            "bassBoostDb, presenceDb, reverbWet, stereoWidth, and composeLayerPrompt."

        return try {
            val (rawJson, usedModel) = runModelsWithFallback(upgradePrimaryModel, upgradeFallbackModel) { model, name ->
                val buffer = StringBuilder()
                model.generateContentStream(fullPrompt).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString() to name
            }
            if (rawJson.isBlank()) {
                return UpgradeResult.Error("Gemini returned an empty mastering blueprint. Please try again.", status)
            }
            val parsed = sanitizeUpgradeAdviceJson(rawJson)
            UpgradeResult.Success(parsed, usedModel, status)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini song upgrade timed out after fallback attempt", e)
            UpgradeResult.Error("Gemini analysis timed out. Check your connection and try again.", status)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini song upgrade failed", e)
            UpgradeResult.Error(formatAiError(e, "Gemini song upgrade failed."), status)
        }
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel, String) -> T
    ): T = runModelsWithFallback(primaryModel, fallbackModel, block)

    private suspend fun <T> runModelsWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel, String) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary, "gemini-4-hydrogen") }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back to gemini-3.5-flash-lite", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back to gemini-3.5-flash-lite", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback, "gemini-3.5-flash-lite") }
    }
}
