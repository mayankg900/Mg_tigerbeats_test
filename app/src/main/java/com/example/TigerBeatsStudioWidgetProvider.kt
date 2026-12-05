package com.example

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.RemoteViews

/**
 * Functional Home-Screen Music Widget with live artwork, title, artist, playback status,
 * Previous, Play/Pause, Next, Studio, and YT Converter shortcuts.
 */
class TigerBeatsStudioWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences(PREFS_WIDGET, Context.MODE_PRIVATE)
        val title = prefs.getString("title", "TigerBeats Studio") ?: "TigerBeats Studio"
        val artist = prefs.getString("artist", "Armaco MG Edition") ?: "Armaco MG Edition"
        val status = prefs.getString("status", "Ready") ?: "Ready"
        val isPlaying = prefs.getBoolean("is_playing", false)

        for (widgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(
                widgetId,
                buildRemoteViews(context, title, artist, status, isPlaying, cachedArtwork)
            )
        }
    }

    companion object {
        private const val PREFS_WIDGET = "tigerbeats_widget_state"
        @Volatile
        private var cachedArtwork: Bitmap? = null

        fun updateAllWidgets(
            context: Context,
            title: String?,
            artist: String?,
            status: String?,
            isPlaying: Boolean,
            artwork: Bitmap? = null
        ) {
            try {
                val safeTitle = title ?: "TigerBeats Studio"
                val safeArtist = artist ?: "Armaco MG Edition"
                val safeStatus = status ?: "Ready"
                if (artwork != null || !isPlaying && safeStatus == "Stopped") {
                    cachedArtwork = artwork
                }
                context.getSharedPreferences(PREFS_WIDGET, Context.MODE_PRIVATE).edit()
                    .putString("title", safeTitle)
                    .putString("artist", safeArtist)
                    .putString("status", safeStatus)
                    .putBoolean("is_playing", isPlaying)
                    .apply()

                val mgr = AppWidgetManager.getInstance(context)
                val ids = mgr.getAppWidgetIds(ComponentName(context, TigerBeatsStudioWidgetProvider::class.java))
                for (id in ids) {
                    mgr.updateAppWidget(
                        id,
                        buildRemoteViews(context, safeTitle, safeArtist, safeStatus, isPlaying, cachedArtwork)
                    )
                }
            } catch (_: Exception) {}
        }

        private fun buildRemoteViews(
            context: Context,
            title: String,
            artist: String,
            status: String,
            isPlaying: Boolean,
            artwork: Bitmap?
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_tigerbeats_studio)
            views.setTextViewText(R.id.widget_track_title, title)
            views.setTextViewText(R.id.widget_track_artist, artist)
            views.setTextViewText(R.id.widget_playback_status, status)
            views.setTextViewText(R.id.widget_play_pause, if (isPlaying) "❚❚" else "▶")
            if (artwork != null) {
                views.setImageViewBitmap(R.id.widget_album_art, artwork)
            } else {
                views.setImageViewResource(R.id.widget_album_art, R.mipmap.ic_launcher)
            }

            val playerPi = PendingIntent.getActivity(
                context, 201, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root_container, playerPi)
            views.setOnClickPendingIntent(R.id.widget_open_player, playerPi)

            val converterPi = PendingIntent.getActivity(
                context, 202, Intent(context, ConverterActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_open_converter, converterPi)

            views.setOnClickPendingIntent(
                R.id.widget_previous,
                servicePi(context, ArmacoPlaybackService.ACTION_PREV, 203)
            )
            views.setOnClickPendingIntent(
                R.id.widget_play_pause,
                servicePi(context, ArmacoPlaybackService.ACTION_TOGGLE_PLAY, 204)
            )
            views.setOnClickPendingIntent(
                R.id.widget_next,
                servicePi(context, ArmacoPlaybackService.ACTION_NEXT, 205)
            )
            return views
        }

        private fun servicePi(context: Context, action: String, code: Int): PendingIntent {
            val svc = Intent(context, ArmacoPlaybackService::class.java).setAction(action)
            return PendingIntent.getService(
                context, code, svc, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
