package com.example

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews

/**
 * Compact 4x1 TigerBeats Liquid 3D Home-Screen Bar Widget.
 * Sized specifically so Android 7.1 (API 25) through Android 16 launchers always display it cleanly
 * in the Widget Hub even on compact 4x4 grids.
 */
class TigerBeatsMiniWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        TigerBeatsStudioWidgetProvider.refreshAllWidgets(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == TigerBeatsStudioWidgetProvider.ACTION_WIDGET_REFRESH) {
            TigerBeatsStudioWidgetProvider.refreshAllWidgets(context)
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
        try {
            val prefs = appCtx.getSharedPreferences(TigerBeatsStudioWidgetProvider.PREFS_WIDGET, Context.MODE_PRIVATE)
            val title = prefs.getString("title", "TigerBeats Studio") ?: "TigerBeats Studio"
            val artist = prefs.getString("artist", "MG ARMAC-O Edition") ?: "MG ARMAC-O Edition"
            val isPlaying = prefs.getBoolean("is_playing", false)
            val spec = LiquidThemePalette.forContext(appCtx)
            val views = buildMiniRemoteViews(appCtx, title, artist, isPlaying, TigerBeatsStudioWidgetProvider.latestArtwork(), spec)
            for (widgetId in appWidgetIds) {
                appWidgetManager.updateAppWidget(widgetId, views)
            }
        } catch (_: Throwable) {
            try {
                val fallback = RemoteViews(appCtx.packageName, R.layout.widget_tigerbeats_mini)
                for (widgetId in appWidgetIds) {
                    appWidgetManager.updateAppWidget(widgetId, fallback)
                }
            } catch (_: Throwable) {}
        }
    }

    companion object {
        internal fun updateWidgets(
            context: Context,
            title: String,
            artist: String,
            isPlaying: Boolean,
            artwork: Bitmap?,
            spec: LiquidThemePalette.Spec
        ) {
            try {
                val appCtx = context.applicationContext
                val mgr = AppWidgetManager.getInstance(appCtx)
                val ids = mgr.getAppWidgetIds(ComponentName(appCtx, TigerBeatsMiniWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val views = buildMiniRemoteViews(appCtx, title, artist, isPlaying, artwork, spec)
                for (id in ids) {
                    mgr.updateAppWidget(id, views)
                }
            } catch (_: Throwable) {}
        }

        internal fun buildMiniRemoteViews(
            context: Context,
            title: String,
            artist: String,
            isPlaying: Boolean,
            artwork: Bitmap?,
            spec: LiquidThemePalette.Spec
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_tigerbeats_mini)
            views.setInt(R.id.mini_widget_root, "setBackgroundResource", spec.widgetBgRes)
            views.setInt(R.id.mini_widget_play, "setBackgroundResource", spec.widgetPlayBtnRes)
            views.setInt(R.id.mini_widget_prev, "setBackgroundResource", spec.widgetSecondaryBtnRes)
            views.setInt(R.id.mini_widget_next, "setBackgroundResource", spec.widgetSecondaryBtnRes)

            views.setTextViewText(R.id.mini_widget_title, title)
            views.setTextColor(R.id.mini_widget_title, spec.titleColor)
            views.setTextViewText(R.id.mini_widget_sub, artist)
            views.setTextColor(R.id.mini_widget_sub, spec.accentColor)

            val playRes = if (isPlaying) R.drawable.ic_widget_pause_png else R.drawable.ic_widget_play_png
            TigerBeatsStudioWidgetProvider.renderTintedPngIcon(context, playRes, spec.playIconTintColor)?.let {
                views.setImageViewBitmap(R.id.mini_widget_play, it)
            } ?: views.setImageViewResource(R.id.mini_widget_play, playRes)

            TigerBeatsStudioWidgetProvider.renderTintedPngIcon(context, R.drawable.ic_widget_prev_png, spec.iconTintColor)?.let {
                views.setImageViewBitmap(R.id.mini_widget_prev, it)
            } ?: views.setImageViewResource(R.id.mini_widget_prev, R.drawable.ic_widget_prev_png)

            TigerBeatsStudioWidgetProvider.renderTintedPngIcon(context, R.drawable.ic_widget_next_png, spec.iconTintColor)?.let {
                views.setImageViewBitmap(R.id.mini_widget_next, it)
            } ?: views.setImageViewResource(R.id.mini_widget_next, R.drawable.ic_widget_next_png)

            val artSource = artwork ?: LiquidThemePalette.createFallbackArtwork(context, spec)
            val roundedArt = try {
                LiquidThemePalette.createRoundedBitmap(artSource, 112, 22f)
            } catch (_: Throwable) {
                artSource
            }
            views.setImageViewBitmap(R.id.mini_widget_art, roundedArt)

            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openPi = PendingIntent.getActivity(
                context, 221, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.mini_widget_root, openPi)
            views.setOnClickPendingIntent(R.id.mini_widget_prev, servicePi(context, ArmacoPlaybackService.ACTION_PREV, 222))
            views.setOnClickPendingIntent(R.id.mini_widget_play, servicePi(context, ArmacoPlaybackService.ACTION_TOGGLE_PLAY, 223))
            views.setOnClickPendingIntent(R.id.mini_widget_next, servicePi(context, ArmacoPlaybackService.ACTION_NEXT, 224))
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
