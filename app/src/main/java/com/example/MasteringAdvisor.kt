package com.example

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/**
 * Deterministic On-Device Acoustic Mastering Engineer for Studio's "Make It Hit" analyzer.
 * Parses measured LUFS/RMS/True-Peak/Crest/Section-Energy telemetry and produces concrete,
 * platform-calibrated mastering recommendations without uploading any user audio.
 */
object MasteringAdvisor {

    fun analyzeMetricsJson(payloadJson: String?): String {
        if (payloadJson.isNullOrBlank()) {
            return "Load an audio track and render at least one Make It Hit take first to generate mastering advice."
        }
        val obj = try {
            JSONObject(payloadJson)
        } catch (_: Exception) {
            return "Could not read audio telemetry. Re-analyze the track in Studio."
        }

        val durationSec = obj.optDouble("durationSeconds", Double.NaN)
        val lufs = obj.optDouble("integratedLufs", obj.optDouble("rmsDbfs", Double.NaN))
        val truePeak = obj.optDouble("truePeakDbtp", obj.optDouble("samplePeakDbfs", Double.NaN))
        val crest = obj.optDouble("crestFactorDb", Double.NaN)
        val bpm = obj.optDouble("bpm", Double.NaN)
        val takes = obj.optJSONArray("takes")

        val parts = ArrayList<String>()

        if (lufs.isFinite()) {
            val deltaToStreaming = -14.0 - lufs
            val loudnessVerdict = when {
                lufs > -8.5 -> String.format(
                    Locale.US,
                    "Very hot master (%.1f LUFS): streaming platforms will turn this down by %.1f dB. Pull master trim back 1.5-2.5 dB to preserve transient punch.",
                    lufs, abs(deltaToStreaming)
                )
                lufs in -15.5..-12.5 -> String.format(
                    Locale.US,
                    "Sweet-spot streaming loudness (%.1f LUFS): sits right at the -14 LUFS Spotify/YouTube target with minimal normalization.",
                    lufs
                )
                lufs < -18.0 -> String.format(
                    Locale.US,
                    "Quiet master (%.1f LUFS): add +%.1f dB makeup gain with the limiter ceiling at -1.0 dBTP so playback matches commercial tracks.",
                    lufs, minOf(6.0, deltaToStreaming)
                )
                else -> String.format(
                    Locale.US,
                    "Punchy loudness (%.1f LUFS): competitive for club/headphones while staying controlled for streaming.",
                    lufs
                )
            }
            parts.add(loudnessVerdict)
        }

        if (truePeak.isFinite()) {
            val ceilingAdvice = when {
                truePeak > -0.3 -> String.format(
                    Locale.US,
                    "True-peak warning (%.2f dBTP): risk of MP3/AAC inter-sample clipping — set limiter ceiling to -1.0 dBTP before exporting.",
                    truePeak
                )
                truePeak in -1.2..-0.3 -> String.format(
                    Locale.US,
                    "True-peak ceiling (%.2f dBTP) is clean for WAV/FLAC; -1.0 dBTP gives extra safety for 192-320 kbps MP3.",
                    truePeak
                )
                else -> String.format(
                    Locale.US,
                    "Clean headroom (%.2f dBTP peak) with zero clipping risk.",
                    truePeak
                )
            }
            parts.add(ceilingAdvice)
        }

        if (crest.isFinite()) {
            val dynAdvice = when {
                crest < 6.0 -> String.format(
                    Locale.US,
                    "Crest factor %.1f dB is tightly compressed — reduce glue compression ratio or open attack to 20-30 ms so drums breathe.",
                    crest
                )
                crest > 14.5 -> String.format(
                    Locale.US,
                    "Crest factor %.1f dB is wide/acoustic — gentle 2:1 bus compression (-2 dB GR) will lock vocals and kick together.",
                    crest
                )
                else -> String.format(
                    Locale.US,
                    "Balanced dynamic range (%.1f dB crest factor).",
                    crest
                )
            }
            parts.add(dynAdvice)
        }

        recommendBestTake(takes)?.let { parts.add(it) }

        if (parts.isEmpty()) {
            val durStr = if (durationSec.isFinite() && durationSec > 0) {
                String.format(Locale.US, " (%.0fs track)", durationSec)
            } else ""
            val bpmStr = if (bpm.isFinite() && bpm > 0) {
                String.format(Locale.US, " at %.0f BPM", bpm)
            } else ""
            return "On-Device Mastering Check$durStr$bpmStr: target -14 LUFS integrated loudness, -1.0 dBTP ceiling, and enable EarGuard on headphones for fatigue-free highs."
        }

        return parts.joinToString(" ")
    }

    private fun recommendBestTake(takes: JSONArray?): String? {
        if (takes == null || takes.length() == 0) return null
        var bestTakeLabel: String? = null
        var bestPreset = ""
        var bestScore = Double.NEGATIVE_INFINITY

        for (i in 0 until takes.length()) {
            val t = takes.optJSONObject(i) ?: continue
            val letter = t.optString("take").ifBlank { continue }
            val preset = t.optString("preset").ifBlank { "take" }
            val rms = t.optDouble("rmsDbfs", Double.NaN)
            val peak = t.optDouble("samplePeakDbfs", Double.NaN)
            if (!rms.isFinite()) continue
            val closenessToTarget = -abs(rms - (-13.5))
            val clipPenalty = if (peak.isFinite() && peak > -0.3) -4.0 else 0.0
            val score = closenessToTarget + clipPenalty
            if (score > bestScore) {
                bestScore = score
                bestTakeLabel = letter
                bestPreset = preset
            }
        }
        return bestTakeLabel?.let {
            "Best balanced take right now: Take $it ($bestPreset)."
        }
    }
}
