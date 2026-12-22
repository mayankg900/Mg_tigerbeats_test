package com.example

import android.content.Context
import android.net.Uri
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
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.Calendar
import java.util.Locale

/**
 * Gemini AI Lyrics Transcription Engine powered by Firebase AI Logic (`Firebase.ai`).
 *
 * Uses `gemini-4-hydrogen` (ThinkingLevel.LOW) with automatic transient failover to
 * `gemini-3.5-flash-lite` (ThinkingLevel.MINIMAL) and strict structured JSON output
 * matching the licensed music app transcription contract:
 *   { title, artist, language, copyright, lyrics, confidence, error }
 */
object GeminiLyricsEngine {

    private const val TAG = "GeminiLyricsEngine"
    private const val PRIMARY_TIMEOUT_MS = 25_000L
    private const val FALLBACK_TIMEOUT_MS = 35_000L
    private const val MAX_INLINE_AUDIO_BYTES = 14 * 1024 * 1024 // Stay comfortably below 20 MB inline limit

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

    private val lyricsResponseSchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Song title"),
            "artist" to Schema.string(description = "Artist name"),
            "language" to Schema.string(description = "Detected primary language name or code"),
            "copyright" to Schema.string(
                description = "Copyright notice using provided value or default licensed template"
            ),
            "lyrics" to Schema.string(
                description = "Transcribed lyrics preserving line breaks, or empty string if error is non-null"
            ),
            "confidence" to Schema.enumeration(
                values = listOf("high", "medium", "low"),
                description = "Transcription confidence level"
            ),
            "error" to Schema.string(
                description = "Reason transcription could not be completed (policy, safety, missing audio, or audio quality), or null on success",
                nullable = true
            )
        )
    )

    private val systemPrompt = content {
        text(
            "You are a lyrics transcription assistant inside a licensed music app.\n" +
                "Task: Transcribe the lyrics from the provided audio file and return the result immediately in the first response.\n" +
                "Rules:\n" +
                "1. Return the lyrics in your first message. Do not ask follow-up questions, do not request clarification, and do not say you need more information.\n" +
                "2. Do not add conversation, explanations, or introductory text outside the JSON.\n" +
                "3. Preserve the lyrics line breaks as closely as possible.\n" +
                "4. Include a copyright notice field in the output. Use the provided copyright notice if available; otherwise use:\n" +
                "   \"© {YEAR} {PUBLISHER}. All rights reserved. Lyrics displayed under license.\"\n" +
                "5. If some words are unclear, make your best transcription and mark confidence as \"low\" or \"medium\". Do not ask the user to confirm.\n" +
                "6. If you cannot transcribe the lyrics because of policy, safety, missing audio, or audio quality, return a JSON object with an \"error\" field and no follow-up questions.\n" +
                "7. Output only valid JSON with keys: title, artist, language, copyright, lyrics, confidence, error."
        )
    }

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = lyricsResponseSchema
        maxOutputTokens = 8192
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

    data class TranscriptionPayload(
        val title: String,
        val artist: String,
        val language: String,
        val copyright: String,
        val lyrics: String,
        val confidence: String,
        val error: String?,
        val modelUsed: String,
        val usedAudioBytes: Boolean
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("ok", error.isNullOrBlank() && lyrics.isNotBlank())
            .put("title", title)
            .put("artist", artist)
            .put("language", language)
            .put("copyright", copyright)
            .put("lyrics", lyrics)
            .put("confidence", confidence)
            .put("error", error ?: JSONObject.NULL)
            .put("model", modelUsed)
            .put("usedAudioBytes", usedAudioBytes)
    }

    sealed interface TranscriptionResult {
        data class Success(val payload: TranscriptionPayload) : TranscriptionResult
        data class Error(val message: String) : TranscriptionResult
    }

    suspend fun transcribeLyrics(
        context: Context,
        rawTitle: String?,
        rawArtist: String? = null,
        trackUri: String? = null,
        copyrightHint: String? = null
    ): TranscriptionResult {
        val appCtx = context.applicationContext
        if (FirebaseApp.getApps(appCtx).isEmpty() && FirebaseApp.initializeApp(appCtx) == null) {
            return TranscriptionResult.Error(
                "Firebase AI Logic is not configured in this build (google-services.json missing)."
            )
        }

        val parsed = LyricsHarshEngine.parseTrackQuery(rawTitle, rawArtist)
        val songTitle = parsed.cleanTitle.ifBlank { rawTitle.orEmpty().trim().ifBlank { "Unknown Track" } }
        val artistName = parsed.cleanArtist.ifBlank { rawArtist.orEmpty().trim().ifBlank { "Unknown Artist" } }
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val defaultCopyright = copyrightHint?.trim()?.takeIf { it.isNotBlank() }
            ?: "© $year $artistName. All rights reserved. Lyrics displayed under license."

        val audioData = readLocalAudioBytes(appCtx, trackUri)
        if (audioData == null && !trackUri.isNullOrBlank()) {
            Log.i(TAG, "No inline audio bytes available (remote or >14MB); using metadata prompt for '$songTitle'")
        }

        val promptText = buildString {
            appendLine("Song Title: $songTitle")
            appendLine("Artist: $artistName")
            appendLine("Copyright Notice: $defaultCopyright")
            if (audioData != null) {
                appendLine("Audio file attached (${audioData.bytes.size} bytes, ${audioData.mimeType}).")
                appendLine("Transcribe all sung lyrics directly from the attached audio with accurate line breaks.")
                appendLine("If the track is purely instrumental with no vocals, set lyrics to \"[Instrumental]\" and confidence to \"high\".")
            } else {
                appendLine("No local audio file bytes were attached for this stream.")
                appendLine("If exact lyrics cannot be transcribed without the audio file or due to policy, return an empty lyrics string and populate the error field concisely.")
            }
            appendLine("Return only valid JSON matching the required schema.")
        }

        val promptContent = content {
            if (audioData != null) {
                inlineData(audioData.bytes, audioData.mimeType)
            }
            text(promptText)
        }

        return try {
            val (rawJson, usedModel) = runWithFallback { model, name ->
                val buffer = StringBuilder()
                model.generateContentStream(promptContent).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                    }
                }
                buffer.toString() to name
            }

            if (rawJson.isBlank()) {
                return TranscriptionResult.Error("Gemini returned an empty response.")
            }

            val obj = JSONObject(rawJson)
            val errRaw = if (obj.isNull("error")) null else obj.optString("error", "").trim().takeIf { it.isNotBlank() && it != "null" }
            val lyrics = obj.optString("lyrics", "").replace("\r\n", "\n").trim()
            val confidenceRaw = obj.optString("confidence", "medium").trim().lowercase(Locale.US)
            val confidence = when (confidenceRaw) {
                "high", "medium", "low" -> confidenceRaw
                else -> "medium"
            }

            val payload = TranscriptionPayload(
                title = obj.optString("title", songTitle).ifBlank { songTitle },
                artist = obj.optString("artist", artistName).ifBlank { artistName },
                language = obj.optString("language", "unknown").ifBlank { "unknown" },
                copyright = obj.optString("copyright", defaultCopyright).ifBlank { defaultCopyright },
                lyrics = lyrics,
                confidence = confidence,
                error = errRaw,
                modelUsed = usedModel,
                usedAudioBytes = audioData != null
            )

            if (payload.error == null && payload.lyrics.isNotBlank()) {
                val label = buildString {
                    append("Gemini AI")
                    if (payload.usedAudioBytes) append(" · Audio")
                    append(" · ").append(payload.confidence.replaceFirstChar { it.uppercase(Locale.US) })
                }
                val lyricsWithNotice = if (payload.lyrics.contains("©")) {
                    payload.lyrics
                } else {
                    "${payload.lyrics}\n\n${payload.copyright}"
                }
                LyricsHarshEngine.saveManualOrBrowserLyrics(
                    context = appCtx,
                    rawTitle = rawTitle,
                    rawArtist = rawArtist,
                    lyricsText = lyricsWithNotice,
                    sourceLabel = label
                )
            }

            TranscriptionResult.Success(payload)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini lyrics transcription timed out after fallback attempt", e)
            TranscriptionResult.Error("Lyrics transcription timed out. Check your connection and try again.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini lyrics transcription failed", e)
            TranscriptionResult.Error(formatAiError(e, "Gemini lyrics transcription failed."))
        }
    }

    private data class InlineAudio(val bytes: ByteArray, val mimeType: String)

    private fun readLocalAudioBytes(context: Context, trackUri: String?): InlineAudio? {
        val raw = trackUri?.trim().orEmpty()
        if (raw.isBlank()) return null
        if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            return null
        }

        return try {
            val (input, mime) = when {
                raw.startsWith("content://", ignoreCase = true) -> {
                    val uri = Uri.parse(raw)
                    val type = context.contentResolver.getType(uri)?.takeIf { it.startsWith("audio/") }
                        ?: guessAudioMime(raw)
                    val stream = context.contentResolver.openInputStream(uri) ?: return null
                    stream to type
                }
                raw.startsWith("file://", ignoreCase = true) -> {
                    val path = Uri.parse(raw).path ?: return null
                    val file = File(path)
                    if (!file.isFile || file.length() <= 0L || file.length() > MAX_INLINE_AUDIO_BYTES) return null
                    FileInputStream(file) to guessAudioMime(file.name)
                }
                raw.startsWith("/") -> {
                    val file = File(raw)
                    if (!file.isFile || file.length() <= 0L || file.length() > MAX_INLINE_AUDIO_BYTES) return null
                    FileInputStream(file) to guessAudioMime(file.name)
                }
                else -> return null
            }

            input.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_INLINE_AUDIO_BYTES) {
                        return null
                    }
                    out.write(buf, 0, n)
                }
                val bytes = out.toByteArray()
                if (bytes.isEmpty()) null else InlineAudio(bytes, mime)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to read local audio bytes for Gemini transcription: ${t.message}")
            null
        }
    }

    private fun guessAudioMime(nameOrUri: String): String {
        val low = nameOrUri.lowercase(Locale.US)
        return when {
            low.endsWith(".m4a") || low.endsWith(".mp4") || low.endsWith(".aac") -> "audio/mp4"
            low.endsWith(".wav") -> "audio/wav"
            low.endsWith(".ogg") || low.endsWith(".opus") -> "audio/ogg"
            low.endsWith(".flac") -> "audio/flac"
            low.endsWith(".webm") -> "audio/webm"
            else -> "audio/mpeg"
        }
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase(Locale.US)
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private fun formatAiError(e: Exception, fallback: String): String {
        val raw = e.localizedMessage ?: e.message.orEmpty()
        val low = raw.lowercase(Locale.US)
        return if ("app check" in low || "firebaseappcheck" in low || ("403" in low && "token" in low)) {
            "App Check token invalid. Run a registered build with Firebase App Check configured."
        } else {
            raw.ifBlank { fallback }
        }
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel, String) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel, "gemini-4-hydrogen") }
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
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel, "gemini-3.5-flash-lite") }
    }
}
