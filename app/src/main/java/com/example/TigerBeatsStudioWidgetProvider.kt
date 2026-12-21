package com.example

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.widget.RemoteViews
import androidx.annotation.DrawableRes
import java.util.concurrent.Executors

/**
 * ARMaco Liquid 3D Home-Screen Music Widget with live rounded artwork, dynamic Liquid theme sync
 * across all 5 Studio themes, Android 7.1 (API 25) through Android 16 safe raster/bitmap icons,
 * foreground-safe PendingIntents, and 1-tap Studio / YouTube Converter shortcuts.
 */
class TigerBeatsStudioWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        refreshAllWidgets(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_REFRESH) {
            refreshAllWidgets(context)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        onUpdate(context, appWidgetManager, intArrayOf(appWidgetId))
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        val appCtx = context.applicationContext
        val idsCopy = appWidgetIds.copyOf()
        try {
            val prefs = appCtx.getSharedPreferences(PREFS_WIDGET, Context.MODE_PRIVATE)
            val title = prefs.getString("title", "TigerBeats Studio") ?: "TigerBeats Studio"
            val artist = prefs.getString("artist", "ARMaco MG Edition") ?: "ARMaco MG Edition"
            val status = prefs.getString("status", "Ready") ?: "Ready"
            val isPlaying = prefs.getBoolean("is_playing", false)
            val spec = LiquidThemePalette.forContext(appCtx)
            val views = buildRemoteViews(appCtx, title, artist, status, isPlaying, cachedArtwork, spec)
            for (widgetId in idsCopy) {
                appWidgetManager.updateAppWidget(widgetId, views)
            }
        } catch (_: Throwable) {
            // Minimal API 25-safe fallback so the widget always stays visible on home screen
            try {
                val fallback = RemoteViews(appCtx.packageName, R.layout.widget_tigerbeats_studio)
                for (widgetId in idsCopy) {
                    appWidgetManager.updateAppWidget(widgetId, fallback)
                }
            } catch (_: Throwable) {}
        }
    }

    companion object {
        const val ACTION_WIDGET_REFRESH = "com.example.ACTION_WIDGET_REFRESH"
        internal const val PREFS_WIDGET = "tigerbeats_widget_state"

        @Volatile
        private var cachedArtwork: Bitmap? = null

        internal fun latestArtwork(): Bitmap? = cachedArtwork

        fun ensureWidgetReceiversEnabled(context: Context) {
            try {
                val appCtx = context.applicationContext
                val pm = appCtx.packageManager
                listOf(
                    ComponentName(appCtx, TigerBeatsStudioWidgetProvider::class.java),
                    ComponentName(appCtx, TigerBeatsMiniWidgetProvider::class.java)
                ).forEach { cn ->
                    pm.setComponentEnabledSetting(
                        cn,
                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        android.content.pm.PackageManager.DONT_KILL_APP
                    )
                }
            } catch (_: Throwable) {}
        }

        private val widgetExecutor = Executors.newSingleThreadExecutor { r ->
            Thread({
                try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}
                r.run()
            }, "tb-widget-worker").apply { isDaemon = true }
        }

        fun refreshAllWidgets(context: Context) {
            val appCtx = context.applicationContext
            widgetExecutor.execute {
                try {
                    val mgr = AppWidgetManager.getInstance(appCtx)
                    val prefs = appCtx.getSharedPreferences(PREFS_WIDGET, Context.MODE_PRIVATE)
                    val title = prefs.getString("title", "TigerBeats Studio") ?: "TigerBeats Studio"
                    val artist = prefs.getString("artist", "MG ARMAC-O Edition") ?: "MG ARMAC-O Edition"
                    val status = prefs.getString("status", "Ready") ?: "Ready"
                    val isPlaying = prefs.getBoolean("is_playing", false)
                    val spec = LiquidThemePalette.forContext(appCtx)
                    val ids = mgr.getAppWidgetIds(ComponentName(appCtx, TigerBeatsStudioWidgetProvider::class.java))
                    if (ids.isNotEmpty()) {
                        val views = buildRemoteViews(appCtx, title, artist, status, isPlaying, cachedArtwork, spec)
                        for (id in ids) {
                            mgr.updateAppWidget(id, views)
                        }
                    }
                    TigerBeatsMiniWidgetProvider.updateWidgets(appCtx, title, artist, isPlaying, cachedArtwork, spec)
                } catch (_: Throwable) {}
            }
        }

        fun updateAllWidgets(
            context: Context,
            title: String?,
            artist: String?,
            status: String?,
            isPlaying: Boolean,
            artwork: Bitmap? = null
        ) {
            try {
                val appCtx = context.applicationContext
                val safeTitle = title?.takeIf { it.isNotBlank() } ?: "TigerBeats Studio"
                val safeArtist = artist?.takeIf { it.isNotBlank() } ?: "MG ARMAC-O Edition"
                val safeStatus = status?.takeIf { it.isNotBlank() } ?: "Ready"
                if (artwork != null || (!isPlaying && safeStatus.equals("Stopped", ignoreCase = true))) {
                    cachedArtwork = artwork
                }
                val artSnapshot = cachedArtwork
                appCtx.getSharedPreferences(PREFS_WIDGET, Context.MODE_PRIVATE).edit()
                    .putString("title", safeTitle)
                    .putString("artist", safeArtist)
                    .putString("status", safeStatus)
                    .putBoolean("is_playing", isPlaying)
                    .apply()

                widgetExecutor.execute {
                    try {
                        val mgr = AppWidgetManager.getInstance(appCtx)
                        val spec = LiquidThemePalette.forContext(appCtx)
                        val ids = mgr.getAppWidgetIds(ComponentName(appCtx, TigerBeatsStudioWidgetProvider::class.java))
                        if (ids.isNotEmpty()) {
                            val views = buildRemoteViews(appCtx, safeTitle, safeArtist, safeStatus, isPlaying, artSnapshot, spec)
                            for (id in ids) {
                                mgr.updateAppWidget(id, views)
                            }
                        }
                        TigerBeatsMiniWidgetProvider.updateWidgets(appCtx, safeTitle, safeArtist, isPlaying, artSnapshot, spec)
                    } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {}
        }

        internal fun renderTintedPngIcon(context: Context, @DrawableRes resId: Int, tintColor: Int): Bitmap? {
            return try {
                val src = BitmapFactory.decodeResource(context.resources, resId) ?: return null
                val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = PorterDuffColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
                }
                canvas.drawBitmap(src, 0f, 0f, paint)
                if (src !== out) src.recycle()
                out
            } catch (_: Throwable) {
                null
            }
        }

        internal fun buildRemoteViews(
            context: Context,
            title: String,
            artist: String,
            status: String,
            isPlaying: Boolean,
            artwork: Bitmap?,
            spec: LiquidThemePalette.Spec = LiquidThemePalette.forContext(context)
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_tigerbeats_studio)

            // Sync Liquid 3D theme surfaces, glass rims, badges, and contrast text
            views.setInt(R.id.widget_root_container, "setBackgroundResource", spec.widgetBgRes)
            views.setInt(R.id.widget_playback_status, "setBackgroundResource", spec.widgetBadgeBgRes)
            views.setInt(R.id.widget_play_pause, "setBackgroundResource", spec.widgetPlayBtnRes)
            views.setInt(R.id.widget_previous, "setBackgroundResource", spec.widgetSecondaryBtnRes)
            views.setInt(R.id.widget_next, "setBackgroundResource", spec.widgetSecondaryBtnRes)
            views.setInt(R.id.widget_open_player, "setBackgroundResource", spec.widgetSecondaryBtnRes)
            views.setInt(R.id.widget_open_converter, "setBackgroundResource", spec.widgetSecondaryBtnRes)

            views.setTextViewText(R.id.widget_brand_tag, "ARMACO · ${spec.displayLabel.uppercase()}")
            views.setTextColor(R.id.widget_brand_tag, spec.accentColor)
            views.setTextViewText(R.id.widget_track_title, title)
            views.setTextColor(R.id.widget_track_title, spec.titleColor)
            views.setTextViewText(R.id.widget_track_artist, artist)
            views.setTextColor(R.id.widget_track_artist, spec.subtitleColor)
            views.setTextViewText(R.id.widget_playback_status, status.uppercase())
            views.setTextColor(R.id.widget_playback_status, spec.badgeTextColor)
            views.setTextColor(R.id.widget_open_player, spec.iconTintColor)
            views.setTextColor(R.id.widget_open_converter, spec.iconTintColor)

            // Pre-tinted raster Bitmaps instead of VectorDrawables or RemoteViews setColorFilter
            // so Android 7.1 (API 25) launchers render every transport button crisply without ActionException
            val playRes = if (isPlaying) R.drawable.ic_widget_pause_png else R.drawable.ic_widget_play_png
            renderTintedPngIcon(context, playRes, spec.playIconTintColor)?.let {
                views.setImageViewBitmap(R.id.widget_play_pause, it)
            } ?: views.setImageViewResource(R.id.widget_play_pause, playRes)

            renderTintedPngIcon(context, R.drawable.ic_widget_prev_png, spec.iconTintColor)?.let {
                views.setImageViewBitmap(R.id.widget_previous, it)
            } ?: views.setImageViewResource(R.id.widget_previous, R.drawable.ic_widget_prev_png)

            renderTintedPngIcon(context, R.drawable.ic_widget_next_png, spec.iconTintColor)?.let {
                views.setImageViewBitmap(R.id.widget_next, it)
            } ?: views.setImageViewResource(R.id.widget_next, R.drawable.ic_widget_next_png)

            views.setImageViewResource(R.id.widget_open_youtube, R.drawable.ic_widget_yt_png)

            // Rounded Liquid 3D artwork kept compact (144px) for Android 7.1 Binder memory safety
            val artSource = artwork ?: LiquidThemePalette.createFallbackArtwork(context, spec)
            val roundedArt = try {
                LiquidThemePalette.createRoundedBitmap(artSource, 144, 28f)
            } catch (_: Throwable) {
                artSource
            }
            views.setImageViewBitmap(R.id.widget_album_art, roundedArt)

            val playerIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val playerPi = PendingIntent.getActivity(
                context, 201, playerIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root_container, playerPi)
            views.setOnClickPendingIntent(R.id.widget_open_player, playerPi)

            val converterIntent = Intent(context, ConverterActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val converterPi = PendingIntent.getActivity(
                context, 202, converterIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_open_converter, converterPi)

            val youtubeAppIntent = Intent(context, YouTubeActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val youtubeAppPi = PendingIntent.getActivity(
                context, 206, youtubeAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_open_youtube, youtubeAppPi)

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
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                svc.putExtra(ArmacoPlaybackService.EXTRA_FOREGROUND_START, true)
                PendingIntent.getForegroundService(context, code, svc, flags)
            } else {
                PendingIntent.getService(context, code, svc, flags)
            }
        }
    }
}
