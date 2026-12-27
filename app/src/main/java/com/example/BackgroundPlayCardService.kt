package com.example

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Shared preferences + lifecycle controller for TigerBeats Studio Background Play
 * and the theme-synced floating Background Playback Management Card.
 *
 * Works seamlessly across:
 * - Native ExoPlayer playback (local songs, streams, queue)
 * - WebAudio Studio Mix / live mixing sessions
 * - Inbuilt YouTube Round Disc background audio
 */
object BackgroundPlayCardController {
    const val PREFS_NAME = "tigerbeats_bg_play_prefs"
    private const val KEY_BG_PLAY_ENABLED = "bg_play_enabled"
    private const val KEY_AUTO_CARD_ON_LEAVE = "auto_card_on_leave"
    private const val KEY_CARD_X_PX = "card_x_px"
    private const val KEY_CARD_Y_PX = "card_y_px"
    private const val KEY_COLLAPSED = "card_collapsed"

    @Volatile var isCardShowing: Boolean = false
        internal set

    @Volatile var lastYtDiscActive: Boolean = false
    @Volatile var lastYtDiscPlaying: Boolean = false
    @Volatile var lastYtDiscTitle: String = "YouTube Audio"
    @Volatile var lastYtDiscAuthor: String = "TigerBeats Disc"
    @Volatile var lastYtDiscPosSec: Double = 0.0
    @Volatile var lastYtDiscDurSec: Double = 0.0

    @Volatile var lastWebAudioPlaying: Boolean = false
    @Volatile var lastWebAudioTitle: String = "Studio Mix"
    @Volatile var lastWebAudioArtist: String = "MGarmac-o Live Mix"

    @Volatile private var dismissedForCurrentBackground: Boolean = false

    fun isBackgroundPlayEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BG_PLAY_ENABLED, true)

    fun isAutoCardOnLeaveEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_CARD_ON_LEAVE, true)

    fun isCollapsed(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_COLLAPSED, false)

    fun setBackgroundPlayEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_BG_PLAY_ENABLED, enabled)
            .apply()
        if (!enabled) {
            hideCard(app)
        }
    }

    fun setAutoCardOnLeave(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_CARD_ON_LEAVE, enabled)
            .apply()
        if (!enabled && isCardShowing) {
            hideCard(app)
        }
    }

    internal fun setCollapsed(context: Context, collapsed: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_COLLAPSED, collapsed)
            .apply()
    }

    internal fun savePosition(context: Context, xPx: Int, yPx: Int) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_CARD_X_PX, xPx)
            .putInt(KEY_CARD_Y_PX, yPx)
            .apply()
    }

    internal fun savedPosition(context: Context): Pair<Int, Int> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val dm = context.resources.displayMetrics
        val defaultY = (dm.density * 116f).roundToInt()
        return prefs.getInt(KEY_CARD_X_PX, 0) to prefs.getInt(KEY_CARD_Y_PX, defaultY)
    }

    fun hasOverlayPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context.applicationContext)
        } else true

    fun requestOverlayPermission(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    fun updateWebAudioState(active: Boolean, title: String?, artist: String?) {
        lastWebAudioPlaying = active
        if (!title.isNullOrBlank()) lastWebAudioTitle = title.trim().take(120)
        if (!artist.isNullOrBlank()) lastWebAudioArtist = artist.trim().take(90)
    }

    fun updateYtDiscState(
        active: Boolean,
        playing: Boolean,
        title: String?,
        author: String?,
        posSec: Double,
        durSec: Double
    ) {
        lastYtDiscActive = active
        lastYtDiscPlaying = playing
        if (!title.isNullOrBlank()) lastYtDiscTitle = title.trim().take(120)
        if (!author.isNullOrBlank()) lastYtDiscAuthor = author.trim().take(90)
        if (posSec.isFinite() && posSec >= 0.0) lastYtDiscPosSec = posSec
        if (durSec.isFinite() && durSec >= 0.0) lastYtDiscDurSec = durSec
    }

    /** Called when MainActivity enters the background (onUserLeaveHint / onStop). */
    fun onAppBackgrounded(
        context: Context,
        webAudioActive: Boolean,
        ytDiscPlaying: Boolean,
        ytDiscTitle: String? = null,
        ytDiscAuthor: String? = null,
        ytDiscPosSec: Double = 0.0,
        ytDiscDurSec: Double = 0.0
    ): Boolean {
        val app = context.applicationContext
        lastWebAudioPlaying = webAudioActive || ArmacoPlaybackService.webAudioKeepAliveRunning
        if (ytDiscPlaying || !ytDiscTitle.isNullOrBlank()) {
            updateYtDiscState(
                active = ytDiscPlaying,
                playing = ytDiscPlaying,
                title = ytDiscTitle,
                author = ytDiscAuthor,
                posSec = ytDiscPosSec,
                durSec = ytDiscDurSec
            )
        }
        if (dismissedForCurrentBackground) return false
        if (!isBackgroundPlayEnabled(app) || !isAutoCardOnLeaveEnabled(app)) return false
        val anyPlaying = ArmacoPlaybackService.isAnyPlaybackActive() || lastWebAudioPlaying || lastYtDiscPlaying
        if (!anyPlaying) return false
        if (!hasOverlayPermission(app)) return false
        return showCard(app, forceExpand = false)
    }

    /** Called when MainActivity resumes to foreground — hides floating overlay so app UI stays clean. */
    fun onAppForegrounded(context: Context) {
        dismissedForCurrentBackground = false
        if (isCardShowing) {
            hideCard(context.applicationContext)
        }
    }

    fun showCard(context: Context, forceExpand: Boolean = false): Boolean {
        val app = context.applicationContext
        if (!hasOverlayPermission(app)) return false
        dismissedForCurrentBackground = false
        if (forceExpand) {
            setCollapsed(app, false)
        }
        val intent = Intent(app, BackgroundPlayCardService::class.java).apply {
            action = BackgroundPlayCardService.ACTION_SHOW
            putExtra("force_expand", forceExpand)
        }
        return try {
            ContextCompat.startForegroundService(app, intent)
            true
        } catch (_: Throwable) {
            runCatching { app.startService(intent); true }.getOrDefault(false)
        }
    }

    fun hideCard(context: Context, userDismissed: Boolean = false) {
        if (userDismissed) {
            dismissedForCurrentBackground = true
        }
        val app = context.applicationContext
        runCatching {
            app.stopService(Intent(app, BackgroundPlayCardService::class.java))
        }
        isCardShowing = false
    }

    fun refreshIfShowing(context: Context) {
        if (!isCardShowing) return
        val app = context.applicationContext
        runCatching {
            app.startService(
                Intent(app, BackgroundPlayCardService::class.java)
                    .setAction(BackgroundPlayCardService.ACTION_REFRESH)
            )
        }
    }

    fun statusJson(context: Context): JSONObject {
        val app = context.applicationContext
        val bgOn = isBackgroundPlayEnabled(app)
        val autoCard = isAutoCardOnLeaveEnabled(app)
        val hasPerm = hasOverlayPermission(app)
        val mode = when {
            isCardShowing -> "active"
            !bgOn -> "off"
            !hasPerm -> "needs_permission"
            autoCard -> "ready"
            else -> "manual"
        }
        return JSONObject()
            .put("bgPlayEnabled", bgOn)
            .put("autoCardOnLeave", autoCard)
            .put("hasOverlayPermission", hasPerm)
            .put("cardShowing", isCardShowing)
            .put("mode", mode)
    }
}

/**
 * Theme-synced floating Liquid Glass playback management card overlay.
 * Automatically floats at a balanced, user-friendly size when the user leaves TigerBeats Studio
 * while a song, WebAudio Studio Mix, or YouTube Round Disc is playing.
 */
class BackgroundPlayCardService : Service() {

    private var windowManager: WindowManager? = null
    private var rootView: View? = null
    private var rootParams: WindowManager.LayoutParams? = null
    private val handler = Handler(Looper.getMainLooper())
    private var mixShimmerAnimator: ValueAnimator? = null

    private var isCollapsedState: Boolean = false
    private var activeThemeId: String = ""

    // Expanded card view refs
    private var artImageView: ImageView? = null
    private var statusBadgeText: TextView? = null
    private var statusDotView: View? = null
    private var chipText: TextView? = null
    private var titleText: TextView? = null
    private var artistText: TextView? = null
    private var progressFillView: View? = null
    private var progressTrackView: FrameLayout? = null
    private var timeLeftText: TextView? = null
    private var timeRightText: TextView? = null
    private var playPauseBtnText: TextView? = null
    private var playPauseBtnBg: GradientDrawable? = null
    private var prevBtn: TextView? = null
    private var nextBtn: TextView? = null

    // Collapsed pill view refs
    private var pillDotView: View? = null
    private var pillTitleText: TextView? = null
    private var pillTagText: TextView? = null

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handler.post { refreshContent() }
        }
    }

    private val uiTick = object : Runnable {
        override fun run() {
            if (rootView != null) {
                refreshContent()
                handler.postDelayed(this, 1_000L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        createChannel()
        val filter = IntentFilter(ArmacoPlaybackService.ACTION_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(stateReceiver, filter)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            BackgroundPlayCardController.hideCard(this, userDismissed = false)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureForeground()

        if (!BackgroundPlayCardController.hasOverlayPermission(this)) {
            BackgroundPlayCardController.isCardShowing = false
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.getBooleanExtra("force_expand", false) == true) {
            isCollapsedState = false
            BackgroundPlayCardController.setCollapsed(this, false)
        } else if (rootView == null) {
            isCollapsedState = BackgroundPlayCardController.isCollapsed(this)
        }

        val currentTheme = LiquidThemePalette.currentThemeId(this)
        if (rootView == null || activeThemeId != currentTheme) {
            activeThemeId = currentTheme
            rebuildOverlayView()
        } else {
            refreshContent()
        }
        BackgroundPlayCardController.isCardShowing = true
        handler.removeCallbacks(uiTick)
        handler.postDelayed(uiTick, 1_000L)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        mixShimmerAnimator?.cancel()
        mixShimmerAnimator = null
        try { unregisterReceiver(stateReceiver) } catch (_: Throwable) {}
        removeOverlayView()
        BackgroundPlayCardController.isCardShowing = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Floating Playback Card", NotificationManager.IMPORTANCE_MIN).apply {
                        setSound(null, null)
                        enableVibration(false)
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun ensureForeground() {
        val openIntent = PendingIntent.getActivity(
            this,
            301,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val hideIntent = PendingIntent.getService(
            this,
            302,
            Intent(this, BackgroundPlayCardService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val spec = LiquidThemePalette.forContext(this)
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tigerbeats)
            .setContentTitle("TigerBeats Floating Card")
            .setContentText("Background play controls active")
            .setColor(spec.accentColor)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(R.drawable.ic_notif_close, "Hide Card", hideIntent)
            .build()

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }.onFailure {
            runCatching { startForeground(NOTIF_ID, notif) }
        }
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun dp(value: Float): Int =
        (value * resources.displayMetrics.density).roundToInt()

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun removeOverlayView() {
        mixShimmerAnimator?.cancel()
        mixShimmerAnimator = null
        rootView?.let { v ->
            runCatching { windowManager?.removeView(v) }
        }
        rootView = null
        rootParams = null
    }

    private fun rebuildOverlayView() {
        removeOverlayView()
        val wm = windowManager ?: return
        val spec = LiquidThemePalette.forContext(this)
        val dm = resources.displayMetrics
        val (savedX, savedY) = BackgroundPlayCardController.savedPosition(this)

        val view = if (isCollapsedState) {
            buildCollapsedPill(spec)
        } else {
            buildExpandedCard(spec)
        }

        val widthPx = if (isCollapsedState) {
            WindowManager.LayoutParams.WRAP_CONTENT
        } else {
            minOf(dp(304f), (dm.widthPixels * 0.90f).roundToInt()).coerceAtLeast(dp(260f))
        }

        val maxTop = (dm.heightPixels - dp(if (isCollapsedState) 90f else 196f)).coerceAtLeast(dp(44f))
        val clampedY = savedY.coerceIn(dp(36f), maxTop)
        val params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = if (isCollapsedState) {
                Gravity.TOP or Gravity.END
            } else {
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            }
            x = if (isCollapsedState) dp(10f) else savedX.coerceIn(-dm.widthPixels / 4, dm.widthPixels / 4)
            y = clampedY
        }

        attachDragBehavior(view, params, allowHorizontal = !isCollapsedState)
        rootView = view
        rootParams = params
        runCatching { wm.addView(view, params) }
        refreshContent()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragBehavior(target: View, params: WindowManager.LayoutParams, allowHorizontal: Boolean) {
        val wm = windowManager ?: return
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false

        target.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (abs(dx) > dp(6f) || abs(dy) > dp(6f)) {
                        dragging = true
                    }
                    if (dragging) {
                        val dm = resources.displayMetrics
                        val maxY = (dm.heightPixels - dp(if (isCollapsedState) 88f else 184f)).coerceAtLeast(dp(44f))
                        params.y = (startY + dy.roundToInt()).coerceIn(dp(36f), maxY)
                        if (allowHorizontal) {
                            val maxX = (dm.widthPixels / 4).coerceAtLeast(dp(24f))
                            params.x = (startX + dx.roundToInt()).coerceIn(-maxX, maxX)
                        }
                        runCatching { wm.updateViewLayout(target, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        BackgroundPlayCardController.savePosition(this, params.x, params.y)
                    } else if (isCollapsedState) {
                        // Single tap on the collapsed pill expands back to the full card
                        isCollapsedState = false
                        BackgroundPlayCardController.setCollapsed(this, false)
                        rebuildOverlayView()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun buildCollapsedPill(spec: LiquidThemePalette.Spec): View {
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    withAlpha(spec.surfaceStartColor, 0xEA),
                    withAlpha(spec.surfaceEndColor, 0xE2)
                )
            ).apply {
                cornerRadius = dp(99f).toFloat()
                setStroke(dp(1.25f).coerceAtLeast(2), withAlpha(spec.accentColor, 0xCC))
            }
            elevation = dp(14f).toFloat()
        }

        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(spec.accentColor)
            }
        }
        pillDotView = dot
        pill.addView(dot, LinearLayout.LayoutParams(dp(8f), dp(8f)).apply { marginEnd = dp(7f) })

        val tag = TextView(this).apply {
            text = "MIX"
            setTextColor(spec.accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.08f
        }
        pillTagText = tag
        pill.addView(tag, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6f)
        })

        val label = TextView(this).apply {
            text = "TigerBeats"
            setTextColor(spec.titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(112f)
        }
        pillTitleText = label
        pill.addView(label)

        val expandHint = TextView(this).apply {
            text = "⤢"
            setTextColor(spec.subtitleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(7f), 0, 0, 0)
        }
        pill.addView(expandHint)
        return pill
    }

    private fun buildExpandedCard(spec: LiquidThemePalette.Spec): View {
        val isLight = spec.isLightSystemBars
        val subtleBorder = if (isLight) withAlpha(spec.accentColor, 0x44) else Color.parseColor("#33FFFFFF")
        val chipBgColor = if (isLight) withAlpha(spec.accentColor, 0x1A) else Color.parseColor("#2AFFFFFF")
        val secondaryBtnBg = if (isLight) withAlpha(spec.accentColor, 0x14) else Color.parseColor("#20FFFFFF")

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(11f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    withAlpha(spec.surfaceStartColor, 0xED),
                    withAlpha(spec.surfaceEndColor, 0xE6)
                )
            ).apply {
                cornerRadius = dp(22f).toFloat()
                setStroke(dp(1.25f).coerceAtLeast(2), withAlpha(spec.accentColor, 0xB8))
            }
            elevation = dp(18f).toFloat()
        }

        // Top gloss hairline
        card.addView(
            View(this).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(
                        Color.TRANSPARENT,
                        if (isLight) Color.parseColor("#70FFFFFF") else Color.parseColor("#55FFFFFF"),
                        Color.TRANSPARENT
                    )
                )
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                leftMargin = dp(24f)
                rightMargin = dp(24f)
                bottomMargin = dp(7f)
            }
        )

        // Row 1: Status Pill + DSP Chip + Minimize (—) + Close (×)
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val statusPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(3.5f), dp(8f), dp(3.5f))
            background = GradientDrawable().apply {
                cornerRadius = dp(99f).toFloat()
                setColor(withAlpha(spec.accentColor, 0x26))
                setStroke(dp(1f), withAlpha(spec.accentColor, 0x70))
            }
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(spec.accentColor)
            }
        }
        statusDotView = dot
        statusPill.addView(dot, LinearLayout.LayoutParams(dp(6.5f), dp(6.5f)).apply { marginEnd = dp(5f) })

        val statusTv = TextView(this).apply {
            text = "BG PLAY"
            setTextColor(spec.badgeTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.08f
        }
        statusBadgeText = statusTv
        statusPill.addView(statusTv)
        topRow.addView(statusPill)

        val chip = TextView(this).apply {
            text = "MGarmac-o"
            setTextColor(spec.subtitleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(7f), dp(3f), dp(7f), dp(3f))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = GradientDrawable().apply {
                cornerRadius = dp(99f).toFloat()
                setColor(chipBgColor)
                setStroke(dp(1f), subtleBorder)
            }
        }
        chipText = chip
        topRow.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6f)
        })

        topRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        topRow.addView(makeMiniHeaderBtn("—", spec.iconTintColor, secondaryBtnBg) {
            isCollapsedState = true
            BackgroundPlayCardController.setCollapsed(this, true)
            rebuildOverlayView()
        })
        topRow.addView(View(this), LinearLayout.LayoutParams(dp(5f), 1))
        topRow.addView(makeMiniHeaderBtn("×", spec.iconTintColor, secondaryBtnBg) {
            BackgroundPlayCardController.hideCard(this, userDismissed = true)
            Toast.makeText(applicationContext, "Playing in notification", Toast.LENGTH_SHORT).show()
        })
        card.addView(topRow)

        // Row 2: Artwork + Title/Artist + Live Progress Bar
        val bodyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val artFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(withAlpha(spec.accentColor, 0x20))
                setStroke(dp(1.25f).coerceAtLeast(2), withAlpha(spec.accentColor, 0x88))
            }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(13f).toFloat())
                }
            }
        }
        val artIv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(LiquidThemePalette.createFallbackArtwork(this@BackgroundPlayCardService, spec))
        }
        artImageView = artIv
        artFrame.addView(artIv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        bodyRow.addView(artFrame, LinearLayout.LayoutParams(dp(48f), dp(48f)).apply { marginEnd = dp(10f) })

        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val tView = TextView(this).apply {
            text = "TigerBeats Studio"
            setTextColor(spec.titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleText = tView
        infoCol.addView(tView)

        val aView = TextView(this).apply {
            text = "MGarmac-o Sound Engine"
            setTextColor(spec.subtitleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        artistText = aView
        infoCol.addView(aView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(1f)
        })

        // Progress bar inside info column
        val track = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(99f).toFloat()
                setColor(if (isLight) withAlpha(spec.accentColor, 0x22) else Color.parseColor("#33FFFFFF"))
            }
        }
        progressTrackView = track
        val fill = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(spec.accentColor, spec.secondaryAccentColor)
            ).apply {
                cornerRadius = dp(99f).toFloat()
            }
        }
        progressFillView = fill
        track.addView(fill, FrameLayout.LayoutParams(dp(40f), FrameLayout.LayoutParams.MATCH_PARENT))
        infoCol.addView(track, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4f)).apply {
            topMargin = dp(7f)
        })

        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val tLeft = TextView(this).apply {
            text = "0:00"
            setTextColor(spec.subtitleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.MONOSPACE
        }
        timeLeftText = tLeft
        val tRight = TextView(this).apply {
            text = "LIVE"
            setTextColor(spec.subtitleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.END
        }
        timeRightText = tRight
        timeRow.addView(tLeft, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        timeRow.addView(tRight, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        infoCol.addView(timeRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2.5f)
        })

        bodyRow.addView(infoCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(bodyRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(9f)
        })

        // Row 3: Generous transport controls (Prev | Play/Pause | Next | Open Studio)
        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val pBtn = makeTransportCircle("⏮", spec.iconTintColor, secondaryBtnBg, subtleBorder, 42f, 15f) {
            dispatchControl("prev")
        }
        prevBtn = pBtn
        controlsRow.addView(pBtn, LinearLayout.LayoutParams(dp(44f), dp(42f)))

        val playBg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(spec.accentColor, spec.secondaryAccentColor)
        ).apply {
            cornerRadius = dp(99f).toFloat()
            setStroke(dp(1f), withAlpha(Color.WHITE, 0x55))
        }
        playPauseBtnBg = playBg
        val ppBtn = TextView(this).apply {
            text = "⏸"
            gravity = Gravity.CENTER
            setTextColor(spec.playIconTintColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
            background = playBg
            contentDescription = "Play or pause playback"
            setOnClickListener { dispatchControl("toggle") }
        }
        playPauseBtnText = ppBtn
        controlsRow.addView(ppBtn, LinearLayout.LayoutParams(dp(58f), dp(42f)).apply {
            marginStart = dp(8f)
            marginEnd = dp(8f)
        })

        val nBtn = makeTransportCircle("⏭", spec.iconTintColor, secondaryBtnBg, subtleBorder, 42f, 15f) {
            dispatchControl("next")
        }
        nextBtn = nBtn
        controlsRow.addView(nBtn, LinearLayout.LayoutParams(dp(44f), dp(42f)))

        controlsRow.addView(View(this), LinearLayout.LayoutParams(dp(8f), 1))

        val openBtn = TextView(this).apply {
            text = "OPEN APP"
            gravity = Gravity.CENTER
            setTextColor(spec.titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.06f
            background = GradientDrawable().apply {
                cornerRadius = dp(99f).toFloat()
                setColor(secondaryBtnBg)
                setStroke(dp(1f), withAlpha(spec.accentColor, 0x66))
            }
            contentDescription = "Return to TigerBeats Studio"
            setOnClickListener { openMainApp() }
        }
        controlsRow.addView(openBtn, LinearLayout.LayoutParams(0, dp(42f), 1f))

        card.addView(controlsRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10f)
        })

        return card
    }

    private fun makeMiniHeaderBtn(symbol: String, tint: Int, bgColor: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = symbol
            gravity = Gravity.CENTER
            setTextColor(tint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                cornerRadius = dp(99f).toFloat()
                setColor(bgColor)
            }
            layoutParams = LinearLayout.LayoutParams(dp(30f), dp(28f))
            setOnClickListener { onClick() }
        }

    private fun makeTransportCircle(
        symbol: String,
        tint: Int,
        bgColor: Int,
        strokeColor: Int,
        heightDp: Float,
        textSp: Float,
        onClick: () -> Unit
    ): TextView = TextView(this).apply {
        text = symbol
        gravity = Gravity.CENTER
        setTextColor(tint)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
        background = GradientDrawable().apply {
            cornerRadius = dp(99f).toFloat()
            setColor(bgColor)
            setStroke(dp(1f), strokeColor)
        }
        setOnClickListener { onClick() }
    }

    private fun openMainApp() {
        BackgroundPlayCardController.hideCard(this, userDismissed = false)
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            )
        }
    }

    private fun dispatchControl(cmd: String) {
        val snap = ArmacoPlaybackService.playbackSnapshot()
        val nativeState = snap?.optString("state").orEmpty()
        val hasNativeSession = nativeState == "playing" || nativeState == "paused" || nativeState == "loading"
        val webMixActive = ArmacoPlaybackService.webAudioKeepAliveRunning || BackgroundPlayCardController.lastWebAudioPlaying
        val ytDiscActive = BackgroundPlayCardController.lastYtDiscActive || BackgroundPlayCardController.lastYtDiscPlaying

        when {
            webMixActive && !hasNativeSession -> {
                // Optimistically flip local mix playing flag for instant feedback on the floating card
                if (cmd == "toggle") {
                    BackgroundPlayCardController.lastWebAudioPlaying = !BackgroundPlayCardController.lastWebAudioPlaying
                }
                val action = when (cmd) {
                    "prev" -> ArmacoPlaybackService.ACTION_PREV
                    "next" -> ArmacoPlaybackService.ACTION_NEXT
                    else -> ArmacoPlaybackService.ACTION_TOGGLE_PLAY
                }
                sendServiceAction(action)
            }
            ytDiscActive && !hasNativeSession -> {
                if (cmd == "toggle") {
                    BackgroundPlayCardController.lastYtDiscPlaying = !BackgroundPlayCardController.lastYtDiscPlaying
                }
                sendBroadcast(
                    Intent(ACTION_YT_DISC_CONTROL)
                        .setPackage(packageName)
                        .putExtra("command", cmd)
                )
            }
            else -> {
                val action = when (cmd) {
                    "prev" -> ArmacoPlaybackService.ACTION_PREV
                    "next" -> ArmacoPlaybackService.ACTION_NEXT
                    else -> ArmacoPlaybackService.ACTION_TOGGLE_PLAY
                }
                sendServiceAction(action)
            }
        }
        handler.postDelayed({ refreshContent() }, 120L)
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, ArmacoPlaybackService::class.java).setAction(action)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                intent.putExtra(ArmacoPlaybackService.EXTRA_FOREGROUND_START, true)
                ContextCompat.startForegroundService(this, intent)
            } else {
                startService(intent)
            }
        }.onFailure {
            runCatching { startService(intent) }
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val m = totalSec / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", m, s)
    }

    private fun updateMixPulseAnimation(active: Boolean) {
        val fill = progressFillView ?: return
        val track = progressTrackView ?: return
        if (!active) {
            mixShimmerAnimator?.cancel()
            mixShimmerAnimator = null
            fill.translationX = 0f
            return
        }
        if (mixShimmerAnimator?.isRunning == true) return
        mixShimmerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1900L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val tw = track.width
                if (tw > 0) {
                    val segW = (tw * 0.42f).roundToInt().coerceAtLeast(dp(28f))
                    fill.layoutParams = fill.layoutParams.apply { width = segW }
                    fill.translationX = (tw - segW) * f
                }
            }
            start()
        }
    }

    private fun refreshContent() {
        val spec = LiquidThemePalette.forContext(this)
        val snap = ArmacoPlaybackService.playbackSnapshot()
        val nativeState = snap?.optString("state").orEmpty()
        val hasNative = nativeState == "playing" || nativeState == "paused" || nativeState == "loading"
        val webMix = ArmacoPlaybackService.webAudioKeepAliveRunning || (BackgroundPlayCardController.lastWebAudioPlaying && !hasNative)
        val ytDisc = BackgroundPlayCardController.lastYtDiscActive && !hasNative && !webMix

        val modeLabel: String
        val pillTag: String
        val chipLabel: String
        val title: String
        val artist: String
        val playing: Boolean
        val posMs: Long
        val durMs: Long
        val isIndeterminate: Boolean
        val artBmp: Bitmap?

        when {
            webMix -> {
                modeLabel = if (BackgroundPlayCardController.lastWebAudioPlaying || ArmacoPlaybackService.webAudioKeepAliveRunning) "LIVE MIX" else "MIX PAUSED"
                pillTag = "MIX"
                chipLabel = "STUDIO DAW"
                title = ArmacoPlaybackService.webAudioTitleSnapshot.ifBlank { BackgroundPlayCardController.lastWebAudioTitle }
                artist = ArmacoPlaybackService.webAudioArtistSnapshot.ifBlank { BackgroundPlayCardController.lastWebAudioArtist }
                playing = BackgroundPlayCardController.lastWebAudioPlaying || ArmacoPlaybackService.webAudioKeepAliveRunning
                posMs = 0L
                durMs = 0L
                isIndeterminate = playing
                artBmp = null
            }
            ytDisc -> {
                playing = BackgroundPlayCardController.lastYtDiscPlaying
                modeLabel = if (playing) "YT DISC" else "PAUSED"
                pillTag = "YT"
                chipLabel = "BG AUDIO"
                title = BackgroundPlayCardController.lastYtDiscTitle
                artist = BackgroundPlayCardController.lastYtDiscAuthor
                posMs = (BackgroundPlayCardController.lastYtDiscPosSec * 1000.0).toLong().coerceAtLeast(0L)
                durMs = (BackgroundPlayCardController.lastYtDiscDurSec * 1000.0).toLong().coerceAtLeast(0L)
                isIndeterminate = playing && durMs <= 0L
                artBmp = null
            }
            hasNative -> {
                playing = nativeState == "playing" || nativeState == "loading"
                modeLabel = when (nativeState) {
                    "loading" -> "BUFFERING"
                    "playing" -> "BG PLAY"
                    else -> "PAUSED"
                }
                pillTag = if (playing) "BG" else "‖"
                chipLabel = if (snap?.optBoolean("floatDspActive") == true) "32-BIT" else snap?.optString("audioRouteLabel").orEmpty().ifBlank { "MGarmac-o" }
                title = snap?.optString("title").orEmpty().ifBlank { "TigerBeats Studio" }
                artist = snap?.optString("artist").orEmpty().ifBlank { "MGarmac-o Engine" }
                posMs = snap?.optLong("positionMs", 0L)?.coerceAtLeast(0L) ?: 0L
                durMs = snap?.optLong("durationMs", 0L)?.coerceAtLeast(0L) ?: 0L
                isIndeterminate = nativeState == "loading"
                artBmp = ArmacoPlaybackService.sharedArtwork
            }
            else -> {
                playing = false
                modeLabel = "PAUSED"
                pillTag = "‖"
                chipLabel = "MGarmac-o"
                title = BackgroundPlayCardController.lastWebAudioTitle.ifBlank { "TigerBeats Studio" }
                artist = "Tap Play or Open App"
                posMs = 0L
                durMs = 0L
                isIndeterminate = false
                artBmp = null
            }
        }

        if (isCollapsedState) {
            pillTagText?.text = pillTag
            pillTitleText?.text = title
            (pillDotView?.background as? GradientDrawable)?.setColor(
                if (playing) spec.accentColor else spec.subtitleColor
            )
            return
        }

        statusBadgeText?.text = modeLabel
        chipText?.text = chipLabel
        titleText?.text = title
        artistText?.text = artist
        playPauseBtnText?.text = if (playing) "⏸" else "▶"
        (statusDotView?.background as? GradientDrawable)?.setColor(
            if (playing) spec.accentColor else spec.subtitleColor
        )
        prevBtn?.alpha = if (ytDisc) 0.45f else 1f
        nextBtn?.alpha = if (webMix || ytDisc) 0.45f else 1f

        val effectiveArt = artBmp ?: LiquidThemePalette.createFallbackArtwork(this, spec)
        artImageView?.setImageBitmap(effectiveArt)

        if (isIndeterminate) {
            timeLeftText?.text = if (webMix) "MIXING" else "LIVE"
            timeRightText?.text = if (webMix) "32-BIT DSP" else "STREAM"
            updateMixPulseAnimation(true)
        } else {
            updateMixPulseAnimation(false)
            val fill = progressFillView
            val track = progressTrackView
            if (fill != null && track != null) {
                val frac = if (durMs > 0L) (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f) else 0f
                val tw = track.width
                if (tw > 0) {
                    fill.layoutParams = fill.layoutParams.apply {
                        width = (tw * frac).roundToInt().coerceAtLeast(if (frac > 0f) dp(4f) else 0)
                    }
                    fill.translationX = 0f
                }
            }
            timeLeftText?.text = if (durMs > 0L) formatTime(posMs) else (if (webMix) "MIX" else "—")
            timeRightText?.text = if (durMs > 0L) formatTime(durMs) else (if (playing) "ACTIVE" else "READY")
        }
    }

    companion object {
        const val CHANNEL_ID = "tigerbeats_bg_play_card_channel"
        const val NOTIF_ID = 9415
        const val ACTION_SHOW = "com.example.ACTION_BG_CARD_SHOW"
        const val ACTION_HIDE = "com.example.ACTION_BG_CARD_HIDE"
        const val ACTION_REFRESH = "com.example.ACTION_BG_CARD_REFRESH"
        const val ACTION_YT_DISC_CONTROL = "com.example.ACTION_YT_DISC_CONTROL"
    }
}
