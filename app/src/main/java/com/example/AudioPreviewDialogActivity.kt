package com.example

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * File-Manager Audio Opening Activity (ACTION_VIEW & ACTION_SEND for audio files).
 * Extracts ID3 metadata and embedded artwork safely via ContentResolver + MediaMetadataRetriever
 * and delegates background playback to ArmacoPlaybackService.
 */
class AudioPreviewDialogActivity : Activity() {
    private var keepBackgroundPlay = true
    private lateinit var playPauseButton: Button
    private var audioUri: Uri? = null
    private var resolvedTitle = "Audio Track"
    private var resolvedArtist = "Local Audio"

    private val playbackReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            syncPlaybackButton()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.let {
            it.setGravity(Gravity.BOTTOM)
            it.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        }

        audioUri = extractIncomingAudioUri(intent)
        if (savedInstanceState != null) {
            keepBackgroundPlay = savedInstanceState.getBoolean("background", true)
        }
        val embeddedArt = resolveAudioMetadata(audioUri)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 40, 48, 48)
            setBackgroundColor(0xFF0E1326.toInt())
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val artView = ImageView(this).apply {
            if (embeddedArt != null) setImageBitmap(embeddedArt) else setImageResource(R.mipmap.ic_launcher)
        }
        val artLp = LinearLayout.LayoutParams(128, 128).apply { marginEnd = 28 }
        headerRow.addView(artView, artLp)

        val metaCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val titleView = TextView(this).apply {
            text = resolvedTitle
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 16f
        }
        val artistView = TextView(this).apply {
            text = resolvedArtist
            setTextColor(0xFF94A3B8.toInt())
            textSize = 12f
        }
        metaCol.addView(titleView)
        metaCol.addView(artistView)
        headerRow.addView(metaCol)
        root.addView(headerRow)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 28, 0, 0)
        }
        playPauseButton = Button(this).apply { text = "▶ Play" }
        val btnBgToggle = Button(this).apply {
            text = if (keepBackgroundPlay) "Background: ON" else "Background: OFF"
        }
        val btnOpenDaw = Button(this).apply { text = "Open in Studio DAW" }
        btnRow.addView(playPauseButton)
        btnRow.addView(btnBgToggle)
        btnRow.addView(btnOpenDaw)
        root.addView(btnRow)
        setContentView(root)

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
            btnBgToggle.text = if (keepBackgroundPlay) "Background: ON" else "Background: OFF"
        }

        btnOpenDaw.setOnClickListener {
            val dawIntent = Intent(this, MainActivity::class.java)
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
        if (resolvedTitle == "Audio Track" && uri.lastPathSegment != null) {
            resolvedTitle = uri.lastPathSegment!!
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
        syncPlaybackButton()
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

    private fun syncPlaybackButton() {
        val state = ArmacoPlaybackService.playbackSnapshot()
        val playing = ownsTrack(state) && (state?.optString("state") == "playing" || state?.optString("state") == "loading")
        playPauseButton.text = if (playing) "❚❚ Pause" else "▶ Play"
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
