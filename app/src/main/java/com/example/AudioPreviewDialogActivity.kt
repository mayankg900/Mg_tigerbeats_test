package com.example

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Locale

/**
 * Polished ARMaco Liquid 3D File-Manager Audio Preview Bottom Sheet (ACTION_VIEW & ACTION_SEND).
 * Extracts ID3 metadata & embedded album artwork, offers an interactive SeekBar synced to
 * ArmacoPlaybackService, background toggle, and 1-tap handoff to TigerBeats Studio DAW.
 */
class AudioPreviewDialogActivity : Activity() {
    private var keepBackgroundPlay = true
    private lateinit var playPauseButton: Button
    private lateinit var seekBar: SeekBar
    private lateinit var timeLabel: TextView
    private var audioUri: Uri? = null
    private var resolvedTitle = "Audio Track"
    private var resolvedArtist = "Local Audio"
    private var userSeeking = false

    private val playbackReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            syncPlaybackUi()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun makeRoundedBg(fillHex: String, strokeHex: String, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            setStroke(2, Color.parseColor(strokeHex))
            cornerRadius = radiusPx.toFloat()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.let {
            it.setGravity(Gravity.BOTTOM)
            it.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            it.setBackgroundDrawableResource(android.R.color.transparent)
        }

        audioUri = extractIncomingAudioUri(intent)
        if (audioUri == null) {
            Toast.makeText(this, "No playable audio file found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        if (savedInstanceState != null) {
            keepBackgroundPlay = savedInstanceState.getBoolean("background", true)
        }
        val embeddedArt = resolveAudioMetadata(audioUri)

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(16))
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = makeRoundedBg("#0B0F17", "#4D66E5DF", dp(22))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val artView = ImageView(this).apply {
            contentDescription = resolvedTitle
            scaleType = ImageView.ScaleType.CENTER_CROP
            if (embeddedArt != null) setImageBitmap(embeddedArt) else setImageResource(R.mipmap.ic_launcher)
        }
        val artLp = LinearLayout.LayoutParams(dp(58), dp(58)).apply { marginEnd = dp(14) }
        headerRow.addView(artView, artLp)

        val metaCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleView = TextView(this).apply {
            text = resolvedTitle
            setTextColor(Color.parseColor("#EFFCF5"))
            textSize = 15.5f
            maxLines = 2
        }
        val artistView = TextView(this).apply {
            text = resolvedArtist
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(0, dp(2), 0, 0)
        }
        val badgeView = TextView(this).apply {
            text = "TigerBeats MGarmac-o Audio Engine"
            setTextColor(Color.parseColor("#66E5DF"))
            textSize = 10.5f
            setPadding(0, dp(3), 0, 0)
        }
        metaCol.addView(titleView)
        metaCol.addView(artistView)
        metaCol.addView(badgeView)
        headerRow.addView(metaCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(headerRow)

        seekBar = SeekBar(this).apply {
            max = 1000
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = ArmacoPlaybackService.playbackSnapshot()?.optLong("durationMs", 0L) ?: 0L
                        if (dur > 0L) {
                            val targetMs = (dur * progress / 1000L)
                            timeLabel.text = "${formatMs(targetMs)} / ${formatMs(dur)}"
                        }
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {
                    userSeeking = true
                }

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    userSeeking = false
                    val dur = ArmacoPlaybackService.playbackSnapshot()?.optLong("durationMs", 0L) ?: 0L
                    if (dur > 0L && sb != null) {
                        val targetMs = (dur * sb.progress / 1000L).toInt()
                        startService(
                            Intent(this@AudioPreviewDialogActivity, ArmacoPlaybackService::class.java)
                                .setAction(ArmacoPlaybackService.ACTION_SEEK)
                                .putExtra("position_ms", targetMs)
                        )
                    }
                }
            })
        }
        timeLabel = TextView(this).apply {
            text = "0:00 / 0:00"
            setTextColor(Color.parseColor("#8DA4A7"))
            textSize = 11f
            gravity = Gravity.END
            setPadding(dp(4), dp(2), dp(4), dp(12))
        }
        card.addView(seekBar)
        card.addView(timeLabel)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        playPauseButton = Button(this).apply {
            text = "▶ Play"
            isAllCaps = false
            textSize = 12.5f
            setTextColor(Color.parseColor("#07090E"))
            background = makeRoundedBg("#66E5DF", "#D4FFFA", dp(14))
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) }
        }
        val btnBgToggle = Button(this).apply {
            text = if (keepBackgroundPlay) "BG: ON" else "BG: OFF"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#66E5DF"))
            background = makeRoundedBg("#142438", "#4D66E5DF", dp(14))
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 0.85f).apply { marginEnd = dp(6) }
        }
        val btnOpenDaw = Button(this).apply {
            text = "🎛 Studio"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#EFFCF5"))
            background = makeRoundedBg("#142438", "#4D66E5DF", dp(14))
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        }
        btnRow.addView(playPauseButton)
        btnRow.addView(btnBgToggle)
        btnRow.addView(btnOpenDaw)
        card.addView(btnRow)
        outer.addView(card)
        setContentView(outer)

        if (ArmacoPlaybackService.isLocalAudioUri(audioUri)) {
            if (savedInstanceState == null) startPlayback()
        } else {
            titleView.text = "Unsupported or missing audio URI"
            playPauseButton.isEnabled = false
            btnOpenDaw.isEnabled = false
        }

        playPauseButton.setOnClickListener {
            val state = ArmacoPlaybackService.playbackSnapshot()
            if (ownsTrack(state)) {
                startService(Intent(this, ArmacoPlaybackService::class.java).setAction(ArmacoPlaybackService.ACTION_TOGGLE_PLAY))
            } else {
                startPlayback()
            }
        }

        btnBgToggle.setOnClickListener {
            keepBackgroundPlay = !keepBackgroundPlay
            btnBgToggle.text = if (keepBackgroundPlay) "BG: ON" else "BG: OFF"
            btnBgToggle.setTextColor(Color.parseColor(if (keepBackgroundPlay) "#66E5DF" else "#94A3B8"))
        }

        btnOpenDaw.setOnClickListener {
            val dawIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            audioUri?.let { uri ->
                dawIntent.data = uri
                dawIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                dawIntent.putExtra("open_in_studio_daw", true)
            }
            startActivity(dawIntent)
            finish()
        }
    }

    private fun extractIncomingAudioUri(intent: Intent?): Uri? {
        if (intent == null) return null
        var uri = intent.data
        if (uri == null && intent.action == Intent.ACTION_SEND) {
            uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
        }
        if (uri != null && ArmacoPlaybackService.isPrivateAppFileUri(this, uri)) {
            return null
        }
        if (uri != null && (intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
        }
        return uri
    }

    private fun resolveAudioMetadata(uri: Uri?): Bitmap? {
        if (uri == null) return null
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.trim()?.takeIf { it.isNotEmpty() }?.let { resolvedTitle = it }
                }
            }
        } catch (_: Exception) {}
        if (resolvedTitle == "Audio Track") {
            uri.lastPathSegment?.takeIf { it.isNotBlank() }?.let { resolvedTitle = it }
        }
        val mmr = MediaMetadataRetriever()
        return try {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                mmr.setDataSource(pfd.fileDescriptor)
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.trim()?.takeIf { it.isNotEmpty() }?.let { resolvedTitle = it }
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?.trim()?.takeIf { it.isNotEmpty() }?.let { resolvedArtist = it }
                val artBytes = mmr.embeddedPicture
                if (artBytes != null && artBytes.isNotEmpty()) {
                    BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size)
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("background", keepBackgroundPlay)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            playbackReceiver,
            IntentFilter(ArmacoPlaybackService.ACTION_STATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        syncPlaybackUi()
    }

    override fun onStop() {
        try { unregisterReceiver(playbackReceiver) } catch (_: Exception) {}
        super.onStop()
    }

    private fun ownsTrack(state: JSONObject?): Boolean {
        if (state == null || audioUri == null || audioUri.toString() != state.optString("uri")) return false
        val status = state.optString("state")
        return status != "error" && status != "stopped"
    }

    private fun syncPlaybackUi() {
        val state = ArmacoPlaybackService.playbackSnapshot()
        val owned = ownsTrack(state)
        val playing = owned && (state?.optString("state") == "playing" || state?.optString("state") == "loading")
        playPauseButton.text = if (playing) "❚❚ Pause" else "▶ Play"
        if (owned && state != null && !userSeeking) {
            val pos = state.optLong("positionMs", 0L).coerceAtLeast(0L)
            val dur = state.optLong("durationMs", 0L).coerceAtLeast(0L)
            if (dur > 0L) {
                seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                timeLabel.text = "${formatMs(pos)} / ${formatMs(dur)}"
            }
        }
    }

    private fun formatMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
    }

    private fun startPlayback() {
        val uri = audioUri ?: return
        try {
            ArmacoPlaybackService.openTrack(this, uri, resolvedTitle, resolvedArtist, null, Float.NaN)
        } catch (_: RuntimeException) {
            Toast.makeText(this, "Could not open this local track.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        val uri = audioUri
        if (!keepBackgroundPlay && isFinishing && uri != null && ownsTrack(ArmacoPlaybackService.playbackSnapshot())) {
            val stop = Intent(this, ArmacoPlaybackService::class.java)
                .setAction(ArmacoPlaybackService.ACTION_STOP_CLEAR)
                .putExtra("expected_uri", uri.toString())
            try { startService(stop) } catch (_: RuntimeException) {}
        }
        super.onDestroy()
    }
}
