package com.example

import android.media.MediaPlayer
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import android.media.audiofx.PresetReverb
import kotlin.math.ln
import kotlin.math.roundToInt

/** Bounded Android hardware Equalizer + PresetReverb + EarGuard fatigue guard attached to MediaPlayer. */
class ListeningEffects {
    enum class Profile(
        val id: String,
        val rate: Float,
        val tapePitch: Boolean,
        val headroom: Float,
        val room: Short,
        val send: Float,
        val millibels: IntArray
    ) {
        ORIGINAL("original", 1f, false, 1f, PresetReverb.PRESET_NONE, 0f, intArrayOf(0, 0, 0, 0, 0)),
        CINEMA("dolby_cinema", 1f, false, 0.73f, PresetReverb.PRESET_MEDIUMROOM, 0.12f, intArrayOf(260, -130, 30, 150, 170)),
        SLOWED("slowed_reverb", 0.84f, true, 0.77f, PresetReverb.PRESET_MEDIUMHALL, 0.18f, intArrayOf(100, -135, 70, 75, -110)),
        LOFI("lofi_chill", 0.92f, true, 0.82f, PresetReverb.PRESET_SMALLROOM, 0.11f, intArrayOf(80, 165, 35, -250, -570)),
        BASS("bass_boost", 1f, false, 0.65f, PresetReverb.PRESET_NONE, 0f, intArrayOf(360, -100, 0, 40, 70)),
        NIGHTCORE("nightcore", 1.18f, true, 0.81f, PresetReverb.PRESET_SMALLROOM, 0.07f, intArrayOf(80, -80, 30, 105, -30));

        fun gainAt(hz: Float, earGuardEnabled: Boolean): Int {
            var base = when {
                hz <= CENTERS[0] -> millibels[0]
                hz >= CENTERS.last() -> millibels.last()
                else -> {
                    var computed = millibels.last()
                    for (i in 1 until CENTERS.size) {
                        if (hz <= CENTERS[i]) {
                            val mix = ln((hz / CENTERS[i - 1]).toDouble()) / ln((CENTERS[i] / CENTERS[i - 1]).toDouble())
                            computed = (millibels[i - 1] * (1.0 - mix) + millibels[i] * mix).roundToInt()
                            break
                        }
                    }
                    computed
                }
            }
            if (earGuardEnabled && hz >= 3500f) {
                base = base.coerceAtMost(0) - if (hz >= 8000f) 150 else 100
            }
            return base
        }

        companion object {
            private val CENTERS = floatArrayOf(65f, 240f, 1000f, 3200f, 9000f)
            fun fromId(id: String?): Profile? = entries.firstOrNull { it.id == id }
        }
    }

    private var equalizer: Equalizer? = null
    private var reverb: PresetReverb? = null
    var hasEq: Boolean = false
        private set
    var hasRoom: Boolean = false
        private set

    fun apply(player: MediaPlayer, profile: Profile, earGuardEnabled: Boolean) {
        if (profile == Profile.ORIGINAL && !earGuardEnabled) {
            clearRoom(player)
            clearEq()
            return
        }

        try {
            val eq = equalizer ?: Equalizer(0, player.audioSessionId).also { equalizer = it }
            val range = eq.bandLevelRange
            for (band in 0 until eq.numberOfBands) {
                val bandShort = band.toShort()
                val centerHz = eq.getCenterFreq(bandShort) / 1000f
                val gain = profile.gainAt(centerHz, earGuardEnabled)
                val clamped = gain.coerceIn(range[0].toInt(), range[1].toInt()).toShort()
                eq.setBandLevel(bandShort, clamped)
            }
            hasEq = eq.setEnabled(true) == AudioEffect.SUCCESS
            if (!hasEq) clearEq()
        } catch (_: RuntimeException) {
            clearEq()
        }

        if (profile.send == 0f) {
            clearRoom(player)
            return
        }

        try {
            val rev = reverb ?: PresetReverb(0, 0).also { reverb = it }
            rev.preset = profile.room
            if (rev.setEnabled(true) != AudioEffect.SUCCESS) {
                clearRoom(player)
                return
            }
            player.attachAuxEffect(rev.id)
            player.setAuxEffectSendLevel(profile.send)
            hasRoom = true
        } catch (_: RuntimeException) {
            clearRoom(player)
        }
    }

    private fun clearEq() {
        hasEq = false
        try { equalizer?.release() } catch (_: RuntimeException) {}
        equalizer = null
    }

    private fun clearRoom(player: MediaPlayer) {
        hasRoom = false
        reverb?.let { rev ->
            try {
                player.setAuxEffectSendLevel(0f)
                player.attachAuxEffect(0)
            } catch (_: RuntimeException) {}
            try { rev.release() } catch (_: RuntimeException) {}
        }
        reverb = null
    }

    fun release(player: MediaPlayer) {
        clearRoom(player)
        clearEq()
    }
}
