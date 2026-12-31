package com.example

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/**
 * Entry activity for launching the YouTube Hub / Converter from the Home-Screen Widget
 * or Android Share sheet (ACTION_SEND text/plain URL).
 */
class ConverterActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ArmacoPlaybackService.isPrivateAppFileUri(this, intent?.data)) {
            finish()
            return
        }
        val launch = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("open_converter_tab", true)
            val sharedText = intent?.getStringExtra(Intent.EXTRA_TEXT)?.trim()
            if (!sharedText.isNullOrEmpty()) {
                val extractedUrl = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(sharedText)?.value
                    ?.trimEnd('.', ',', ')', ']', '"', '\'')
                    ?: sharedText
                val candidateUri = runCatching { Uri.parse(extractedUrl) }.getOrNull()
                if (!ArmacoPlaybackService.isPrivateAppFileUri(this@ConverterActivity, candidateUri)) {
                    val cleanUrl = MediaLink.canonicalOrDirectMedia(extractedUrl) ?: sharedText
                    putExtra("shared_youtube_url", cleanUrl)
                }
            }
        }
        startActivity(launch)
        finish()
    }
}
